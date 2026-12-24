package com.xlz.android.tv.player.mpv;

import androidx.media3.common.C;
import androidx.media3.common.MimeTypes;

import java.util.Locale;

/** Pure mapping helpers for the mpv engine (unit-tested). */
public final class MpvFormat {

    private MpvFormat() {
    }

    /** mpv track-list type ("video"/"audio"/"sub") to Media3 track type. */
    public static int trackType(String mpvType) {
        if (mpvType == null) return C.TRACK_TYPE_UNKNOWN;
        return switch (mpvType.toLowerCase(Locale.ROOT)) {
            case "video" -> C.TRACK_TYPE_VIDEO;
            case "audio" -> C.TRACK_TYPE_AUDIO;
            case "sub" -> C.TRACK_TYPE_TEXT;
            default -> C.TRACK_TYPE_UNKNOWN;
        };
    }

    /** mpv codec name to Media3 sample mime type (best effort label). */
    public static String mimeType(String codec, int trackType) {
        if (codec == null || codec.isEmpty()) return null;
        String c = codec.toLowerCase(Locale.ROOT);
        return switch (c) {
            case "h264", "avc", "avc1" -> MimeTypes.VIDEO_H264;
            case "hevc", "h265", "hev1", "hvc1" -> MimeTypes.VIDEO_H265;
            case "av1", "av01" -> MimeTypes.VIDEO_AV1;
            case "vp9", "vp09" -> MimeTypes.VIDEO_VP9;
            case "vp8" -> MimeTypes.VIDEO_VP8;
            case "mpeg4", "mp4v" -> MimeTypes.VIDEO_MP4V;
            case "mpeg2video", "mpeg1video" -> MimeTypes.VIDEO_MPEG2;
            case "vc1", "wmv3" -> MimeTypes.VIDEO_VC1;
            case "rv40", "rv30", "rv20", "rv10" -> "video/vnd.rn-realvideo";
            case "aac" -> MimeTypes.AUDIO_AAC;
            case "mp3", "mp3float" -> MimeTypes.AUDIO_MPEG;
            case "ac3" -> MimeTypes.AUDIO_AC3;
            case "eac3" -> MimeTypes.AUDIO_E_AC3;
            case "dts", "dca" -> MimeTypes.AUDIO_DTS;
            case "truehd", "mlp" -> MimeTypes.AUDIO_TRUEHD;
            case "flac" -> MimeTypes.AUDIO_FLAC;
            case "opus" -> MimeTypes.AUDIO_OPUS;
            case "vorbis" -> MimeTypes.AUDIO_VORBIS;
            case "ass", "ssa" -> MimeTypes.TEXT_SSA;
            case "subrip", "srt" -> MimeTypes.APPLICATION_SUBRIP;
            case "webvtt", "vtt" -> MimeTypes.TEXT_VTT;
            case "pgssub", "hdmv_pgs_subtitle" -> MimeTypes.APPLICATION_PGS;
            case "dvdsub", "dvd_subtitle" -> MimeTypes.APPLICATION_VOBSUB;
            case "mov_text", "tx3g" -> MimeTypes.APPLICATION_TX3G;
            case "ttml" -> MimeTypes.APPLICATION_TTML;
            default -> (trackType == C.TRACK_TYPE_VIDEO ? "video/" : trackType == C.TRACK_TYPE_AUDIO ? "audio/" : "text/") + c;
        };
    }

    /** Format id encoding the mpv track id so track selection can map back. */
    public static String formatId(int trackType, long mpvTrackId) {
        return "mpv:" + trackType + ":" + mpvTrackId;
    }

    /** Inverse of {@link #formatId}; -1 when not an mpv format id. */
    public static long mpvTrackId(String formatId) {
        if (formatId == null || !formatId.startsWith("mpv:")) return -1;
        int sep = formatId.lastIndexOf(':');
        if (sep < 0) return -1;
        try {
            return Long.parseLong(formatId.substring(sep + 1));
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /** mpv property that selects a track of the given Media3 type. */
    public static String selectionProperty(int trackType) {
        return switch (trackType) {
            case C.TRACK_TYPE_VIDEO -> "vid";
            case C.TRACK_TYPE_AUDIO -> "aid";
            case C.TRACK_TYPE_TEXT -> "sid";
            default -> null;
        };
    }

    /**
     * True only for inherently-live schemes. HLS (.m3u8) is NOT live by
     * itself: most VOD sources are m3u8, and treating them as live killed
     * duration, seeking and resume. Live HLS reports its window duration
     * from mpv and stays seekable inside it.
     */
    public static boolean isLiveUrl(String url) {
        if (url == null) return false;
        String u = url.toLowerCase(Locale.ROOT);
        return u.startsWith("rtmp://") || u.startsWith("rtmps://")
                || u.startsWith("rtsp://") || u.startsWith("udp://")
                || u.startsWith("rtp://");
    }
}
