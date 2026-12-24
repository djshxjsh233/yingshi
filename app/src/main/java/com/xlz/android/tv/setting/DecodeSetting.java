package com.xlz.android.tv.setting;

import com.github.catvod.utils.Prefers;

/**
 * Decode settings that actually reach mpv. The old ExoPlayer-only options
 * (tunneling, AAC preference, audio/video decoder preference, Dolby Vision
 * output policy) had no consumer under the mpv single kernel and were
 * removed instead of being shown as fake switches.
 */
public class DecodeSetting {

    public static boolean isAudioPassThrough() {
        return Prefers.getBoolean("decode_audio_pass_through", Prefers.getBoolean("audio_pass_through", true));
    }

    public static void putAudioPassThrough(boolean audioPassThrough) {
        Prefers.put("decode_audio_pass_through", audioPassThrough);
    }
}
