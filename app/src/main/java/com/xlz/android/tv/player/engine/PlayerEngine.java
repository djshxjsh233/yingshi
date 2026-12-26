package com.xlz.android.tv.player.engine;

import androidx.media3.common.C;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;

import com.xlz.android.tv.bean.Chapter;
import com.xlz.android.tv.bean.Sub;
import com.xlz.android.tv.player.effect.PlayerEffect;
import com.xlz.android.tv.player.media.PlaySpec;

import java.util.List;

public interface PlayerEngine {

    int SOFT = 0;
    int HARD = 1;

    Type getType();

    Player getPlayer();

    int getAudioChannelCount();

    void release();

    void setDecode(int decode);

    default void setScaleMode(int mode) {
    }

    default PlayerEffect getEffect() {
        return PlayerEffect.NONE;
    }

    void start(PlaySpec spec, long startPositionMs);

    void stop();

    default void setSubtitleStyle() {
    }

    default boolean addSubtitle(Sub sub) {
        return false;
    }

    default List<Chapter> getChapters() {
        return List.of();
    }

    default void selectChapter(int index) {
    }

    default List<Chapter> getEditions() {
        return List.of();
    }

    default int getCurrentChapter() {
        return -1;
    }

    default int getCurrentEdition() {
        return -1;
    }

    default void selectEdition(int index) {
    }

    default long getTextOffsetMs() {
        return 0;
    }

    default void setTextOffsetMs(long offsetMs) {
    }

    default long getAudioOffsetMs() {
        return 0;
    }

    default void setAudioOffsetMs(long offsetMs) {
    }

    String getErrorMessage(PlaybackException e);

    ErrorAction handleError(PlaybackException e);

    enum ErrorAction {
        RECOVERED,
        DECODE,
        FATAL
    }

    enum Type {
        MPV,
        SYSTEM
    }
}
