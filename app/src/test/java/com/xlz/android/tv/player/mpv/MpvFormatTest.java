package com.xlz.android.tv.player.mpv;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import androidx.media3.common.C;
import androidx.media3.common.MimeTypes;

import org.junit.Test;

public class MpvFormatTest {

    @Test
    public void trackTypes() {
        assertEquals(C.TRACK_TYPE_VIDEO, MpvFormat.trackType("video"));
        assertEquals(C.TRACK_TYPE_AUDIO, MpvFormat.trackType("audio"));
        assertEquals(C.TRACK_TYPE_TEXT, MpvFormat.trackType("sub"));
        assertEquals(C.TRACK_TYPE_UNKNOWN, MpvFormat.trackType(null));
        assertEquals(C.TRACK_TYPE_UNKNOWN, MpvFormat.trackType("other"));
    }

    @Test
    public void videoCodecs() {
        assertEquals(MimeTypes.VIDEO_H264, MpvFormat.mimeType("h264", C.TRACK_TYPE_VIDEO));
        assertEquals(MimeTypes.VIDEO_H265, MpvFormat.mimeType("hevc", C.TRACK_TYPE_VIDEO));
        assertEquals(MimeTypes.VIDEO_AV1, MpvFormat.mimeType("av1", C.TRACK_TYPE_VIDEO));
        assertEquals(MimeTypes.VIDEO_VP9, MpvFormat.mimeType("vp9", C.TRACK_TYPE_VIDEO));
        assertEquals(MimeTypes.VIDEO_MPEG2, MpvFormat.mimeType("mpeg2video", C.TRACK_TYPE_VIDEO));
        assertEquals(MimeTypes.VIDEO_VC1, MpvFormat.mimeType("wmv3", C.TRACK_TYPE_VIDEO));
        assertEquals("video/vnd.rn-realvideo", MpvFormat.mimeType("rv40", C.TRACK_TYPE_VIDEO));
    }

    @Test
    public void audioCodecs() {
        assertEquals(MimeTypes.AUDIO_DTS, MpvFormat.mimeType("dts", C.TRACK_TYPE_AUDIO));
        assertEquals(MimeTypes.AUDIO_TRUEHD, MpvFormat.mimeType("truehd", C.TRACK_TYPE_AUDIO));
        assertEquals(MimeTypes.AUDIO_FLAC, MpvFormat.mimeType("flac", C.TRACK_TYPE_AUDIO));
        assertEquals(MimeTypes.AUDIO_OPUS, MpvFormat.mimeType("opus", C.TRACK_TYPE_AUDIO));
        assertEquals(MimeTypes.AUDIO_E_AC3, MpvFormat.mimeType("eac3", C.TRACK_TYPE_AUDIO));
    }

    @Test
    public void subtitleCodecs() {
        assertEquals(MimeTypes.TEXT_SSA, MpvFormat.mimeType("ass", C.TRACK_TYPE_TEXT));
        assertEquals(MimeTypes.APPLICATION_SUBRIP, MpvFormat.mimeType("subrip", C.TRACK_TYPE_TEXT));
        assertEquals(MimeTypes.APPLICATION_PGS, MpvFormat.mimeType("pgssub", C.TRACK_TYPE_TEXT));
        assertEquals(MimeTypes.APPLICATION_VOBSUB, MpvFormat.mimeType("dvdsub", C.TRACK_TYPE_TEXT));
        assertNull(MpvFormat.mimeType(null, C.TRACK_TYPE_TEXT));
    }

    @Test
    public void formatIdRoundTrip() {
        String id = MpvFormat.formatId(C.TRACK_TYPE_AUDIO, 3);
        assertEquals(3, MpvFormat.mpvTrackId(id));
        assertEquals(-1, MpvFormat.mpvTrackId("exo:1"));
        assertEquals(-1, MpvFormat.mpvTrackId(null));
    }

    @Test
    public void selectionProperties() {
        assertEquals("vid", MpvFormat.selectionProperty(C.TRACK_TYPE_VIDEO));
        assertEquals("aid", MpvFormat.selectionProperty(C.TRACK_TYPE_AUDIO));
        assertEquals("sid", MpvFormat.selectionProperty(C.TRACK_TYPE_TEXT));
        assertNull(MpvFormat.selectionProperty(C.TRACK_TYPE_UNKNOWN));
    }

    @Test
    public void liveUrls() {
        assertTrue(MpvFormat.isLiveUrl("rtmp://example.com/live"));
        assertTrue(MpvFormat.isLiveUrl("rtsp://example.com/stream"));
        assertFalse(MpvFormat.isLiveUrl("https://example.com/index.m3u8?token=x")); // HLS VOD is not live
        assertFalse(MpvFormat.isLiveUrl("https://example.com/movie.mkv"));
        assertFalse(MpvFormat.isLiveUrl(null));
    }
}
