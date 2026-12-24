package com.xlz.android.tv.player.mpv;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class MpvScaleTest {

    @Test
    public void fitKeepsAspectWithoutCropOrOverride() {
        MpvScale.Props props = MpvScale.forMode(MpvScale.FIT);
        assertTrue(props.keepAspect());
        assertEquals(0.0, props.panscan(), 0.0);
        assertEquals("-1", props.aspectOverride());
        assertEquals(0.0, props.videoZoom(), 0.0);
    }

    @Test
    public void forcedAspectsOverrideDisplayAspect() {
        assertEquals("16:9", MpvScale.forMode(MpvScale.ASPECT_16_9).aspectOverride());
        assertEquals("4:3", MpvScale.forMode(MpvScale.ASPECT_4_3).aspectOverride());
        assertTrue(MpvScale.forMode(MpvScale.ASPECT_16_9).keepAspect());
        assertEquals(0.0, MpvScale.forMode(MpvScale.ASPECT_4_3).panscan(), 0.0);
    }

    @Test
    public void fillStretchesByDroppingKeepAspect() {
        MpvScale.Props props = MpvScale.forMode(MpvScale.FILL);
        assertFalse(props.keepAspect());
        assertEquals(0.0, props.panscan(), 0.0);
        assertEquals("-1", props.aspectOverride());
    }

    @Test
    public void zoomCropsWithFullPanscan() {
        MpvScale.Props props = MpvScale.forMode(MpvScale.ZOOM);
        assertTrue(props.keepAspect());
        assertEquals(1.0, props.panscan(), 0.0);
        assertEquals("-1", props.aspectOverride());
    }

    @Test
    public void outOfRangeModesClamp() {
        assertEquals(MpvScale.FIT, MpvScale.clamp(-3));
        assertEquals(MpvScale.ZOOM, MpvScale.clamp(99));
        assertEquals(MpvScale.forMode(MpvScale.FIT), MpvScale.forMode(-1));
    }
}
