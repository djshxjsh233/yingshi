package com.xlz.android.tv.api.parser;

import android.util.Log;

import com.xlz.android.tv.bean.Channel;
import com.xlz.android.tv.bean.Epg;
import com.xlz.android.tv.bean.EpgData;
import com.xlz.android.tv.bean.Live;
import com.xlz.android.tv.bean.Tv;
import com.xlz.android.tv.utils.Download;
import com.xlz.android.tv.utils.FileUtil;
import com.xlz.android.tv.utils.Formatters;
import com.xlz.android.tv.utils.UrlUtil;
import com.github.catvod.utils.Path;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

public class EpgParser {

    private static final String TAG = EpgParser.class.getSimpleName();

    // URLs already refreshed in this process: EPG cache updates once per cold start.
    private static final Set<String> REFRESHED_THIS_PROCESS = ConcurrentHashMap.newKeySet();

    private static OffsetDateTime parseFull(String source, ZoneId zoneId) {
        String s = source.trim();
        try {
            String time = s.length() > 14 ? s.substring(0, 14) : s;
            String offset = s.length() > 14 ? s.substring(14).trim() : "";
            if (!offset.isEmpty()) return parseOffset(time + " " + offset);
            return LocalDateTime.parse(time, Formatters.EPG_FULL_NO_TZ).atZone(zoneId).toOffsetDateTime();
        } catch (Exception e) {
            Log.w(TAG, "parseFull failed: " + s + " -> " + e.getMessage());
            return OffsetDateTime.ofInstant(Instant.EPOCH, ZoneOffset.UTC);
        }
    }

    private static OffsetDateTime parseOffset(String source) {
        try {
            return OffsetDateTime.parse(source, Formatters.EPG_FULL);
        } catch (Exception ignored) {
            return OffsetDateTime.parse(source, Formatters.EPG_FULL_COLON);
        }
    }

    public static void start(Live live, String url) throws Exception {
        long t0 = System.currentTimeMillis();
        File file = Path.epg(UrlUtil.path(url));
        // Once per cold start (first parse in this process), refresh the EPG
        // cache regardless of its age; later parses in the same process reuse it.
        boolean refresh = REFRESHED_THIS_PROCESS.add(url);
        Log.i(TAG, "start url=" + url + " file=" + file.getName() + " refresh=" + refresh + (refresh ? " reason=cold-start" : " reason=already-refreshed-this-process"));
        boolean updated = refresh && downloadKeepingOld(url, file);
        boolean gzip = isGzip(file);
        if (gzip) readGzip(live, file, updated);
        else readXml(live, file);
        Log.i(TAG, "start done elapsed=" + (System.currentTimeMillis() - t0) + "ms updated=" + updated);
    }

    // Download to a temp file and replace the cache only on success, so a
    // failed refresh keeps the previous EPG cache usable.
    private static boolean downloadKeepingOld(String url, File file) {
        File tmp = new File(file.getParentFile(), file.getName() + ".tmp");
        try {
            Download.create(url, tmp).get();
            if (!Path.exists(tmp) || tmp.length() == 0) throw new IOException("empty download");
            if (!isGzip(tmp) && !looksLikeXml(tmp)) throw new IOException("not gzip/xml");
            if (!tmp.renameTo(file)) {
                // Cross-filesystem or target locked: copy over, then clean up.
                java.nio.file.Files.copy(tmp.toPath(), file.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                Path.clear(tmp);
            }
            Log.i(TAG, "epg cache updated file=" + file.getName() + " bytes=" + file.length());
            return true;
        } catch (Exception e) {
            Path.clear(tmp);
            Log.w(TAG, "epg refresh failed, keeping old cache file=" + file.getName() + " exists=" + Path.exists(file) + ": " + e.getMessage());
            return false;
        }
    }

    private static boolean looksLikeXml(File file) {
        try (FileInputStream fis = new FileInputStream(file)) {
            byte[] head = new byte[64];
            int n = fis.read(head);
            if (n <= 0) return false;
            String text = new String(head, 0, n, java.nio.charset.StandardCharsets.UTF_8).trim();
            return text.startsWith("<?xml") || text.startsWith("<tv");
        } catch (IOException e) {
            return false;
        }
    }

    public static Epg getEpg(String xml, String key, ZoneId zoneId) {
        try {
            Tv tv = Tv.parse(xml);
            String rawDate = tv.getDate();
            String date = rawDate.isEmpty() ? LocalDate.now(zoneId).format(Formatters.DATE) : parseFull(rawDate, zoneId).atZoneSameInstant(zoneId).format(Formatters.DATE);
            Epg epg = Epg.create(key, date);
            tv.getProgramme().forEach(programme -> epg.getList().add(getEpgData(programme, zoneId)));
            return epg;
        } catch (Exception e) {
            Log.w(TAG, "getEpg parse failed key=" + key + ": " + e.getMessage());
            return new Epg();
        }
    }

    private static boolean isGzip(File file) {
        try (FileInputStream fis = new FileInputStream(file)) {
            return (fis.read() | (fis.read() << 8)) == 0x8B1F;
        } catch (IOException e) {
            return false;
        }
    }

    private static void readGzip(Live live, File file, boolean refresh) throws Exception {
        File xml = Path.epg(file.getName() + ".xml");
        if (!Path.exists(xml) || refresh) FileUtil.gzipDecompress(file, xml);
        readXml(live, xml);
    }

    private static void readXml(Live live, File file) throws Exception {
        ZoneId zoneId = live.getZoneId();
        Map<String, Channel> liveChannelMap = prepareLiveChannels(live);
        XmlData xmlData = parseXmlData(file);
        ProgrammeResult result = processProgramme(xmlData, liveChannelMap, zoneId);
        bindResultsToLive(live, result);
    }

    // Normalize a channel name/id for cross-group EPG matching: the same
    // channel in two source groups often differs only in separators or a
    // quality suffix (CCTV-1 / CCTV1高清 / CCTV-1 综合).
    static String normalize(String name) {
        if (name == null) return "";
        String s = name.trim().toLowerCase(java.util.Locale.ROOT)
                .replaceAll("[\\s\\-_·.．/\\\\|()（）\\[\\]【】]", "");
        boolean changed = true;
        while (changed) {
            changed = false;
            for (String suffix : new String[]{"高清", "超清", "标清", "4k", "8k", "hd", "综合", "频道"}) {
                if (s.length() > suffix.length() && s.endsWith(suffix)) {
                    s = s.substring(0, s.length() - suffix.length());
                    changed = true;
                }
            }
        }
        // Numbered CCTV channels are often named with their category in one
        // group and bare in the other (CCTV-2财经 vs CCTV-2, CCTV-5体育 vs
        // CCTV5高清). Strip the category only when what remains is exactly
        // cctv<digits>, so distinct channels (CCTV-5 vs CCTV-5+) stay apart.
        for (String suffix : new String[]{"财经", "体育", "新闻", "军事", "农业", "科教", "戏曲", "音乐", "少儿", "纪录", "综艺", "电影", "电视剧", "社会与法", "中文国际"}) {
            if (s.endsWith(suffix) && s.substring(0, s.length() - suffix.length()).matches("cctv\\d+")) {
                return s.substring(0, s.length() - suffix.length());
            }
        }
        // 央视一套 / 中央五台 style names map to the numbered CCTV channel.
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("^(?:央视|中央)([一二三四五六七八九十]+)[套台]$").matcher(s);
        if (m.matches()) {
            int n = chineseNumeral(m.group(1));
            if (n > 0) return "cctv" + n;
        }
        return s;
    }

    private static int chineseNumeral(String s) {
        String digits = "一二三四五六七八九";
        if (s.equals("十")) return 10;
        if (s.startsWith("十") && s.length() == 2) return 10 + digits.indexOf(s.charAt(1)) + 1;
        if (s.length() == 1) return digits.indexOf(s.charAt(0)) + 1;
        return 0;
    }

    private static List<String> aliasesOfName(String raw) {
        List<String> aliases = new ArrayList<>();
        if (raw == null || raw.isEmpty()) return aliases;
        aliases.add(raw);
        String normalized = normalize(raw);
        if (!normalized.isEmpty() && !aliases.contains(normalized)) aliases.add(normalized);
        return aliases;
    }

    private static List<String> aliasesOf(Channel channel) {
        List<String> aliases = new ArrayList<>();
        for (String raw : new String[]{channel.getTvgId(), channel.getTvgName(), channel.getName()}) {
            if (raw == null || raw.isEmpty()) continue;
            if (!aliases.contains(raw)) aliases.add(raw);
            String normalized = normalize(raw);
            if (!normalized.isEmpty() && !aliases.contains(normalized)) aliases.add(normalized);
        }
        return aliases;
    }

    private static Map<String, Channel> prepareLiveChannels(Live live) {
        Map<String, Channel> map = new HashMap<>();
        live.getGroups().stream()
                .flatMap(group -> group.getChannel().stream())
                .forEach(channel -> aliasesOf(channel).forEach(alias -> map.putIfAbsent(alias, channel)));
        return map;
    }

    private static XmlData parseXmlData(File file) throws Exception {
        Tv tv = Tv.parse(file);
        Map<String, List<Tv.Channel>> map = tv.getChannel().stream().collect(Collectors.groupingBy(Tv.Channel::getId));
        return new XmlData(tv, map);
    }

    private static ProgrammeResult processProgramme(XmlData data, Map<String, Channel> liveChannelMap, ZoneId zoneId) {
        Map<String, Map<String, Epg>> epgMap = new HashMap<>();
        Map<String, String> srcMap = new HashMap<>();
        Map<String, Set<String>> xmlAliasMap = new HashMap<>();
        Map<String, Channel> channelCache = new HashMap<>();
        Set<String> channelMiss = new HashSet<>();
        int skipped = 0;
        for (Tv.Programme programme : data.tv.getProgramme()) {
            String xmlChannelId = programme.getChannel();
            Channel targetChannel;
            if (channelCache.containsKey(xmlChannelId)) {
                targetChannel = channelCache.get(xmlChannelId);
            } else if (channelMiss.contains(xmlChannelId)) {
                targetChannel = null;
            } else {
                targetChannel = findTargetChannel(xmlChannelId, liveChannelMap, data.map);
                if (targetChannel != null) channelCache.put(xmlChannelId, targetChannel);
                else channelMiss.add(xmlChannelId);
            }
            if (targetChannel == null) {
                skipped++;
                continue;
            }
            OffsetDateTime startDate = parseFull(programme.getStart(), zoneId);
            OffsetDateTime endDate = parseFull(programme.getStop(), zoneId);
            String liveTvgId = targetChannel.getTvgId();
            String programmeDate = startDate.atZoneSameInstant(zoneId).format(Formatters.DATE);
            epgMap.computeIfAbsent(liveTvgId, k -> new HashMap<>())
                    .computeIfAbsent(programmeDate, d -> Epg.create(liveTvgId, d))
                    .getList().add(getEpgData(startDate, endDate, zoneId, programme));
            if (!xmlAliasMap.containsKey(liveTvgId)) {
                // Remember every name the EPG itself uses for this channel
                // (xml id + all display-names). When the xml id matched one
                // group directly, the same channel in another group may only
                // be reachable through a display-name alias (CCTV-2财经), so
                // these aliases must join the cross-group bind index.
                Set<String> aliases = new HashSet<>(aliasesOfName(xmlChannelId));
                List<Tv.Channel> xmlChannels = data.map.get(xmlChannelId);
                if (xmlChannels != null) {
                    for (Tv.Channel ch : xmlChannels) {
                        for (Tv.DisplayName displayName : ch.getDisplayName()) aliases.addAll(aliasesOfName(displayName.getText()));
                        if (ch.hasSrc() && !srcMap.containsKey(liveTvgId)) srcMap.put(liveTvgId, ch.getSrc());
                    }
                }
                xmlAliasMap.put(liveTvgId, aliases);
            }
        }
        Log.i(TAG, "processProgramme skipped(no match)=" + skipped + " matched channels=" + epgMap.size());
        return new ProgrammeResult(epgMap, srcMap, xmlAliasMap);
    }

    private static Channel findTargetChannel(String xmlChannelId, Map<String, Channel> liveChannelMap, Map<String, List<Tv.Channel>> xmlChannelIdMap) {
        Channel targetChannel = liveChannelMap.get(xmlChannelId);
        if (targetChannel != null) return targetChannel;
        targetChannel = liveChannelMap.get(normalize(xmlChannelId));
        if (targetChannel != null) return targetChannel;
        List<Tv.Channel> channels = xmlChannelIdMap.get(xmlChannelId);
        if (channels == null) return null;
        // Every display-name alias counts, exact first, then normalized.
        for (Tv.Channel xmlChannel : channels) {
            for (Tv.DisplayName displayName : xmlChannel.getDisplayName()) {
                String name = displayName.getText();
                if (name.isEmpty()) continue;
                targetChannel = liveChannelMap.get(name);
                if (targetChannel != null) return targetChannel;
            }
        }
        for (Tv.Channel xmlChannel : channels) {
            for (Tv.DisplayName displayName : xmlChannel.getDisplayName()) {
                String name = normalize(displayName.getText());
                if (name.isEmpty()) continue;
                targetChannel = liveChannelMap.get(name);
                if (targetChannel != null) return targetChannel;
            }
        }
        return null;
    }

    private static void bindResultsToLive(Live live, ProgrammeResult result) {
        List<Channel> all = live.getGroups().stream()
                .flatMap(group -> group.getChannel().stream())
                .collect(Collectors.toList());
        // Index matched EPG/logo by every alias of the channel that matched,
        // so the same channel in another source group (different tvg-id,
        // no EPG of its own) reuses it instead of showing nothing.
        Map<String, Map<String, Epg>> epgByAlias = new HashMap<>();
        Map<String, String> srcByAlias = new HashMap<>();
        for (Channel channel : all) {
            Map<String, Epg> dateMap = result.epgMap.get(channel.getTvgId());
            String src = result.srcMap.get(channel.getTvgId());
            if (dateMap == null && src == null) continue;
            Set<String> aliases = new HashSet<>(aliasesOf(channel));
            Set<String> xmlAliases = result.xmlAliasMap.get(channel.getTvgId());
            if (xmlAliases != null) aliases.addAll(xmlAliases);
            for (String alias : aliases) {
                if (dateMap != null) epgByAlias.putIfAbsent(alias, dateMap);
                if (src != null) srcByAlias.putIfAbsent(alias, src);
            }
        }
        int[] counts = {0, 0, 0};
        for (Channel channel : all) {
            Map<String, Epg> dateMap = result.epgMap.get(channel.getTvgId());
            boolean crossGroup = false;
            if (dateMap == null) {
                for (String alias : aliasesOf(channel)) {
                    dateMap = epgByAlias.get(alias);
                    if (dateMap != null) {
                        crossGroup = true;
                        break;
                    }
                }
            }
            if (dateMap != null) {
                channel.setDataList(new ArrayList<>(dateMap.values()));
                counts[0]++;
                if (crossGroup) counts[2]++;
            } else {
                counts[1]++;
            }
            if (channel.getLogo().isEmpty()) {
                String src = result.srcMap.get(channel.getTvgId());
                if (src == null) {
                    for (String alias : aliasesOf(channel)) {
                        src = srcByAlias.get(alias);
                        if (src != null) break;
                    }
                }
                if (src != null) channel.setLogo(src);
            }
        }
        Log.i(TAG, "bindResultsToLive with-epg=" + counts[0] + " without-epg=" + counts[1] + " cross-group=" + counts[2]);
    }

    private static EpgData getEpgData(Tv.Programme programme, ZoneId zoneId) {
        OffsetDateTime startDate = parseFull(programme.getStart(), zoneId);
        OffsetDateTime endDate = parseFull(programme.getStop(), zoneId);
        return getEpgData(startDate, endDate, zoneId, programme);
    }

    private static EpgData getEpgData(OffsetDateTime startDate, OffsetDateTime endDate, ZoneId zoneId, Tv.Programme programme) {
        try {
            EpgData epgData = new EpgData();
            epgData.setTitle(programme.getTitle());
            epgData.setStart(startDate.atZoneSameInstant(zoneId).format(Formatters.TIME));
            epgData.setEnd(endDate.atZoneSameInstant(zoneId).format(Formatters.TIME));
            epgData.setStartTime(startDate.toInstant().toEpochMilli());
            epgData.setEndTime(endDate.toInstant().toEpochMilli());
            epgData.trans();
            return epgData;
        } catch (Exception e) {
            return new EpgData();
        }
    }

    private static class XmlData {

        Tv tv;
        Map<String, List<Tv.Channel>> map;

        public XmlData(Tv tv, Map<String, List<Tv.Channel>> map) {
            this.tv = tv;
            this.map = map;
        }
    }

    private static class ProgrammeResult {

        Map<String, Map<String, Epg>> epgMap;
        Map<String, String> srcMap;
        Map<String, Set<String>> xmlAliasMap;

        public ProgrammeResult(Map<String, Map<String, Epg>> epgMap, Map<String, String> srcMap, Map<String, Set<String>> xmlAliasMap) {
            this.epgMap = epgMap;
            this.srcMap = srcMap;
            this.xmlAliasMap = xmlAliasMap;
        }
    }
}
