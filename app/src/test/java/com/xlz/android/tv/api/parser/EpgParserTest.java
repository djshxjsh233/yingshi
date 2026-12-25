package com.xlz.android.tv.api.parser;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;

import org.junit.Test;

public class EpgParserTest {

    @Test
    public void sameChannelAcrossGroupsNormalizesEqual() {
        assertEquals(EpgParser.normalize("CCTV-1"), EpgParser.normalize("CCTV1高清"));
        assertEquals(EpgParser.normalize("CCTV-1 综合"), EpgParser.normalize("cctv1"));
        assertEquals(EpgParser.normalize("湖南卫视"), EpgParser.normalize("湖南卫视 HD"));
        assertEquals(EpgParser.normalize("量子茅台"), EpgParser.normalize("量子 茅台"));
    }

    @Test
    public void differentChannelsStayDifferent() {
        assertNotEquals(EpgParser.normalize("CCTV-1"), EpgParser.normalize("CCTV-2"));
        assertNotEquals(EpgParser.normalize("湖南卫视"), EpgParser.normalize("湖北卫视"));
        assertEquals("", EpgParser.normalize(null));
        assertEquals("", EpgParser.normalize("  "));
    }
}
