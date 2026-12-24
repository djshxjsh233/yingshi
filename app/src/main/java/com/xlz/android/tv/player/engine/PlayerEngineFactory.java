package com.xlz.android.tv.player.engine;

import androidx.media3.common.Player;

import com.xlz.android.tv.player.media.PlaySpec;
import com.xlz.android.tv.player.mpv.MpvPlayerEngine;

public final class PlayerEngineFactory {

    public static PlayerEngine create(int decode, Player.Listener listener) {
        return new MpvPlayerEngine(decode, listener);
    }

    public static PlayerEngine create(int decode, PlaySpec spec, Player.Listener listener) {
        return new MpvPlayerEngine(decode, listener);
    }

    public static PlayerEngine create(int decode, PlayerEngine.Type type, Player.Listener listener) {
        return new MpvPlayerEngine(decode, listener);
    }

    public static boolean matches(PlayerEngine engine, PlaySpec spec) {
        return engine != null && engine.getType() == PlayerEngine.Type.MPV;
    }
}
