package com.xlz.android.tv.player;

import java.util.EnumSet;

/**
 * Pure audio-focus state machine (no Android types, unit tested).
 *
 * Rules:
 * - Transient loss (call, another app's short sound): pause, resume on gain
 *   only if we were playing when focus went away.
 * - Transient loss that allows ducking: lower volume, restore on gain.
 * - Permanent loss (another app took over): pause, never auto-resume.
 * - Headset unplug / becoming noisy: pause, never auto-resume (no speaker
 *   blast), and cancel any pending resume.
 * - Manual pause cancels any pending auto-resume; focus gain afterwards
 *   must not restart playback the user stopped.
 * - Manual play re-requests focus; a delayed grant resumes on gain, a
 *   failed request does not start playback.
 */
public final class AudioFocusPolicy {

    public enum Action {
        PAUSE,
        PLAY,
        DUCK,
        UNDUCK,
        REQUEST_FOCUS,
        ABANDON_FOCUS
    }

    public enum FocusChange {
        GAIN,
        LOSS,
        LOSS_TRANSIENT,
        LOSS_TRANSIENT_CAN_DUCK
    }

    public enum RequestResult {
        GRANTED,
        DELAYED,
        FAILED
    }

    private boolean resumeOnGain;
    private boolean ducked;
    private boolean focusHeld;
    private boolean blocked;

    public boolean isResumeOnGain() {
        return resumeOnGain;
    }

    public boolean isDucked() {
        return ducked;
    }

    public boolean isFocusHeld() {
        return focusHeld;
    }

    /** Playback must be held: waiting for a delayed grant, or request failed. */
    public boolean isPlaybackBlocked() {
        return resumeOnGain || blocked;
    }

    /** User (or a new stream) wants playback: focus must be requested first. */
    public EnumSet<Action> onPlayIntent() {
        return EnumSet.of(Action.REQUEST_FOCUS);
    }

    /** Result of the focus request made for a play intent. */
    public EnumSet<Action> onRequestResult(RequestResult result, boolean playing) {
        EnumSet<Action> actions = EnumSet.noneOf(Action.class);
        switch (result) {
            case GRANTED -> {
                focusHeld = true;
                blocked = false;
                resumeOnGain = false;
                if (!playing) actions.add(Action.PLAY);
            }
            case DELAYED -> {
                // Focus arrives later (e.g. call ending): hold playback
                // until GAIN, then resume.
                focusHeld = true;
                resumeOnGain = true;
                if (playing) actions.add(Action.PAUSE);
            }
            case FAILED -> {
                focusHeld = false;
                blocked = true;
                resumeOnGain = false;
                if (playing) actions.add(Action.PAUSE);
            }
        }
        return actions;
    }

    public EnumSet<Action> onFocusChange(FocusChange change, boolean playing) {
        EnumSet<Action> actions = EnumSet.noneOf(Action.class);
        switch (change) {
            case GAIN -> {
                focusHeld = true;
                blocked = false;
                if (ducked) {
                    ducked = false;
                    actions.add(Action.UNDUCK);
                }
                if (resumeOnGain) {
                    resumeOnGain = false;
                    if (!playing) actions.add(Action.PLAY);
                }
            }
            case LOSS -> {
                focusHeld = false;
                resumeOnGain = false;
                if (ducked) {
                    ducked = false;
                    actions.add(Action.UNDUCK);
                }
                if (playing) actions.add(Action.PAUSE);
            }
            case LOSS_TRANSIENT -> {
                if (playing) {
                    resumeOnGain = true;
                    actions.add(Action.PAUSE);
                }
            }
            case LOSS_TRANSIENT_CAN_DUCK -> {
                if (playing && !ducked) {
                    ducked = true;
                    actions.add(Action.DUCK);
                }
            }
        }
        return actions;
    }

    /** ACTION_AUDIO_BECOMING_NOISY: headset unplugged. Pause, no resume. */
    public EnumSet<Action> onBecomingNoisy(boolean playing) {
        EnumSet<Action> actions = EnumSet.noneOf(Action.class);
        resumeOnGain = false;
        if (ducked) {
            ducked = false;
            actions.add(Action.UNDUCK);
        }
        if (playing) actions.add(Action.PAUSE);
        return actions;
    }

    /** User paused: cancel pending resume and give focus back. */
    public EnumSet<Action> onManualPause() {
        return clearAndAbandon();
    }

    /** Playback stopped / ended / released: give focus back, clear state. */
    public EnumSet<Action> onStop() {
        return clearAndAbandon();
    }

    private EnumSet<Action> clearAndAbandon() {
        EnumSet<Action> actions = EnumSet.noneOf(Action.class);
        resumeOnGain = false;
        blocked = false;
        if (ducked) {
            ducked = false;
            actions.add(Action.UNDUCK);
        }
        if (focusHeld) {
            focusHeld = false;
            actions.add(Action.ABANDON_FOCUS);
        }
        return actions;
    }
}
