package com.xlz.android.tv.player.mpv;

/**
 * Scale-mode mapping (select_scale: 原始 / 16:9 / 4:3 / 填充 / 裁剪) to mpv
 * properties. The PlayerView surface always fills its container
 * (RESIZE_MODE_FILL); mpv alone decides how the picture sits inside it:
 * - FIT: keepaspect letterboxes at the stream's own aspect.
 * - 16:9 / 4:3: video-aspect-override forces that display aspect.
 * - FILL: keepaspect=no stretches the picture to the whole surface.
 * - ZOOM: panscan=1 crops the picture to fill the surface, aspect kept.
 */
public final class MpvScale {

    public static final int FIT = 0;
    public static final int ASPECT_16_9 = 1;
    public static final int ASPECT_4_3 = 2;
    public static final int FILL = 3;
    public static final int ZOOM = 4;

    public record Props(boolean keepAspect, double panscan, String aspectOverride, double videoZoom) {
    }

    private MpvScale() {
    }

    public static int clamp(int mode) {
        return Math.max(FIT, Math.min(ZOOM, mode));
    }

    public static Props forMode(int mode) {
        return switch (clamp(mode)) {
            case ASPECT_16_9 -> new Props(true, 0.0, "16:9", 0.0);
            case ASPECT_4_3 -> new Props(true, 0.0, "4:3", 0.0);
            case FILL -> new Props(false, 0.0, "-1", 0.0);
            case ZOOM -> new Props(true, 1.0, "-1", 0.0);
            default -> new Props(true, 0.0, "-1", 0.0);
        };
    }
}
