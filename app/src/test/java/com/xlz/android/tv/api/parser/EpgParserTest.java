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
    public void numberedCctvCategorySuffixNormalizesEqual() {
        // Regression: group1 CCTV-2财经 / CCTV-5体育 got no EPG when the xml
        // id matched group2 directly and no display-name bridge existed.
        assertEquals(EpgParser.normalize("CCTV-2"), EpgParser.normalize("CCTV-2财经"));
        assertEquals(EpgParser.normalize("CCTV5高清"), EpgParser.normalize("CCTV-5体育"));
        assertEquals(EpgParser.normalize("CCTV-13"), EpgParser.normalize("CCTV-13新闻"));
        assertEquals(EpgParser.normalize("CCTV-1"), EpgParser.normalize("央视一套"));
        assertEquals(EpgParser.normalize("CCTV-5"), EpgParser.normalize("中央五台"));
        assertEquals(EpgParser.normalize("CCTV-17"), EpgParser.normalize("央视十七套"));
    }

    @Test
    public void differentChannelsStayDifferent() {
        assertNotEquals(EpgParser.normalize("CCTV-5"), EpgParser.normalize("CCTV-5+"));
        assertNotEquals(EpgParser.normalize("CCTV-5体育"), EpgParser.normalize("CCTV-5+"));
        assertNotEquals(EpgParser.normalize("湖南卫视"), EpgParser.normalize("湖北卫视"));
        assertNotEquals(EpgParser.normalize("CCTV-1"), EpgParser.normalize("CCTV-2"));
        assertEquals("", EpgParser.normalize(null));
        assertEquals("", EpgParser.normalize("  "));
    }
}
