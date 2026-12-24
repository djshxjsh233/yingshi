package com.xlz.android.tv.playback.vod;

import androidx.media3.common.MediaMetadata;

import com.xlz.android.tv.bean.Episode;
import com.xlz.android.tv.bean.History;
import com.xlz.android.tv.player.media.MediaItemFactory;

public final class VodPlaybackMedia {

    public static MediaMetadata metadata(History history, Episode episode) {
        String title = history.getVodName();
        String name = episode.getName();
        if (name.equals(title)) name = "";
        return MediaItemFactory.buildMetadata(title, name, history.getVodPic(), name);
    }

}
