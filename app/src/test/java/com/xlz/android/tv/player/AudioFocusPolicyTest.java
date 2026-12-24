package com.xlz.android.tv.player;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.xlz.android.tv.player.AudioFocusPolicy.Action;
import com.xlz.android.tv.player.AudioFocusPolicy.FocusChange;
import com.xlz.android.tv.player.AudioFocusPolicy.RequestResult;

import org.junit.Test;

import java.util.EnumSet;

public class AudioFocusPolicyTest {

    private AudioFocusPolicy playingPolicy() {
        AudioFocusPolicy policy = new AudioFocusPolicy();
        assertEquals(EnumSet.of(Action.REQUEST_FOCUS), policy.onPlayIntent());
        assertEquals(EnumSet.noneOf(Action.class), policy.onRequestResult(RequestResult.GRANTED, true));
        assertTrue(policy.isFocusHeld());
        return policy;
    }

    @Test
    public void transientLossPausesAndGainResumes() {
        AudioFocusPolicy policy = playingPolicy();
        assertEquals(EnumSet.of(Action.PAUSE), policy.onFocusChange(FocusChange.LOSS_TRANSIENT, true));
        assertTrue(policy.isResumeOnGain());
        assertEquals(EnumSet.of(Action.PLAY), policy.onFocusChange(FocusChange.GAIN, false));
        assertFalse(policy.isResumeOnGain());
    }

    @Test
    public void transientLossWhilePausedDoesNotResume() {
        AudioFocusPolicy policy = playingPolicy();
        assertEquals(EnumSet.noneOf(Action.class), policy.onFocusChange(FocusChange.LOSS_TRANSIENT, false));
        assertEquals(EnumSet.noneOf(Action.class), policy.onFocusChange(FocusChange.GAIN, false));
    }

    @Test
    public void permanentLossPausesAndNeverResumes() {
        AudioFocusPolicy policy = playingPolicy();
        assertEquals(EnumSet.of(Action.PAUSE), policy.onFocusChange(FocusChange.LOSS, true));
        assertFalse(policy.isFocusHeld());
        assertEquals(EnumSet.noneOf(Action.class), policy.onFocusChange(FocusChange.GAIN, false));
    }

    @Test
    public void duckLowersVolumeAndGainRestores() {
        AudioFocusPolicy policy = playingPolicy();
        assertEquals(EnumSet.of(Action.DUCK), policy.onFocusChange(FocusChange.LOSS_TRANSIENT_CAN_DUCK, true));
        assertTrue(policy.isDucked());
        // Repeated duck events do not re-duck.
        assertEquals(EnumSet.noneOf(Action.class), policy.onFocusChange(FocusChange.LOSS_TRANSIENT_CAN_DUCK, true));
        assertEquals(EnumSet.of(Action.UNDUCK), policy.onFocusChange(FocusChange.GAIN, true));
        assertFalse(policy.isDucked());
    }

    @Test
    public void duckThenTransientLossResumesUnducked() {
        AudioFocusPolicy policy = playingPolicy();
        policy.onFocusChange(FocusChange.LOSS_TRANSIENT_CAN_DUCK, true);
        assertEquals(EnumSet.of(Action.PAUSE), policy.onFocusChange(FocusChange.LOSS_TRANSIENT, true));
        assertEquals(EnumSet.of(Action.UNDUCK, Action.PLAY), policy.onFocusChange(FocusChange.GAIN, false));
    }

    @Test
    public void noisyPausesAndCancelsPendingResume() {
        AudioFocusPolicy policy = playingPolicy();
        policy.onFocusChange(FocusChange.LOSS_TRANSIENT, true);
        // Headset unplugged while auto-paused: gain must not blast speaker.
        assertEquals(EnumSet.noneOf(Action.class), policy.onBecomingNoisy(false));
        assertEquals(EnumSet.noneOf(Action.class), policy.onFocusChange(FocusChange.GAIN, false));

        AudioFocusPolicy playing = playingPolicy();
        assertEquals(EnumSet.of(Action.PAUSE), playing.onBecomingNoisy(true));
        assertFalse(playing.isResumeOnGain());
    }

    @Test
    public void manualPauseCancelsPendingResumeAndAbandons() {
        AudioFocusPolicy policy = playingPolicy();
        policy.onFocusChange(FocusChange.LOSS_TRANSIENT, true);
        assertEquals(EnumSet.of(Action.ABANDON_FOCUS), policy.onManualPause());
        assertFalse(policy.isResumeOnGain());
        assertEquals(EnumSet.noneOf(Action.class), policy.onFocusChange(FocusChange.GAIN, false));
    }

    @Test
    public void manualPlayRequestsFocusAgain() {
        AudioFocusPolicy policy = playingPolicy();
        policy.onManualPause();
        assertEquals(EnumSet.of(Action.REQUEST_FOCUS), policy.onPlayIntent());
        assertEquals(EnumSet.of(Action.PLAY), policy.onRequestResult(RequestResult.GRANTED, false));
    }

    @Test
    public void delayedGrantHoldsThenResumesOnGain() {
        AudioFocusPolicy policy = new AudioFocusPolicy();
        policy.onPlayIntent();
        assertEquals(EnumSet.of(Action.PAUSE), policy.onRequestResult(RequestResult.DELAYED, true));
        assertTrue(policy.isPlaybackBlocked());
        assertEquals(EnumSet.of(Action.PLAY), policy.onFocusChange(FocusChange.GAIN, false));
        assertFalse(policy.isPlaybackBlocked());
    }

    @Test
    public void failedRequestDoesNotPlay() {
        AudioFocusPolicy policy = new AudioFocusPolicy();
        policy.onPlayIntent();
        assertEquals(EnumSet.of(Action.PAUSE), policy.onRequestResult(RequestResult.FAILED, true));
        assertTrue(policy.isPlaybackBlocked());
        assertFalse(policy.isFocusHeld());
    }

    @Test
    public void stopAbandonsAndClearsState() {
        AudioFocusPolicy policy = playingPolicy();
        policy.onFocusChange(FocusChange.LOSS_TRANSIENT_CAN_DUCK, true);
        assertEquals(EnumSet.of(Action.UNDUCK, Action.ABANDON_FOCUS), policy.onStop());
        assertFalse(policy.isDucked());
        assertFalse(policy.isPlaybackBlocked());
        // Second stop is a no-op.
        assertEquals(EnumSet.noneOf(Action.class), policy.onStop());
    }
}
