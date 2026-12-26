package com.xlz.android.tv.player;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.util.EnumSet;

/**
 * Android glue for {@link AudioFocusPolicy}: requests/abandons audio focus,
 * listens for focus changes and ACTION_AUDIO_BECOMING_NOISY (headset
 * unplug), and drives the player through {@link Host}. All decisions live
 * in the policy; this class only translates platform events.
 */
public final class AudioFocusController {

    private static final String TAG = "AudioFocus";
    private static final float DUCK_VOLUME = 0.2f;

    public interface Host {
        boolean isPlaying();

        void play();

        void pause();

        float getVolume();

        void setVolume(float volume);
    }

    private final Context context;
    private final Host host;
    private final AudioFocusPolicy policy = new AudioFocusPolicy();
    private final AudioManager audioManager;
    private final AudioFocusRequest focusRequest;
    private float volumeBeforeDuck = 1f;
    private boolean noisyRegistered;
    // PlayWhenReady values this controller itself set, in order. The player
    // listener consumes a matching change instead of mistaking an auto
    // pause/resume for a manual one (callbacks may arrive asynchronously).
    private final java.util.ArrayDeque<Boolean> ownPlayWhenReady = new java.util.ArrayDeque<>();

    private final AudioManager.OnAudioFocusChangeListener focusListener;

    private void onFocusChange(int change) {
        AudioFocusPolicy.FocusChange mapped = switch (change) {
            case AudioManager.AUDIOFOCUS_GAIN -> AudioFocusPolicy.FocusChange.GAIN;
            case AudioManager.AUDIOFOCUS_LOSS -> AudioFocusPolicy.FocusChange.LOSS;
            case AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> AudioFocusPolicy.FocusChange.LOSS_TRANSIENT;
            case AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> AudioFocusPolicy.FocusChange.LOSS_TRANSIENT_CAN_DUCK;
            default -> null;
        };
        if (mapped == null) return;
        Log.i(TAG, "focus change=" + mapped + " playing=" + host.isPlaying());
        apply(policy.onFocusChange(mapped, host.isPlaying()));
    }

    private final BroadcastReceiver noisyReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (!AudioManager.ACTION_AUDIO_BECOMING_NOISY.equals(intent.getAction())) return;
            Log.i(TAG, "becoming noisy playing=" + host.isPlaying());
            apply(policy.onBecomingNoisy(host.isPlaying()));
        }
    };

    public AudioFocusController(Context context, Host host) {
        this.context = context.getApplicationContext();
        this.host = host;
        this.focusListener = this::onFocusChange;
        this.audioManager = (AudioManager) this.context.getSystemService(Context.AUDIO_SERVICE);
        // AudioFocusRequest/AudioAttributes are API 26/21; Android 4.x
        // TV boxes use the legacy stream-based focus API below.
        if (Build.VERSION.SDK_INT >= 26) {
            AudioAttributes attributes = new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                    .build();
            this.focusRequest = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                    .setAudioAttributes(attributes)
                    .setOnAudioFocusChangeListener(focusListener, new Handler(Looper.getMainLooper()))
                    .setWillPauseWhenDucked(false)
                    .setAcceptsDelayedFocusGain(true)
                    .build();
        } else {
            this.focusRequest = null;
        }
    }

    /** Playback is wanted (manual play or a new stream): request focus. */
    public void onPlayIntent() {
        registerNoisy();
        apply(policy.onPlayIntent());
    }

    /** The user paused manually (not via this controller). */
    public void onManualPause() {
        apply(policy.onManualPause());
    }

    /** The user pressed play manually (not via this controller). */
    public void onManualPlay() {
        onPlayIntent();
    }

    /**
     * Player listener hook: returns true when this playWhenReady change was
     * caused by the controller itself and must not be treated as manual.
     */
    public boolean consumeOwnPlayWhenReadyChange(boolean playWhenReady) {
        Boolean expected = ownPlayWhenReady.peekFirst();
        if (expected != null && expected == playWhenReady) {
            ownPlayWhenReady.pollFirst();
            return true;
        }
        return false;
    }

    /** Playback stopped/ended: abandon focus and stop listening for noisy. */
    public void onStop() {
        apply(policy.onStop());
        unregisterNoisy();
    }

    public void release() {
        onStop();
    }

    public boolean isPlaybackBlocked() {
        return policy.isPlaybackBlocked();
    }

    /** Hold a just-started stream paused until focus is granted. */
    public void holdPlayback() {
        if (host.isPlaying()) ownPlayWhenReady.addLast(false);
        host.pause();
        Log.i(TAG, "hold playback waiting for focus");
    }

    private void apply(EnumSet<AudioFocusPolicy.Action> actions) {
        for (AudioFocusPolicy.Action action : actions) {
            switch (action) {
                case REQUEST_FOCUS -> requestFocus();
                case ABANDON_FOCUS -> {
                    if (focusRequest != null) audioManager.abandonAudioFocusRequest(focusRequest);
                    else audioManager.abandonAudioFocus(focusListener);
                    Log.i(TAG, "focus abandoned");
                }
                case PAUSE -> {
                    if (host.isPlaying()) ownPlayWhenReady.addLast(false);
                    host.pause();
                    Log.i(TAG, "auto pause resumeOnGain=" + policy.isResumeOnGain());
                }
                case PLAY -> {
                    if (!host.isPlaying()) ownPlayWhenReady.addLast(true);
                    host.play();
                    Log.i(TAG, "auto resume");
                }
                case DUCK -> {
                    volumeBeforeDuck = host.getVolume();
                    host.setVolume(Math.min(volumeBeforeDuck, DUCK_VOLUME));
                    Log.i(TAG, "duck volume " + volumeBeforeDuck + " -> " + host.getVolume());
                }
                case UNDUCK -> {
                    host.setVolume(volumeBeforeDuck);
                    Log.i(TAG, "unduck volume -> " + volumeBeforeDuck);
                }
            }
        }
    }

    private void requestFocus() {
        int result = focusRequest != null
                ? audioManager.requestAudioFocus(focusRequest)
                : audioManager.requestAudioFocus(focusListener,
                        AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN);
        AudioFocusPolicy.RequestResult mapped = switch (result) {
            case AudioManager.AUDIOFOCUS_REQUEST_GRANTED -> AudioFocusPolicy.RequestResult.GRANTED;
            case AudioManager.AUDIOFOCUS_REQUEST_DELAYED -> AudioFocusPolicy.RequestResult.DELAYED;
            default -> AudioFocusPolicy.RequestResult.FAILED;
        };
        Log.i(TAG, "focus request=" + mapped + " playing=" + host.isPlaying());
        apply(policy.onRequestResult(mapped, host.isPlaying()));
    }

    private void registerNoisy() {
        if (noisyRegistered) return;
        context.registerReceiver(noisyReceiver, new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY));
        noisyRegistered = true;
    }

    private void unregisterNoisy() {
        if (!noisyRegistered) return;
        try {
            context.unregisterReceiver(noisyReceiver);
        } catch (IllegalArgumentException ignored) {
        }
        noisyRegistered = false;
    }
}
