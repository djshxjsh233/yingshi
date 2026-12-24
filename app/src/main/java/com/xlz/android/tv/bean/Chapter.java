package com.xlz.android.tv.bean;

/** One chapter (or edition) entry reported by the player engine. */
public class Chapter {

    private final int index;
    private final String title;
    private final long positionMs;

    public Chapter(int index, String title, long positionMs) {
        this.index = index;
        this.title = title == null ? "" : title;
        this.positionMs = positionMs;
    }

    public int getIndex() {
        return index;
    }

    public String getTitle() {
        return title;
    }

    public long getPositionMs() {
        return positionMs;
    }
}
