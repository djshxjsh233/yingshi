package com.xlz.android.tv.player.engine;

import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Build;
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
import androidx.media3.common.MediaItem;
import androidx.media3.common.MediaMetadata;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.PlaybackParameters;
import androidx.media3.common.Player;
import androidx.media3.common.SimpleBasePlayer;
import androidx.media3.common.TrackSelectionParameters;
import androidx.media3.common.VideoSize;
import androidx.media3.common.util.UnstableApi;

import com.google.common.util.concurrent.Futures;
import com.google.common.util.concurrent.ListenableFuture;
import com.xlz.android.tv.App;
import com.xlz.android.tv.player.media.PlaySpec;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Fallback engine for Android 4.x TV boxes (API 19/20): libmpv's native
 * libraries link libmediandk (API 21+) and cannot even load there, and
 * no API-19 libmpv build exists (mpv-android dropped API 19 in 2016
 * because KitKat GLES drivers crash). The system MediaPlayer is the
 * platform MediaCodec hardware-decoding stack, present since API 1,
 * so this engine plays what the box's own decoders support
 * (H.264/AAC MP4, HLS, MPEG-TS, RTSP; HEVC/MKV depend on the vendor).
 * Same SimpleBasePlayer face as the mpv engine so PlayerView, the
 * media session and dialogs keep working. Pure-Java/Kotlin MediaCodec
 * plumbing would still need a demuxer (HLS/TS/MP4) in front of it;
 * the platform player already bundles both, hardware decode first.
 */
@UnstableApi
public class SystemPlayerEngine implements PlayerEngine {

    private static final String TAG = "SystemEngine";

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final SysPlayer player = new SysPlayer();
    private MediaPlayer mp;
    private PlaySpec spec;
    private SurfaceHolder holder;
    private Surface surface;
    private int playbackState = Player.STATE_IDLE;
    private boolean playWhenReady = true;
    private boolean prepared;
    private long pendingSeekMs;
    private long durationMs = C.TIME_UNSET;
    private VideoSize videoSize = VideoSize.UNKNOWN;
    private PlaybackException playerError;
    private float volume = 1f;
    private float speed = 1f;
    private int repeatMode = Player.REPEAT_MODE_OFF;
    private TrackSelectionParameters trackParams = TrackSelectionParameters.DEFAULT;
    private boolean firstFrame;
    private int generation;

    public SystemPlayerEngine(int decode, Player.Listener listener) {
        if (listener != null) player.addListener(listener);
    }

    @Override
    public Type getType() {
        return Type.SYSTEM;
    }

    @Override
    public Player getPlayer() {
        return player;
    }

    @Override
    public int getAudioChannelCount() {
        return 2;
    }

    @Override
    public void setDecode(int decode) {
        // System player always uses the platform (hardware) decoder.
    }

    @Override
    public void start(PlaySpec spec, long startPositionMs) {
        this.spec = spec;
        this.pendingSeekMs = Math.max(0, startPositionMs);
        this.playerError = null;
        this.firstFrame = false;
        final int gen = ++generation;
        releasePlayer();
        playbackState = Player.STATE_BUFFERING;
        player.invalidate();
        try {
            mp = new MediaPlayer();
            mp.setOnPreparedListener(p -> {
                if (gen != generation) return;
                prepared = true;
                durationMs = p.getDuration() > 0 ? p.getDuration() : C.TIME_UNSET;
                if (p.getVideoWidth() > 0) {
                    videoSize = new VideoSize(p.getVideoWidth(), p.getVideoHeight());
                }
                if (pendingSeekMs > 0) p.seekTo((int) pendingSeekMs);
                playbackState = Player.STATE_READY;
                if (playWhenReady) p.start();
                firstFrame = true;
                Log.i(TAG, "firstFrame prepared " + p.getVideoWidth() + "x" + p.getVideoHeight());
                player.invalidate();
            });
            mp.setOnInfoListener((p, what, extra) -> {
                if (gen != generation) return true;
                if (what == MediaPlayer.MEDIA_INFO_BUFFERING_START) {
                    playbackState = Player.STATE_BUFFERING;
                } else if (what == MediaPlayer.MEDIA_INFO_BUFFERING_END
                        || what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START) {
                    if (prepared) playbackState = Player.STATE_READY;
                    if (!firstFrame) Log.i(TAG, "firstFrame rendering start");
                    firstFrame = true;
                } else if (what == MediaPlayer.MEDIA_INFO_VIDEO_TRACK_LAGGING) {
                    Log.w(TAG, "video track lagging");
                }
                player.invalidate();
                return true;
            });
            mp.setOnVideoSizeChangedListener((p, w, h) -> {
                if (gen == generation && w > 0) {
                    videoSize = new VideoSize(w, h);
                    player.invalidate();
                }
            });
            mp.setOnCompletionListener(p -> {
                if (gen != generation) return;
                playbackState = Player.STATE_ENDED;
                player.invalidate();
            });
            mp.setOnErrorListener((p, what, extra) -> {
                if (gen != generation) return true;
                Log.e(TAG, "MediaPlayer error what=" + what + " extra=" + extra);
                playerError = new PlaybackException(
                        "System player error " + what + "/" + extra, null,
                        PlaybackException.ERROR_CODE_IO_UNSPECIFIED);
                playbackState = Player.STATE_IDLE;
                player.invalidate();
                return true;
            });
            applySurface();
            mp.setVolume(volume, volume);
            Map<String, String> headers = new HashMap<>();
            if (spec.getHeaders() != null) headers.putAll(spec.getHeaders());
            Uri uri = spec.getUri();
            if (uri != null && ("http".equals(uri.getScheme()) || "https".equals(uri.getScheme()))) {
                mp.setDataSource(App.get(), uri, headers);
            } else if (uri != null) {
                mp.setDataSource(App.get(), uri);
            } else {
                throw new IllegalStateException("empty url");
            }
            mp.prepareAsync();
        } catch (Throwable e) {
            Log.e(TAG, "start failed", e);
            playerError = new PlaybackException(String.valueOf(e.getMessage()), e,
                    PlaybackException.ERROR_CODE_IO_UNSPECIFIED);
            playbackState = Player.STATE_IDLE;
            player.invalidate();
        }
    }

    private void applySurface() {
        if (mp == null) return;
        try {
            if (holder != null) mp.setDisplay(holder);
            else if (surface != null) mp.setSurface(surface);
        } catch (Throwable e) {
            Log.w(TAG, "applySurface", e);
        }
    }

    private void releasePlayer() {
        prepared = false;
        if (mp != null) {
            try { mp.reset(); } catch (Throwable ignored) { }
            try { mp.release(); } catch (Throwable ignored) { }
            mp = null;
        }
    }

    @Override
    public void stop() {
        generation++;
        releasePlayer();
        playbackState = Player.STATE_IDLE;
        player.invalidate();
    }

    @Override
    public void release() {
        stop();
    }

    @Override
    public String getErrorMessage(PlaybackException e) {
        return e == null ? "" : String.valueOf(e.getMessage());
    }

    @Override
    public ErrorAction handleError(PlaybackException e) {
        return ErrorAction.FATAL;
    }

    private long positionMs() {
        if (mp == null || !prepared) return pendingSeekMs;
        try {
            return mp.getCurrentPosition();
        } catch (Throwable e) {
            return pendingSeekMs;
        }
    }

    private class SysPlayer extends SimpleBasePlayer {

        SysPlayer() {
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
                    .setIsLoading(playbackState == Player.STATE_BUFFERING)
                    .setPlaybackParameters(new PlaybackParameters(speed))
                    .setRepeatMode(repeatMode)
                    .setVolume(volume)
                    .setVideoSize(videoSize)
                    .setTrackSelectionParameters(trackParams)
                    .setPlayerError(playerError)
                    .setNewlyRenderedFirstFrame(firstFrame);
            if (spec != null && spec.getUrl() != null) {
                MediaItem item = new MediaItem.Builder()
                        .setMediaId(spec.getKey() == null ? "system" : spec.getKey())
                        .setUri(spec.getUrl())
                        .setMediaMetadata(spec.getMetadata() == null
                                ? MediaMetadata.EMPTY : spec.getMetadata())
                        .build();
                MediaItemData.Builder data = new MediaItemData.Builder("system")
                        .setMediaItem(item)
                        .setDurationUs(durationMs == C.TIME_UNSET ? C.TIME_UNSET : durationMs * 1000)
                        .setIsSeekable(durationMs != C.TIME_UNSET)
                        .setIsDynamic(durationMs == C.TIME_UNSET);
                if (spec.isLive()) {
                    data.setLiveConfiguration(new MediaItem.LiveConfiguration.Builder().build());
                }
                state.setPlaylist(List.of(data.build()))
                        .setCurrentMediaItemIndex(0)
                        .setContentPositionMs(SystemPlayerEngine.this::positionMs)
                        .setContentBufferedPositionMs(SystemPlayerEngine.this::positionMs);
            } else {
                state.setPlaylist(List.of());
            }
            return state.build();
        }

        @Override
        protected ListenableFuture<?> handleSetPlayWhenReady(boolean value) {
            playWhenReady = value;
            if (mp != null && prepared) {
                try {
                    if (value) mp.start(); else mp.pause();
                } catch (Throwable ignored) { }
            }
            invalidate();
            return Futures.immediateVoidFuture();
        }

        @Override
        protected ListenableFuture<?> handlePrepare() {
            if (mp == null && spec != null && playbackState == Player.STATE_IDLE) {
                SystemPlayerEngine.this.start(spec, pendingSeekMs);
            }
            return Futures.immediateVoidFuture();
        }

        @Override
        protected ListenableFuture<?> handleStop() {
            SystemPlayerEngine.this.stop();
            return Futures.immediateVoidFuture();
        }

        @Override
        protected ListenableFuture<?> handleRelease() {
            SystemPlayerEngine.this.release();
            return Futures.immediateVoidFuture();
        }

        @Override
        protected ListenableFuture<?> handleSeek(int mediaItemIndex, long positionMs, int seekCommand) {
            pendingSeekMs = Math.max(0, positionMs);
            if (mp != null && prepared && !spec.isLive()) {
                try { mp.seekTo((int) pendingSeekMs); } catch (Throwable ignored) { }
            }
            invalidate();
            return Futures.immediateVoidFuture();
        }

        @Override
        protected ListenableFuture<?> handleSetPlaybackParameters(PlaybackParameters parameters) {
            speed = parameters.speed;
            if (mp != null && prepared && Build.VERSION.SDK_INT >= 23) {
                try { mp.setPlaybackParams(mp.getPlaybackParams().setSpeed(speed)); }
                catch (Throwable ignored) { }
            }
            invalidate();
            return Futures.immediateVoidFuture();
        }

        @Override
        protected ListenableFuture<?> handleSetRepeatMode(int mode) {
            repeatMode = mode;
            if (mp != null) {
                try { mp.setLooping(mode == Player.REPEAT_MODE_ONE); } catch (Throwable ignored) { }
            }
            invalidate();
            return Futures.immediateVoidFuture();
        }

        @Override
        protected ListenableFuture<?> handleSetVolume(float value) {
            volume = value;
            if (mp != null) {
                try { mp.setVolume(value, value); } catch (Throwable ignored) { }
            }
            invalidate();
            return Futures.immediateVoidFuture();
        }

        @Override
        protected ListenableFuture<?> handleSetTrackSelectionParameters(TrackSelectionParameters params) {
            trackParams = params;
            invalidate();
            return Futures.immediateVoidFuture();
        }

        @Override
        protected ListenableFuture<?> handleSetMediaItems(List<MediaItem> items, int startIndex, long startPositionMs) {
            if (items.isEmpty()) {
                spec = null;
                SystemPlayerEngine.this.stop();
                invalidate();
                return Futures.immediateVoidFuture();
            }
            if (items.get(0).localConfiguration != null) {
                String uri = items.get(0).localConfiguration.uri.toString();
                if (spec != null && uri.equals(spec.getUrl())) {
                    spec.setMetadata(items.get(0).mediaMetadata);
                    invalidate();
                    return Futures.immediateVoidFuture();
                }
                PlaySpec bare = PlaySpec.from(items.get(0).mediaId, uri, null, items.get(0).mediaMetadata);
                start(bare, startPositionMs == C.TIME_UNSET ? 0 : startPositionMs);
            }
            return Futures.immediateVoidFuture();
        }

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
                SystemPlayerEngine.this.stop();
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
            if (output instanceof SurfaceHolder) {
                holder = (SurfaceHolder) output;
                surface = null;
            } else if (output instanceof SurfaceView) {
                holder = ((SurfaceView) output).getHolder();
                surface = null;
            } else if (output instanceof Surface) {
                surface = (Surface) output;
                holder = null;
            } else if (output instanceof TextureView) {
                TextureView tv = (TextureView) output;
                if (tv.getSurfaceTexture() != null) {
                    surface = new Surface(tv.getSurfaceTexture());
                    holder = null;
                }
            } else if (output == null) {
                holder = null;
                surface = null;
                if (mp != null) {
                    try { mp.setDisplay(null); } catch (Throwable ignored) { }
                }
                return Futures.immediateVoidFuture();
            }
            applySurface();
            return Futures.immediateVoidFuture();
        }
    }
}
