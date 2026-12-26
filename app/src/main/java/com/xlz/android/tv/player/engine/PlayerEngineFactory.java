package com.xlz.android.tv.player.engine;

import android.os.Build;

import androidx.media3.common.Player;

import com.xlz.android.tv.player.media.PlaySpec;
import com.xlz.android.tv.player.mpv.MpvPlayerEngine;

public final class PlayerEngineFactory {

    /**
     * libmpv's native libraries link libmediandk (API 21+) and cannot
     * load on Android 4.x TV boxes; those get the system MediaPlayer
     * (platform MediaCodec hardware decoding) engine instead. The
     * system property lets smoke tests force the fallback on modern
     * devices to verify its decoding path.
     */
    public static boolean useSystemEngine() {
        return Build.VERSION.SDK_INT < 21
                || "1".equals(System.getProperty("tv.forceSystemEngine"));
    }

    public static PlayerEngine create(int decode, Player.Listener listener) {
        if (useSystemEngine()) return new SystemPlayerEngine(decode, listener);
        return new MpvPlayerEngine(decode, listener);
    }

    public static PlayerEngine create(int decode, PlaySpec spec, Player.Listener listener) {
        return create(decode, listener);
    }

    public static PlayerEngine create(int decode, PlayerEngine.Type type, Player.Listener listener) {
        return create(decode, listener);
    }

    public static boolean matches(PlayerEngine engine, PlaySpec spec) {
        if (engine == null) return false;
        return useSystemEngine()
                ? engine.getType() == PlayerEngine.Type.SYSTEM
                : engine.getType() == PlayerEngine.Type.MPV;
    }
}
