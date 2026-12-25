package com.xlz.android.tv.player.mpv;

import android.content.Context;
import android.graphics.Color;
import android.graphics.SurfaceTexture;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.TextureView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.PlaybackParameters;
import androidx.media3.common.Player;
import androidx.media3.common.SimpleBasePlayer;
import androidx.media3.common.TrackGroup;
import androidx.media3.common.TrackSelectionOverride;
import androidx.media3.common.TrackSelectionParameters;
import androidx.media3.common.Tracks;
import androidx.media3.common.VideoSize;
import androidx.media3.common.util.UnstableApi;

import com.google.common.util.concurrent.Futures;
import com.google.common.util.concurrent.ListenableFuture;
import com.xlz.android.tv.App;
import com.xlz.android.tv.bean.Chapter;
import com.xlz.android.tv.bean.Sub;
import com.xlz.android.tv.player.engine.PlayerEngine;
import com.xlz.android.tv.player.media.PlaySpec;
import com.xlz.android.tv.setting.DecodeSetting;
import com.xlz.android.tv.setting.PlayerSetting;
import com.xlz.android.tv.setting.SubtitleSetting;

import java.io.File;
import java.io.FileWriter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import dev.jdtech.mpv.MPVLib;

/**
 * mpv full-stack engine: libmpv 0.42 / FFmpeg (io.github.midasvo:libmpv)
 * behind the existing PlayerEngine abstraction. The Media3 Player face
 * is a SimpleBasePlayer so PlayerView, the media session, seek view and
 * every existing dialog keep working unchanged; mpv renders into the
 * PlayerView surface and decodes every container/codec/subtitle format
 * FFmpeg supports (MKV/MP4/AVI/FLV/TS/RMVB/WMV/WebM/HLS/DASH/RTSP/RTMP,
 * HEVC/AV1/VP9/H264/MPEG2/VC1/RV40, DTS/TrueHD/FLAC/Opus/AC3/EAC3,
 * ASS/SRT/PGS/VobSub), hardware decode first, software fallback.
 * DRM (Widevine/PlayReady) stays on ExoPlayer: mpv has no CDM.
 */
@UnstableApi
public class MpvPlayerEngine implements PlayerEngine, MPVLib.EventObserver {

    private static final String TAG = "MpvEngine";
    private static final long POLL_MS = 500;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final MpvPlayer player;
    private MPVLib mpv;
    private PlaySpec spec;
    private int generation;
    private int decode;
    private int scaleMode = PlayerSetting.getScale();
    private boolean released;
    private boolean surfaceReady;
    private int surfaceWidth;
    private int surfaceHeight;
    private SurfaceHolder surfaceHolder;
    /** Last holder the UI asked us to render into, and whether it
     *  still wants output there. Real-device timing (HyperOS PiP /
     *  screen-off) can destroy+recreate the surface in any order
     *  relative to onStop/onResume and PlayerView setPlayer calls,
     *  so attach/detach must be driven by this desired state plus
     *  the poll watchdog, not by any single callback firing. */
    private SurfaceHolder desiredHolder;
    private boolean outputWanted;
    private Surface attachedSurface;
    private boolean userDisabledVideo;
    private int attachRetry;
    private String savedVid;
    private long lastAdvancePosMs = -1;
    private long lastAdvanceAtMs;
    private int stallReloads;
    private boolean watchdogReload;
    private final SurfaceHolder.Callback surfaceCallback = new SurfaceHolder.Callback() {
        @Override
        public void surfaceCreated(@NonNull SurfaceHolder holder) {
            // Screen off/on (or background return) destroys and recreates
            // the surface while mpv keeps playing audio. PlayerView may
            // re-set the output before the new surface is valid (our
            // handleSetVideoOutput then skips it) and nothing retries, so
            // the picture stayed black until a new item was loaded.
            // Re-attach here, on the surface's own lifecycle, VOD and
            // live alike.
            if (outputWanted && holder == desiredHolder) attachToSurface(holder, "surfaceCreated");
            else Log.i(TAG, "mpv surfaceCreated ignored wanted=" + outputWanted
                    + " desired=" + (holder == desiredHolder));
        }

        @Override
        public void surfaceChanged(@NonNull SurfaceHolder holder, int format, int width, int height) {
            // PlayerView's AspectRatioFrameLayout resizes the surface once
            // the video size arrives (and on rotation / scale-mode change).
            // mpv's android VO does not watch the surface itself: without
            // android-surface-size it keeps rendering into the size from
            // attach time, so the first playback is scaled wrong and only
            // the next playback (surface already correctly sized) looks
            // right. Forward every change, VOD and live alike.
            // surfaceChanged is also the retry signal when an earlier
            // attach was deferred on an invalid surface, and when the
            // holder quietly swapped in a new Surface (PiP resize on
            // some OEMs) without a destroy/create pair.
            if (outputWanted && holder == desiredHolder
                    && (!surfaceReady || holder.getSurface() != attachedSurface)) {
                attachToSurface(holder, "surfaceChanged");
            }
            applySurfaceSize(width, height);
        }

        @Override
        public void surfaceDestroyed(@NonNull SurfaceHolder holder) {
            // Drop the video track before the surface dies or mpv's VO
            // keeps rendering into a dead surface and never recovers on
            // the recreated one (black picture, audio only).
            if (holder == surfaceHolder || holder == desiredHolder) detachFromSurface("surfaceDestroyed");
        }
    };

    private void attachToSurface(SurfaceHolder holder, String reason) {
        if (mpv == null || holder == null) return;
        Surface surface = holder.getSurface();
        if (surface == null || !surface.isValid()) {
            // Deferred is not dropped: retry until the surface is
            // valid (bounded), surfaceCreated/surfaceChanged and the
            // poll watchdog are further backstops. The old code
            // returned here and nothing ever retried, which is a
            // black picture with audio on real-device timing.
            Log.i(TAG, "mpv surface attach deferred invalid reason=" + reason);
            scheduleAttachRetry(holder, reason);
            return;
        }
        attachRetry = 0;
        if (surfaceHolder != holder) {
            if (surfaceHolder != null) surfaceHolder.removeCallback(surfaceCallback);
            surfaceHolder = holder;
            holder.addCallback(surfaceCallback);
        }
        boolean wasReady = surfaceReady;
        boolean surfaceSwapped = attachedSurface != null && attachedSurface != surface;
        mpv.attachSurface(surface);
        attachedSurface = surface;
        // Only after mpv moved to the holder surface may a previous
        // TextureView Surface we own be released.
        releaseOwnedSurface();
        String targetVid = userDisabledVideo ? "no" : (savedVid != null ? savedVid : "auto");
        // Force the VO to rebuild onto this surface. After a detach
        // that raced the return, mpv may still report vid=<target>
        // (the vid=no never landed in the core), so writing the same
        // value back is a no-op and the VO stays bound to the dead
        // surface: audio over black. Toggle through vid=no first on
        // every re-attach with a file loaded.
        if (fileLoaded && !userDisabledVideo && (!wasReady || surfaceSwapped)) {
            mpv.setPropertyString("vid", "no");
        }
        mpv.setPropertyString("vid", targetVid);
        mpv.setOptionString("force-window", "yes");
        surfaceReady = true;
        firstFrame = false;
        android.graphics.Rect frame = holder.getSurfaceFrame();
        applySurfaceSize(frame.width(), frame.height());
        applyScaleMode("surface-attach");
        // Paused playback produces no new frames for the recreated
        // surface; a zero relative seek forces one redrawn frame.
        if (fileLoaded && !playWhenReady) {
            mpv.command(new String[]{"seek", "0", "relative", "exact"});
        }
        Log.i(TAG, "mpv surface attach reason=" + reason + " reattach=" + !wasReady
                + " swapped=" + surfaceSwapped + " vid=" + targetVid);
    }

    private void scheduleAttachRetry(SurfaceHolder holder, String reason) {
        if (attachRetry >= 50) {
            Log.w(TAG, "mpv surface attach retry exhausted reason=" + reason);
            return;
        }
        int attempt = ++attachRetry;
        handler.postDelayed(() -> {
            if (released || !outputWanted || holder != desiredHolder || surfaceReady) return;
            Log.i(TAG, "mpv surface attach retry=" + attempt + " reason=" + reason);
            attachToSurface(holder, reason + "-retry");
        }, 120);
    }

    /** Self-heal, called from the 500ms poll: if the UI wants output
     *  and a file is loaded but mpv is not actually rendering into
     *  the desired holder's current valid surface (missed callback,
     *  deferred attach, vid left at no, surface swapped under us),
     *  re-attach. This makes every callback ordering converge. */
    private void verifySurfaceOutput() {
        if (mpv == null || !outputWanted || !fileLoaded || userDisabledVideo) return;
        if (desiredHolder == null) {
            // TextureView/wallpaper output has no holder to verify.
            if (!surfaceReady) Log.w(TAG, "mpv surface verify noHolder notReady");
            return;
        }
        Surface surface = desiredHolder.getSurface();
        if (surface == null || !surface.isValid()) return;
        String vid = mpv.getPropertyString("vid");
        if (!surfaceReady || attachedSurface != surface || "no".equals(vid)) {
            Log.w(TAG, "mpv surface verify reattach ready=" + surfaceReady
                    + " swapped=" + (attachedSurface != surface) + " vid=" + vid);
            attachToSurface(desiredHolder, "pollVerify");
        }
    }

    private void detachFromSurface(String reason) {
        attachedSurface = null;
        if (mpv == null) {
            releaseOwnedSurface();
            return;
        }
        // Idempotent and order-proof: even when surfaceReady is
        // already false (attach deferred / double detach / clear
        // after destroy), still save a live vid and force vid=no so
        // the VO never keeps rendering into a dead surface. A vid
        // already at "no" never overwrites the saved track.
        String vid = mpv.getPropertyString("vid");
        if (vid != null && !"no".equals(vid) && !"auto".equals(vid)) savedVid = vid;
        else if (vid != null && "auto".equals(vid) && savedVid == null) savedVid = vid;
        boolean wasReady = surfaceReady;
        surfaceReady = false;
        firstFrame = false;
        mpv.setPropertyString("vid", "no");
        mpv.setOptionString("force-window", "no");
        mpv.detachSurface();
        releaseOwnedSurface();
        Log.i(TAG, "mpv surface detach vid=no audioOnly reason=" + reason
                + " wasReady=" + wasReady + " savedVid=" + savedVid);
    }

    private void releaseOwnedSurface() {
        if (ownedSurface == null) return;
        ownedSurface.release();
        ownedSurface = null;
        Log.i(TAG, "mpv ownedSurface released");
    }

    private void applySurfaceSize(int width, int height) {
        if (width <= 0 || height <= 0) return;
        surfaceWidth = width;
        surfaceHeight = height;
        if (mpv != null && surfaceReady) {
            mpv.setPropertyString("android-surface-size", width + "x" + height);
            Log.i(TAG, "mpv surfaceSize=" + width + "x" + height
                    + " video=" + videoSize.width + "x" + videoSize.height);
        }
    }
    private boolean fileLoaded;
    private boolean pendingSubs;
    /** External subtitles added before the file loaded: mpv silently
     *  drops sub-add with no file, so they queue here and mount on
     *  file-loaded. Bound to the spec current at add time (null = no
     *  media yet, applies to the next load); a different spec starting
     *  drops entries bound to the old one instead of leaking them
     *  into an unrelated title. */
    private final List<PendingSub> pendingExternalSubs = new ArrayList<>();

    private record PendingSub(Sub sub, PlaySpec boundSpec) {
    }

    /** Surface we created ourselves from a TextureView (wallpaper):
     *  nobody else owns it, so detach/clear/release must release it
     *  or every wallpaper attach leaks a Surface. Holder surfaces
     *  stay owned by their SurfaceHolder and are never released. */
    private Surface ownedSurface;
    private int playbackState = Player.STATE_IDLE;
    private boolean playWhenReady;
    private boolean buffering;
    private boolean firstFrame;
    private long durationMs = C.TIME_UNSET;
    private long positionMs;
    private long bufferedMs;
    private float speed = 1f;
    private float volume = 1f;
    private int repeatMode = Player.REPEAT_MODE_OFF;
    private VideoSize videoSize = VideoSize.UNKNOWN;
    private Tracks tracks = Tracks.EMPTY;
    private PlaybackException playerError;
    private TrackSelectionParameters trackParams = TrackSelectionParameters.DEFAULT;
    private int audioChannels = Format.NO_VALUE;
    private String lastError = "";

    public MpvPlayerEngine(int decode, Player.Listener listener) {
        this.decode = decode;
        this.player = new MpvPlayer();
        if (listener != null) player.addListener(listener);
        initMpv();
        handler.post(poll);
    }

    private void initMpv() {
        Context context = App.get();
        try {
            mpv = MPVLib.create(context);
        } catch (Throwable e) {
            Log.e(TAG, "libmpv create failed", e);
            mpv = null;
            return;
        }
        File configDir = new File(context.getFilesDir(), "mpv");
        if (!configDir.exists()) configDir.mkdirs();
        File conf = new File(configDir, "mpv.conf");
        if (!conf.exists()) {
            try (FileWriter writer = new FileWriter(conf)) {
                writer.write("# Easy TV mpv user config. Options here override defaults.\n");
            } catch (Exception ignored) {
            }
        }
        mpv.setOptionString("config", "yes");
        mpv.setOptionString("config-dir", configDir.getAbsolutePath());
        mpv.setOptionString("vo", PlayerSetting.isMpvGpuNext() ? "gpu-next" : "gpu");
        mpv.setOptionString("gpu-context", "android");
        if (PlayerSetting.isMpvVulkan()) mpv.setOptionString("gpu-api", "vulkan");
        mpv.setOptionString("hwdec", decode == HARD ? "mediacodec,mediacodec-copy,no" : "no");
        // Buffering: small cache + low resume threshold caused the
        // stop-start stutter (same root cause as the live apps). Cache
        // deep, readahead far, and let the user's buffer multiplier
        // (1..10, default 1) scale it further.
        int buffer = com.xlz.android.tv.setting.PlayerSetting.getBuffer();
        mpv.setOptionString("cache", "yes");
        mpv.setOptionString("cache-secs", String.valueOf(120 * buffer));
        mpv.setOptionString("demuxer-readahead-secs", String.valueOf(60 * buffer));
        mpv.setOptionString("demuxer-max-bytes", Math.min(512, 256 * buffer) + "MiB");
        mpv.setOptionString("demuxer-max-back-bytes", Math.min(128, 64 * buffer) + "MiB");
        mpv.setOptionString("network-timeout", "30");
        mpv.setOptionString("stream-buffer-size", "4MiB");
        mpv.setOptionString("cache-pause", "yes");
        mpv.setOptionString("cache-pause-initial", "no");
        mpv.setOptionString("cache-pause-wait", "5");
        mpv.setOptionString("force-window", "no");
        // Keep the file loaded at EOF so replay (seek+play) works.
        mpv.setOptionString("keep-open", "yes");
        MpvScale.Props scale = MpvScale.forMode(scaleMode);
        mpv.setOptionString("keepaspect", scale.keepAspect() ? "yes" : "no");
        mpv.setOptionString("panscan", String.valueOf(scale.panscan()));
        mpv.setOptionString("video-aspect-override", scale.aspectOverride());
        mpv.setOptionString("video-zoom", String.valueOf(scale.videoZoom()));
        mpv.setOptionString("ytdl", "no");
        mpv.setOptionString("tls-verify", "yes");
        String ca = MpvCaBundle.file(context);
        if (ca != null) mpv.setOptionString("tls-ca-file", ca);
        else {
            // No roots to verify against: verification would kill every
            // https stream. Public CDN streams carry no credentials, so
            // play unverified rather than not at all, and say so.
            mpv.setOptionString("tls-verify", "no");
            Log.w(TAG, "mpvTlsVerifyOffNoCaBundle");
        }
        if (DecodeSetting.isAudioPassThrough()) {
            mpv.setOptionString("audio-spdif", "ac3,eac3,dts,dts-hd,truehd");
        }
        mpv.setOptionString("sub-auto", "fuzzy");
        mpv.setOptionString("sub-codepage", "auto");
        mpv.init();
        mpv.addObserver(this);
        mpv.observeProperty("pause", MPVLib.MpvFormat.MPV_FORMAT_FLAG);
        mpv.observeProperty("paused-for-cache", MPVLib.MpvFormat.MPV_FORMAT_FLAG);
        mpv.observeProperty("track-list/count", MPVLib.MpvFormat.MPV_FORMAT_INT64);
        mpv.observeProperty("width", MPVLib.MpvFormat.MPV_FORMAT_INT64);
        mpv.observeProperty("height", MPVLib.MpvFormat.MPV_FORMAT_INT64);
        setSubtitleStyle();
        Log.i(TAG, "mpv version=" + mpv.getPropertyString("mpv-version")
                + " ffmpeg=" + mpv.getPropertyString("ffmpeg-version"));
        Log.i(TAG, "mpv init vo=" + (PlayerSetting.isMpvGpuNext() ? "gpu-next" : "gpu")
                + " vulkan=" + PlayerSetting.isMpvVulkan() + " hwdec=" + (decode == HARD));
    }

    public boolean isAvailable() {
        return mpv != null;
    }

    @Override
    public Type getType() {
        return Type.MPV;
    }

    @Override
    public Player getPlayer() {
        return player;
    }

    @Override
    public int getAudioChannelCount() {
        return audioChannels;
    }

    @Override
    public void release() {
        if (released) return;
        released = true;
        if (surfaceHolder != null) surfaceHolder.removeCallback(surfaceCallback);
        surfaceHolder = null;
        desiredHolder = null;
        outputWanted = false;
        attachedSurface = null;
        surfaceReady = false;
        handler.removeCallbacksAndMessages(null);
        pendingExternalSubs.clear();
        if (mpv != null) {
            try {
                mpv.removeObserver(this);
                mpv.command(new String[]{"stop"});
                mpv.detachSurface();
                mpv.destroy();
            } catch (Throwable ignored) {
            }
            mpv = null;
        }
        releaseOwnedSurface();
    }

    @Override
    public void setScaleMode(int mode) {
        scaleMode = MpvScale.clamp(mode);
        applyScaleMode("set");
    }

    /**
     * Push the scale mode into mpv. Called at init (as options), before
     * every loadfile and on file-loaded so the first playback already uses
     * it, and whenever the user cycles the scale button.
     */
    private void applyScaleMode(String where) {
        if (mpv == null) return;
        MpvScale.Props scale = MpvScale.forMode(scaleMode);
        mpv.setPropertyBoolean("keepaspect", scale.keepAspect());
        mpv.setPropertyDouble("panscan", scale.panscan());
        mpv.setPropertyString("video-aspect-override", scale.aspectOverride());
        mpv.setPropertyDouble("video-zoom", scale.videoZoom());
        Log.i(TAG, "mpv scaleMode=" + scaleMode + " where=" + where
                + " keepaspect=" + mpv.getPropertyBoolean("keepaspect")
                + " panscan=" + mpv.getPropertyDouble("panscan")
                + " aspectOverride=" + mpv.getPropertyString("video-aspect-override")
                + " surface=" + surfaceWidth + "x" + surfaceHeight
                + " video=" + videoSize.width + "x" + videoSize.height);
    }

    @Override
    public void setDecode(int decode) {
        if (this.decode == decode) return;
        this.decode = decode;
        if (mpv != null) {
            mpv.setPropertyString("hwdec", decode == HARD ? "mediacodec,mediacodec-copy,no" : "no");
            Log.i(TAG, "mpv hwdec=" + (decode == HARD));
        }
    }

    @Override
    public void start(PlaySpec spec, long startPositionMs) {
        if (spec == null || spec.getUrl() == null || spec.getUrl().isEmpty()) {
            fail("empty play url");
            return;
        }
        generation++;
        if (!watchdogReload) stallReloads = 0;
        watchdogReload = false;
        // Live streams have no seekable start point: an accumulated live
        // position passed as start= lands outside the HLS window and the
        // stream EOFs/errors (EPG metadata reloads used to do exactly this).
        if (spec.isLive() || MpvFormat.isLiveUrl(spec.getUrl())) startPositionMs = 0;
        this.spec = spec;
        // Queued external subtitles bound to a previous spec belong to
        // that title; unbound ones (added before any media) and ones
        // bound to this spec mount on file-loaded.
        pendingExternalSubs.removeIf(pending -> pending.boundSpec() != null && pending.boundSpec() != spec);
        playerError = null;
        fileLoaded = false;
        firstFrame = false;
        pendingSubs = true;
        durationMs = C.TIME_UNSET;
        positionMs = Math.max(0, startPositionMs);
        bufferedMs = 0;
        tracks = Tracks.EMPTY;
        videoSize = VideoSize.UNKNOWN;
        playbackState = Player.STATE_BUFFERING;
        playWhenReady = true;
        buffering = false;
        audioChannels = Format.NO_VALUE;
        lastError = "";
        savedVid = null;
        lastAdvancePosMs = -1;
        lastAdvanceAtMs = System.currentTimeMillis();
        if (mpv == null) {
            fail("libmpv unavailable");
            return;
        }
        applyHeaders(spec);
        applyScaleMode("start");
        // Per-file leftovers must not leak into the next episode/channel.
        mpv.setPropertyDouble("sub-delay", 0);
        mpv.setPropertyDouble("audio-delay", 0);
        mpv.setPropertyString("secondary-sid", "no");
        mpv.setPropertyBoolean("pause", false);
        mpv.setPropertyDouble("speed", speed);
        String url = spec.getUrl();
        Log.i(TAG, "mpv loadfile startMs=" + startPositionMs + " url=" + redact(url));
        if (startPositionMs > 0) {
            mpv.command(new String[]{"loadfile", url, "replace", "-1",
                    "start=" + String.format(Locale.US, "%.3f", startPositionMs / 1000.0)});
        } else {
            mpv.command(new String[]{"loadfile", url, "replace"});
        }
        player.invalidate();
    }

    private static String redact(String url) {
        if (url == null) return "null";
        int q = url.indexOf('?');
        return q > 0 ? url.substring(0, q) + "?…" : url;
    }

    private void applyHeaders(PlaySpec spec) {
        Map<String, String> headers = spec.getHeaders();
        String ua = "";
        StringBuilder fields = new StringBuilder();
        if (headers != null) {
            for (Map.Entry<String, String> e : headers.entrySet()) {
                if (e.getKey() == null || e.getValue() == null) continue;
                if (e.getKey().equalsIgnoreCase("User-Agent")) ua = e.getValue();
                else if (e.getKey().equalsIgnoreCase("Referer") || e.getKey().equalsIgnoreCase("Referrer")) {
                    mpv.setPropertyString("referrer", e.getValue());
                } else {
                    if (fields.length() > 0) fields.append(',');
                    fields.append(e.getKey()).append(": ").append(e.getValue());
                }
            }
        }
        // Always write both: only setting them when present leaks the
        // previous stream's UA/headers onto the next one.
        if (headers == null || headers.keySet().stream().noneMatch(k -> k != null && (k.equalsIgnoreCase("Referer") || k.equalsIgnoreCase("Referrer")))) {
            mpv.setPropertyString("referrer", "");
        }
        mpv.setPropertyString("user-agent", ua);
        mpv.setPropertyString("http-header-fields", fields.toString());
    }

    @Override
    public void stop() {
        generation++;
        playbackState = Player.STATE_IDLE;
        playWhenReady = false;
        fileLoaded = false;
        buffering = false;
        firstFrame = false;
        if (mpv != null) {
            mpv.setPropertyBoolean("pause", true);
            mpv.command(new String[]{"stop"});
        }
        player.invalidate();
    }

    @Override
    public boolean addSubtitle(Sub sub) {
        if (mpv == null || sub == null || sub.getUrl().isEmpty()) return false;
        if (!fileLoaded) {
            // sub-add with no file loaded is silently dropped by mpv;
            // queue it and mount on file-loaded instead of losing it.
            pendingExternalSubs.removeIf(pending -> pending.sub().getUrl().equals(sub.getUrl()));
            pendingExternalSubs.add(new PendingSub(sub, spec));
            Log.i(TAG, "mpv sub-add queued " + sub.getName() + " bound=" + (spec != null));
            return true;
        }
        doAddSubtitle(sub);
        return true;
    }

    private void doAddSubtitle(Sub sub) {
        // Explicitly adding a subtitle undoes a previous "subtitles
        // off" and drops the stale text override, or the next params
        // change (e.g. audio track) would switch back to the old one.
        trackParams = trackParams.buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                .clearOverridesOfType(C.TRACK_TYPE_TEXT)
                .build();
        mpv.command(new String[]{"sub-add", sub.getUrl(), "select", sub.getName(), sub.getLang()});
        Log.i(TAG, "mpv sub-add " + sub.getName());
        logSubtitleState("sub-add");
    }

    private void flushPendingExternalSubs() {
        if (pendingExternalSubs.isEmpty() || mpv == null) return;
        List<PendingSub> queued = new ArrayList<>(pendingExternalSubs);
        pendingExternalSubs.clear();
        for (PendingSub pending : queued) {
            // PlayerManager.setSub also put it in the spec, and
            // addSpecSubtitles just mounted it as forced/select;
            // adding it again would duplicate the track.
            if (spec != null && spec.getSubs() != null
                    && spec.getSubs().stream().anyMatch(s -> s != null && s.isForced() && pending.sub().getUrl().equals(s.getUrl()))) {
                trackParams = trackParams.buildUpon()
                        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                        .clearOverridesOfType(C.TRACK_TYPE_TEXT)
                        .build();
                Log.i(TAG, "mpv sub-add queued already in spec " + pending.sub().getName());
                continue;
            }
            Log.i(TAG, "mpv sub-add queued flush " + pending.sub().getName());
            doAddSubtitle(pending.sub());
        }
    }

    private void logSubtitleState(String where) {
        handler.postDelayed(() -> {
            if (mpv != null) Log.i(TAG, "mpv subtitleState where=" + where
                    + " sid=" + mpv.getPropertyString("sid")
                    + " secondary-sid=" + mpv.getPropertyString("secondary-sid"));
        }, 300);
    }

    private void addSpecSubtitles() {
        if (!pendingSubs || spec == null || spec.getSubs() == null) return;
        pendingSubs = false;
        for (Sub sub : spec.getSubs()) {
            if (sub == null || sub.getUrl().isEmpty()) continue;
            String flag = sub.isForced() ? "select" : "auto";
            mpv.command(new String[]{"sub-add", sub.getUrl(), flag, sub.getName(), sub.getLang()});
        }
    }

    @Override
    public void setSubtitleStyle() {
        if (mpv == null) return;
        try {
            float scale = SubtitleSetting.getScale();
            mpv.setPropertyDouble("sub-font-size", 55.0 * scale);
            mpv.setPropertyString("sub-color", color(SubtitleSetting.getTextColor()));
            mpv.setPropertyString("sub-back-color", color(SubtitleSetting.getBackgroundColor()));
            mpv.setPropertyString("sub-border-color", color(SubtitleSetting.getEdgeColor()));
            mpv.setPropertyDouble("sub-border-size", SubtitleSetting.getEdgeWidth());
            mpv.setPropertyDouble("sub-shadow-offset", SubtitleSetting.getShadow());
            mpv.setPropertyDouble("sub-pos", 100.0 - Math.max(0, SubtitleSetting.getPosition()));
            mpv.setPropertyBoolean("sub-ass-override", SubtitleSetting.getStyleSource() != SubtitleSetting.STYLE_SOURCE_ORIGINAL);
            int secondary = SubtitleSetting.getSecondaryTrackId();
            mpv.setPropertyString("secondary-sid", secondary >= 0 ? String.valueOf(secondary) : "no");
            mpv.setPropertyDouble("secondary-sub-pos", 100.0 - Math.max(0, SubtitleSetting.getSecondaryPosition()));
        } catch (Throwable e) {
            Log.w(TAG, "mpv subtitle style failed", e);
        }
    }

    private static String color(int argb) {
        return String.format(Locale.US, "#%02X%02X%02X%02X",
                Color.alpha(argb), Color.red(argb), Color.green(argb), Color.blue(argb));
    }

    @Override
    public List<Chapter> getChapters() {
        return readList("chapter-list", "title", "time");
    }

    @Override
    public void selectChapter(int index) {
        if (mpv == null) return;
        mpv.setPropertyInt("chapter", index);
        Log.i(TAG, "mpv chapter select index=" + index);
        handler.postDelayed(() -> {
            if (mpv != null) Log.i(TAG, "mpv chapter now=" + mpv.getPropertyInt("chapter")
                    + " timePos=" + mpv.getPropertyDouble("time-pos"));
        }, 1000);
    }

    @Override
    public int getCurrentChapter() {
        if (mpv == null || !fileLoaded) return -1;
        Integer chapter = mpv.getPropertyInt("chapter");
        return chapter == null ? -1 : chapter;
    }

    @Override
    public List<Chapter> getEditions() {
        return readList("edition-list", "title", null);
    }

    @Override
    public void selectEdition(int index) {
        if (mpv == null) return;
        mpv.setPropertyInt("edition", index);
        Log.i(TAG, "mpv edition select index=" + index);
        handler.postDelayed(() -> {
            if (mpv != null) Log.i(TAG, "mpv edition now=" + mpv.getPropertyInt("edition")
                    + " timePos=" + mpv.getPropertyDouble("time-pos"));
        }, 1000);
    }

    @Override
    public int getCurrentEdition() {
        if (mpv == null || !fileLoaded) return -1;
        Integer edition = mpv.getPropertyInt("edition");
        return edition == null ? -1 : edition;
    }

    private List<Chapter> readList(String list, String titleKey, @Nullable String timeKey) {
        List<Chapter> result = new ArrayList<>();
        if (mpv == null || !fileLoaded) return result;
        Integer count = mpv.getPropertyInt(list + "/count");
        if (count == null) return result;
        for (int i = 0; i < count; i++) {
            String title = mpv.getPropertyString(list + "/" + i + "/" + titleKey);
            long pos = 0;
            if (timeKey != null) {
                Double time = mpv.getPropertyDouble(list + "/" + i + "/" + timeKey);
                if (time != null) pos = (long) (time * 1000);
            }
            result.add(new Chapter(i, title == null || title.isEmpty() ? String.valueOf(i + 1) : title, pos));
        }
        return result;
    }

    @Override
    public long getTextOffsetMs() {
        if (mpv == null) return 0;
        Double delay = mpv.getPropertyDouble("sub-delay");
        return delay == null ? 0 : Math.round(delay * 1000);
    }

    @Override
    public void setTextOffsetMs(long offsetMs) {
        if (mpv != null) mpv.setPropertyDouble("sub-delay", offsetMs / 1000.0);
    }

    @Override
    public long getAudioOffsetMs() {
        if (mpv == null) return 0;
        Double delay = mpv.getPropertyDouble("audio-delay");
        return delay == null ? 0 : Math.round(delay * 1000);
    }

    @Override
    public void setAudioOffsetMs(long offsetMs) {
        if (mpv != null) mpv.setPropertyDouble("audio-delay", offsetMs / 1000.0);
    }

    @Override
    public String getErrorMessage(PlaybackException e) {
        return lastError.isEmpty() ? "mpv playback error" : lastError;
    }

    @Override
    public ErrorAction handleError(PlaybackException e) {
        // No fallback kernel: mpv is the only engine, errors are fatal.
        return ErrorAction.FATAL;
    }

    private void fail(String message) {
        // Stop the old stream: error UI over still-playing audio is a
        // kernel-state leak (empty-URL start used to do exactly this).
        if (mpv != null) {
            mpv.setPropertyBoolean("pause", true);
            mpv.command(new String[]{"stop"});
        }
        lastError = message;
        playbackState = Player.STATE_IDLE;
        fileLoaded = false;
        buffering = false;
        playWhenReady = false;
        playerError = new PlaybackException(message, null, PlaybackException.ERROR_CODE_IO_UNSPECIFIED);
        Log.e(TAG, "mpv error: " + message);
        player.invalidate();
    }

    // ---- mpv events (called on mpv's event thread) ----

    @Override
    public void event(int eventId) {
        int gen = generation;
        handler.post(() -> {
            if (released || gen != generation) return;
            if (eventId == MPVLib.MpvEvent.MPV_EVENT_FILE_LOADED) {
                fileLoaded = true;
                playerError = null;
                playbackState = Player.STATE_READY;
                applyScaleMode("file-loaded");
                addSpecSubtitles();
                flushPendingExternalSubs();
                if (trackParams.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT)) {
                    // mpv auto-selects a subtitle per file; a previous
                    // "subtitles off" (incl. dual) must survive reloads
                    // and episode switches. A queued external subtitle
                    // above already cleared the disabled flag.
                    mpv.setPropertyString("sid", "no");
                    mpv.setPropertyString("secondary-sid", "no");
                    Log.i(TAG, "mpv subtitles off reasserted on file-loaded");
                }
                refreshTracks();
                refreshVideoSize();
                Log.i(TAG, "mpv file-loaded durationMs=" + durationMs);
                player.invalidate();
            } else if (eventId == MPVLib.MpvEvent.MPV_EVENT_VIDEO_RECONFIG) {
                refreshVideoSize();
                // VO (re)created for this stream: re-assert the surface
                // size so first playback scales like later ones.
                if (surfaceWidth > 0) applySurfaceSize(surfaceWidth, surfaceHeight);
                if (videoSize.width > 0 && !firstFrame) {
                    firstFrame = true;
                    Log.i(TAG, "mpv firstFrame " + videoSize.width + "x" + videoSize.height);
                }
                player.invalidate();
            } else if (eventId == MPVLib.MpvEvent.MPV_EVENT_AUDIO_RECONFIG) {
                refreshTracks();
                player.invalidate();
            } else if (eventId == MPVLib.MpvEvent.MPV_EVENT_PLAYBACK_RESTART) {
                if (fileLoaded && playbackState != Player.STATE_ENDED) playbackState = Player.STATE_READY;
                player.invalidate();
            }
        });
    }

    @Override
    public void eventEndFile(int reason, int error) {
        int gen = generation;
        handler.post(() -> {
            if (released || gen != generation) return;
            Log.i(TAG, "mpv end-file reason=" + reason + " error=" + error);
            if (reason == MPVLib.MpvEndFileReason.MPV_END_FILE_REASON_EOF) {
                playbackState = Player.STATE_ENDED;
                playWhenReady = false;
                player.invalidate();
            } else if (reason == MPVLib.MpvEndFileReason.MPV_END_FILE_REASON_ERROR) {
                // Ignore late errors from a stream already stopped/replaced.
                if (playbackState != Player.STATE_IDLE) fail("mpv error " + error);
            }
        });
    }

    @Override
    public void eventProperty(String name, boolean value) {
        int gen = generation;
        handler.post(() -> {
            if (released || gen != generation) return;
            if (name.equals("paused-for-cache")) {
                if (value && !buffering) Log.i(TAG, "mpv buffering start");
                if (!value && buffering) Log.i(TAG, "mpv buffering end");
                buffering = value;
                if (fileLoaded && playbackState != Player.STATE_ENDED) playbackState = value ? Player.STATE_BUFFERING : Player.STATE_READY;
                player.invalidate();
            } else if (name.equals("pause")) {
                playWhenReady = !value;
                player.invalidate();
            }
        });
    }

    @Override
    public void eventProperty(String name, long value) {
        int gen = generation;
        handler.post(() -> {
            if (released || gen != generation) return;
            if (name.equals("track-list/count")) {
                refreshTracks();
                player.invalidate();
            } else if (name.equals("width") || name.equals("height")) {
                refreshVideoSize();
                player.invalidate();
            }
        });
    }

    private final Runnable poll = new Runnable() {
        @Override
        public void run() {
            if (released) return;
            verifySurfaceOutput();
            if (mpv != null && fileLoaded) {
                Double pos = mpv.getPropertyDouble("time-pos");
                if (pos != null) positionMs = Math.max(0, (long) (pos * 1000));
                Double dur = mpv.getPropertyDouble("duration");
                boolean live = spec != null && (spec.isLive() || MpvFormat.isLiveUrl(spec.getUrl()));
                long newDuration = live || dur == null || dur <= 0 ? C.TIME_UNSET : (long) (dur * 1000);
                Double cache = mpv.getPropertyDouble("demuxer-cache-time");
                bufferedMs = cache == null ? positionMs : Math.max(positionMs, (long) (cache * 1000));
                boolean changed = newDuration != durationMs;
                durationMs = newDuration;
                if (videoSize.width == 0) {
                    refreshVideoSize();
                    changed = videoSize.width > 0;
                }
                if (changed) player.invalidate();
                // Stall watchdog: network loss leaves mpv in cache-pause
                // forever without an error. No position advance for 30s
                // while intending to play -> reload same spec (VOD at
                // position, live at edge), capped, then fail for fallback.
                long now = System.currentTimeMillis();
                if (positionMs != lastAdvancePosMs) {
                    lastAdvancePosMs = positionMs;
                    lastAdvanceAtMs = now;
                } else if (playWhenReady && spec != null && now - lastAdvanceAtMs > 30_000) {
                    lastAdvanceAtMs = now;
                    if (++stallReloads > 3) {
                        Log.e(TAG, "mpv stall watchdog give up reloads=" + stallReloads);
                        fail("stall timeout");
                    } else {
                        Log.i(TAG, "mpv stall watchdog reload=" + stallReloads + " posMs=" + positionMs);
                        watchdogReload = true;
                        start(spec, spec.isLive() ? 0 : positionMs);
                    }
                }
            }
            handler.postDelayed(this, POLL_MS);
        }
    };

    private void refreshVideoSize() {
        if (mpv == null) return;
        Integer w = mpv.getPropertyInt("width");
        Integer h = mpv.getPropertyInt("height");
        if (w == null || h == null || w <= 0 || h <= 0) return;
        Integer rotate = mpv.getPropertyInt("video-params/rotate");
        float ratio = 1f;
        Double par = mpv.getPropertyDouble("video-params/par");
        if (par != null && par > 0) ratio = par.floatValue();
        videoSize = new VideoSize(w, h, rotate == null ? 0 : rotate, ratio);
    }

    private void refreshTracks() {
        if (mpv == null) return;
        Integer count = mpv.getPropertyInt("track-list/count");
        if (count == null || count == 0) {
            tracks = Tracks.EMPTY;
            return;
        }
        List<Tracks.Group> groups = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            String prefix = "track-list/" + i + "/";
            String type = mpv.getPropertyString(prefix + "type");
            int trackType = MpvFormat.trackType(type);
            if (trackType == C.TRACK_TYPE_UNKNOWN) continue;
            Long id = mpv.getPropertyLong(prefix + "id");
            if (id == null) continue;
            String codec = mpv.getPropertyString(prefix + "codec");
            String title = mpv.getPropertyString(prefix + "title");
            String lang = mpv.getPropertyString(prefix + "lang");
            Boolean selected = mpv.getPropertyBoolean(prefix + "selected");
            Boolean isDefault = mpv.getPropertyBoolean(prefix + "default");
            Boolean forced = mpv.getPropertyBoolean(prefix + "forced");
            Format.Builder format = new Format.Builder()
                    .setId(MpvFormat.formatId(trackType, id))
                    .setLabel(title)
                    .setLanguage(lang)
                    .setCodecs(codec)
                    .setSampleMimeType(MpvFormat.mimeType(codec, trackType))
                    .setSelectionFlags((Boolean.TRUE.equals(isDefault) ? C.SELECTION_FLAG_DEFAULT : 0)
                            | (Boolean.TRUE.equals(forced) ? C.SELECTION_FLAG_FORCED : 0));
            if (trackType == C.TRACK_TYPE_VIDEO) {
                Integer w = mpv.getPropertyInt(prefix + "demux-w");
                Integer h = mpv.getPropertyInt(prefix + "demux-h");
                Double fps = mpv.getPropertyDouble(prefix + "demux-fps");
                if (w != null) format.setWidth(w);
                if (h != null) format.setHeight(h);
                if (fps != null && fps > 0) format.setFrameRate(fps.floatValue());
            } else if (trackType == C.TRACK_TYPE_AUDIO) {
                Integer channels = mpv.getPropertyInt(prefix + "demux-channel-count");
                Integer rate = mpv.getPropertyInt(prefix + "demux-samplerate");
                if (channels != null) {
                    format.setChannelCount(channels);
                    if (Boolean.TRUE.equals(selected)) audioChannels = channels;
                }
                if (rate != null) format.setSampleRate(rate);
            }
            Long bitrate = mpv.getPropertyLong(prefix + "demux-bitrate");
            if (bitrate != null && bitrate > 0) format.setAverageBitrate(bitrate.intValue());
            TrackGroup group = new TrackGroup(MpvFormat.formatId(trackType, id), format.build());
            groups.add(new Tracks.Group(group, false,
                    new int[]{C.FORMAT_HANDLED},
                    new boolean[]{Boolean.TRUE.equals(selected)}));
        }
        tracks = new Tracks(groups);
        Log.i(TAG, "mpv tracks=" + groups.size());
    }

    private void applyTrackSelection(TrackSelectionParameters params) {
        trackParams = params;
        userDisabledVideo = params.disabledTrackTypes.contains(C.TRACK_TYPE_VIDEO);
        if (mpv == null) return;
        for (int type : new int[]{C.TRACK_TYPE_VIDEO, C.TRACK_TYPE_AUDIO, C.TRACK_TYPE_TEXT}) {
            String property = MpvFormat.selectionProperty(type);
            if (params.disabledTrackTypes.contains(type)) {
                mpv.setPropertyString(property, "no");
                // Dual subtitles: "off" means both, or the secondary
                // track keeps showing after the primary is disabled.
                if (type == C.TRACK_TYPE_TEXT) mpv.setPropertyString("secondary-sid", "no");
                Log.i(TAG, "mpv select " + property + "=no disabled");
                continue;
            }
            for (TrackSelectionOverride override : params.overrides.values()) {
                if (override.getType() != type || override.trackIndices.isEmpty()) continue;
                Format format = override.mediaTrackGroup.getFormat(override.trackIndices.get(0));
                long id = MpvFormat.mpvTrackId(format.id);
                if (id >= 0) {
                    mpv.setPropertyString(property, String.valueOf(id));
                    Log.i(TAG, "mpv select " + property + "=" + id);
                    if (type == C.TRACK_TYPE_TEXT) {
                        // Selecting a track after "off" restores the
                        // configured secondary (dual) subtitle too.
                        int secondary = SubtitleSetting.getSecondaryTrackId();
                        mpv.setPropertyString("secondary-sid", secondary >= 0 ? String.valueOf(secondary) : "no");
                    }
                }
            }
        }
        handler.postDelayed(() -> {
            refreshTracks();
            player.invalidate();
        }, 300);
        logSubtitleState("trackSelection");
    }

    // ---- Media3 Player face ----

    @UnstableApi
    private class MpvPlayer extends SimpleBasePlayer {

        MpvPlayer() {
            super(Looper.getMainLooper());
        }

        void invalidate() {
            if (Looper.myLooper() == Looper.getMainLooper()) invalidateState();
            else handler.post(this::invalidateState);
        }

        @NonNull
        @Override
        protected State getState() {
            Player.Commands commands = new Player.Commands.Builder().addAll(
                    Player.COMMAND_PLAY_PAUSE, Player.COMMAND_PREPARE, Player.COMMAND_STOP,
                    Player.COMMAND_SEEK_TO_DEFAULT_POSITION, Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
                    Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
                    Player.COMMAND_SET_SPEED_AND_PITCH, Player.COMMAND_SET_REPEAT_MODE,
                    Player.COMMAND_SET_VOLUME, Player.COMMAND_GET_VOLUME,
                    Player.COMMAND_SET_TRACK_SELECTION_PARAMETERS,
                    Player.COMMAND_GET_CURRENT_MEDIA_ITEM, Player.COMMAND_GET_TIMELINE,
                    Player.COMMAND_GET_METADATA, Player.COMMAND_GET_TRACKS,
                    Player.COMMAND_SET_MEDIA_ITEM, Player.COMMAND_CHANGE_MEDIA_ITEMS,
                    Player.COMMAND_SET_VIDEO_SURFACE,
                    Player.COMMAND_RELEASE).build();
            State.Builder state = new State.Builder()
                    .setAvailableCommands(commands)
                    .setPlaybackState(playbackState)
                    .setPlayWhenReady(playWhenReady, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
                    .setIsLoading(buffering || playbackState == Player.STATE_BUFFERING)
                    .setPlaybackParameters(new PlaybackParameters(speed))
                    .setRepeatMode(repeatMode)
                    .setVolume(volume)
                    .setVideoSize(videoSize)
                    .setTrackSelectionParameters(trackParams)
                    .setPlayerError(playerError)
                    .setNewlyRenderedFirstFrame(firstFrame);
            if (spec != null && spec.getUrl() != null) {
                MediaItem item = new MediaItem.Builder()
                        .setMediaId(spec.getKey() == null ? "mpv" : spec.getKey())
                        .setUri(spec.getUrl())
                        .setMediaMetadata(spec.getMetadata() == null
                                ? androidx.media3.common.MediaMetadata.EMPTY : spec.getMetadata())
                        .build();
                MediaItemData.Builder data = new MediaItemData.Builder("mpv")
                        .setMediaItem(item)
                        .setTracks(tracks)
                        .setDurationUs(durationMs == C.TIME_UNSET ? C.TIME_UNSET : durationMs * 1000)
                        .setIsSeekable(durationMs != C.TIME_UNSET)
                        .setIsDynamic(durationMs == C.TIME_UNSET);
                if (spec.isLive() || MpvFormat.isLiveUrl(spec.getUrl())) {
                    data.setLiveConfiguration(new MediaItem.LiveConfiguration.Builder().build());
                }
                state.setPlaylist(List.of(data.build()))
                        .setCurrentMediaItemIndex(0)
                        .setContentPositionMs(() -> positionMs)
                        .setContentBufferedPositionMs(() -> bufferedMs);
            } else {
                state.setPlaylist(List.of());
            }
            return state.build();
        }

        @Override
        protected ListenableFuture<?> handleSetPlayWhenReady(boolean value) {
            playWhenReady = value;
            if (mpv != null) mpv.setPropertyBoolean("pause", !value);
            invalidate();
            return Futures.immediateVoidFuture();
        }

        @Override
        protected ListenableFuture<?> handlePrepare() {
            // After stop/error the file is unloaded; prepare must reload it
            // or prepare()+play() from the UI plays nothing.
            if (!fileLoaded && spec != null && playbackState == Player.STATE_IDLE) {
                MpvPlayerEngine.this.start(spec, positionMs);
            }
            return Futures.immediateVoidFuture();
        }

        @Override
        protected ListenableFuture<?> handleStop() {
            // Qualified: unqualified stop() resolves to SimpleBasePlayer.stop()
            // (this inner class), recursing into handleStop until
            // StackOverflowError on exit/channel switch (v5.6.3 device crash).
            MpvPlayerEngine.this.stop();
            return Futures.immediateVoidFuture();
        }

        @Override
        protected ListenableFuture<?> handleRelease() {
            MpvPlayerEngine.this.release();
            return Futures.immediateVoidFuture();
        }

        @Override
        protected ListenableFuture<?> handleSeek(int mediaItemIndex, long positionMs, int seekCommand) {
            if (spec != null && MpvFormat.isLiveUrl(spec.getUrl())) {
                invalidate();
                return Futures.immediateVoidFuture();
            }
            if (mpv != null && fileLoaded) {
                mpv.command(new String[]{"seek", String.format(Locale.US, "%.3f", Math.max(0, positionMs) / 1000.0), "absolute"});
                MpvPlayerEngine.this.positionMs = positionMs;
            }
            invalidate();
            return Futures.immediateVoidFuture();
        }

        @Override
        protected ListenableFuture<?> handleSetPlaybackParameters(PlaybackParameters parameters) {
            speed = parameters.speed;
            if (mpv != null) mpv.setPropertyDouble("speed", speed);
            invalidate();
            return Futures.immediateVoidFuture();
        }

        @Override
        protected ListenableFuture<?> handleSetRepeatMode(int mode) {
            repeatMode = mode;
            if (mpv != null) mpv.setPropertyString("loop-file", mode == Player.REPEAT_MODE_ONE ? "inf" : "no");
            invalidate();
            return Futures.immediateVoidFuture();
        }

        @Override
        protected ListenableFuture<?> handleSetVolume(float value) {
            volume = value;
            if (mpv != null) mpv.setPropertyDouble("volume", value * 100.0);
            invalidate();
            return Futures.immediateVoidFuture();
        }

        @Override
        protected ListenableFuture<?> handleSetTrackSelectionParameters(TrackSelectionParameters params) {
            applyTrackSelection(params);
            invalidate();
            return Futures.immediateVoidFuture();
        }

        @Override
        protected ListenableFuture<?> handleSetMediaItems(List<MediaItem> items, int startIndex, long startPositionMs) {
            // Playback is driven through PlayerEngine.start(PlaySpec); a
            // bare MediaItem (media session / DLNA) still plays by URI.
            if (items.isEmpty()) {
                // clearMediaItems() on exit / channel switch.
                spec = null;
                MpvPlayerEngine.this.stop();
                invalidate();
                return Futures.immediateVoidFuture();
            }
            if (items.get(0).localConfiguration != null) {
                String uri = items.get(0).localConfiguration.uri.toString();
                if (spec != null && uri.equals(spec.getUrl())) {
                    // Same stream, new metadata only (EPG programme change /
                    // channel switch metadata publish). Reloading here used
                    // to restart live streams at the accumulated position
                    // with headers dropped, crashing live playback.
                    spec.setMetadata(items.get(0).mediaMetadata);
                    invalidate();
                    return Futures.immediateVoidFuture();
                }
                PlaySpec bare = PlaySpec.from(items.get(0).mediaId,
                        uri, null, items.get(0).mediaMetadata);
                start(bare, startPositionMs == C.TIME_UNSET ? 0 : startPositionMs);
            }
            return Futures.immediateVoidFuture();
        }

        // COMMAND_CHANGE_MEDIA_ITEMS covers add/remove/move/replace/clear.
        // Declaring it without these handlers crashed live channel switch
        // and VOD exit (Missing implementation to handle
        // COMMAND_CHANGE_MEDIA_ITEMS). Single-item mpv playlist: add at
        // index 0 plays it, remove of the only item stops, replace is
        // metadata-only when the URI is unchanged.
        @Override
        protected ListenableFuture<?> handleAddMediaItems(int index, List<MediaItem> items) {
            if (spec == null && !items.isEmpty()) {
                return handleSetMediaItems(items, 0, C.TIME_UNSET);
            }
            invalidate();
            return Futures.immediateVoidFuture();
        }

        @Override
        protected ListenableFuture<?> handleRemoveMediaItems(int fromIndex, int toIndex) {
            if (fromIndex <= 0) {
                spec = null;
                MpvPlayerEngine.this.stop();
            }
            invalidate();
            return Futures.immediateVoidFuture();
        }

        @Override
        protected ListenableFuture<?> handleMoveMediaItems(int fromIndex, int toIndex, int newIndex) {
            invalidate();
            return Futures.immediateVoidFuture();
        }

        @Override
        protected ListenableFuture<?> handleReplaceMediaItems(int fromIndex, int toIndex, List<MediaItem> items) {
            if (items.isEmpty()) return handleRemoveMediaItems(fromIndex, toIndex);
            return handleSetMediaItems(items, 0, C.TIME_UNSET);
        }

        @Override
        protected ListenableFuture<?> handleSetVideoOutput(@Nullable Object output) {
            SurfaceHolder holder = holderOf(output);
            if (holder != null) {
                desiredHolder = holder;
                outputWanted = true;
                // Register the lifecycle callback even when the surface
                // is not valid yet (resume races surface recreation):
                // surfaceCreated then performs the attach.
                if (holder != surfaceHolder) {
                    if (surfaceHolder != null) surfaceHolder.removeCallback(surfaceCallback);
                    surfaceHolder = holder;
                    holder.addCallback(surfaceCallback);
                }
                attachToSurface(holder, "setVideoOutput");
            } else {
                // TextureView (wallpaper): the Surface wrapping its
                // SurfaceTexture is created here and owned by us; it
                // must be released on detach/clear/release. A raw
                // Surface passed in stays caller-owned.
                Surface surface;
                if (output instanceof TextureView view) {
                    SurfaceTexture texture = view.getSurfaceTexture();
                    surface = texture == null ? null : new Surface(texture);
                } else {
                    surface = surfaceOf(output);
                }
                if (mpv != null && surface != null && surface.isValid()) {
                    desiredHolder = null;
                    outputWanted = true;
                    Surface previousOwned = ownedSurface;
                    ownedSurface = output instanceof TextureView ? surface : null;
                    mpv.attachSurface(surface);
                    attachedSurface = surface;
                    // mpv has moved to the new surface; the previous
                    // owned one can go now (releasing it while mpv was
                    // still rendering into it would black the picture).
                    if (previousOwned != null && previousOwned != surface) previousOwned.release();
                    if (fileLoaded && !userDisabledVideo && !surfaceReady) {
                        mpv.setPropertyString("vid", "no");
                    }
                    mpv.setPropertyString("vid", userDisabledVideo ? "no"
                            : (savedVid != null ? savedVid : "auto"));
                    mpv.setOptionString("force-window", "yes");
                    surfaceReady = true;
                    firstFrame = false;
                    Log.i(TAG, "mpv surface attach reason=setVideoOutputNoHolder owned=" + (ownedSurface == surface));
                    if (output instanceof TextureView view && view.getWidth() > 0) {
                        applySurfaceSize(view.getWidth(), view.getHeight());
                    } else if (surfaceWidth > 0) applySurfaceSize(surfaceWidth, surfaceHeight);
                } else if (surface != null && output instanceof TextureView) {
                    surface.release();
                }
            }
            return Futures.immediateVoidFuture();
        }

        @Nullable
        private SurfaceHolder holderOf(@Nullable Object output) {
            if (output instanceof SurfaceHolder holder) return holder;
            if (output instanceof SurfaceView view) return view.getHolder();
            return null;
        }

        @Override
        protected ListenableFuture<?> handleClearVideoOutput(@Nullable Object output) {
            SurfaceHolder holder = holderOf(output);
            if (holder != null && desiredHolder != null && holder != desiredHolder) {
                // Late clear for an old view (PiP swap) must not kill
                // the surface the UI already moved to.
                Log.i(TAG, "mpv clearVideoOutput ignored stale holder");
                return Futures.immediateVoidFuture();
            }
            outputWanted = false;
            attachRetry = 0;
            detachFromSurface("clearVideoOutput");
            return Futures.immediateVoidFuture();
        }

        @Nullable
        private Surface surfaceOf(@Nullable Object output) {
            if (output instanceof Surface surface) return surface;
            if (output instanceof SurfaceHolder holder) return holder.getSurface();
            if (output instanceof SurfaceView view) return view.getHolder().getSurface();
            if (output instanceof TextureView view) {
                SurfaceTexture texture = view.getSurfaceTexture();
                return texture == null ? null : new Surface(texture);
            }
            return null;
        }
    }
}
