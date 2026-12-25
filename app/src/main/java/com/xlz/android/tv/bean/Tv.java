package com.xlz.android.tv.bean;

import android.text.TextUtils;
import android.util.Xml;

import org.xmlpull.v1.XmlPullParser;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.StringReader;

import org.simpleframework.xml.Attribute;
import org.simpleframework.xml.Element;
import org.simpleframework.xml.ElementList;
import org.simpleframework.xml.Root;
import org.simpleframework.xml.Text;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

@Root(name = "tv", strict = false)
public class Tv {

    @Attribute(name = "date", required = false)
    private String date;

    @ElementList(entry = "channel", required = false, inline = true)
    private List<Channel> channel;

    @ElementList(entry = "programme", required = false, inline = true)
    private List<Programme> programme;

    public static Tv parse(String xml) throws Exception {
        try (StringReader reader = new StringReader(xml)) {
            XmlPullParser parser = Xml.newPullParser();
            parser.setInput(reader);
            return parse(parser);
        }
    }

    public static Tv parse(File file) throws Exception {
        try (InputStream in = new FileInputStream(file)) {
            XmlPullParser parser = Xml.newPullParser();
            parser.setInput(in, "UTF-8");
            return parse(parser);
        }
    }

    private static Tv parse(XmlPullParser parser) throws Exception {
        Tv tv = new Tv();
        tv.channel = new ArrayList<>();
        tv.programme = new ArrayList<>();
        Channel channel = null;
        Programme programme = null;
        int event = parser.getEventType();
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG) {
                String name = parser.getName();
                if ("tv".equals(name)) {
                    String d = parser.getAttributeValue(null, "date");
                    if (d != null) tv.date = d;
                } else if ("channel".equals(name)) {
                    channel = new Channel();
                    channel.displayName = new ArrayList<>();
                    String id = parser.getAttributeValue(null, "id");
                    if (id != null) channel.id = id;
                    tv.channel.add(channel);
                } else if ("programme".equals(name)) {
                    programme = new Programme();
                    programme.title = new ArrayList<>();
                    String st = parser.getAttributeValue(null, "start");
                    String sp = parser.getAttributeValue(null, "stop");
                    String ch = parser.getAttributeValue(null, "channel");
                    if (st != null) programme.start = st;
                    if (sp != null) programme.stop = sp;
                    if (ch != null) programme.channel = ch;
                    tv.programme.add(programme);
                } else if ("display-name".equals(name) && channel != null) {
                    DisplayName dn = new DisplayName();
                    String text = parser.nextText();
                    dn.text = text == null ? "" : text.trim();
                    channel.displayName.add(dn);
                    // nextText() leaves the parser on this element's END_TAG
                    // (some impls on the following START_TAG). Reprocess the
                    // current event instead of next()-ing past it, otherwise
                    // a second consecutive <display-name> is skipped and its
                    // alias never reaches EPG matching.
                    event = parser.getEventType();
                    continue;
                } else if ("icon".equals(name) && channel != null) {
                    if (channel.icon == null) channel.icon = new Icon();
                    String src = parser.getAttributeValue(null, "src");
                    if (src != null) channel.icon.src = src;
                } else if ("title".equals(name) && programme != null) {
                    Title t = new Title();
                    String text = parser.nextText();
                    t.text = text == null ? "" : text.trim();
                    programme.title.add(t);
                    event = parser.getEventType();
                    continue;
                }
            } else if (event == XmlPullParser.END_TAG) {
                String name = parser.getName();
                if ("channel".equals(name)) channel = null;
                else if ("programme".equals(name)) programme = null;
            }
            event = parser.next();
        }
        return tv;
    }

    public String getDate() {
        return TextUtils.isEmpty(date) ? "" : date;
    }

    public List<Channel> getChannel() {
        return channel == null ? Collections.emptyList() : channel;
    }

    public List<Programme> getProgramme() {
        return programme == null ? Collections.emptyList() : programme;
    }

    @Root(name = "channel")
    public static class Channel {

        @Attribute(name = "id", required = false)
        private String id;

        @Element(name = "icon", required = false)
        private Icon icon;

        @ElementList(entry = "display-name", required = false, inline = true)
        private List<DisplayName> displayName;

        public String getId() {
            return TextUtils.isEmpty(id) ? "" : id;
        }

        private Icon getIcon() {
            return icon == null ? new Icon() : icon;
        }

        public List<DisplayName> getDisplayName() {
            return displayName == null ? new ArrayList<>() : displayName;
        }

        public String getSrc() {
            return getIcon().getSrc();
        }

        public boolean hasSrc() {
            return !getIcon().getSrc().isEmpty();
        }
    }

    @Root(name = "programme")
    public static class Programme {

        @Attribute(name = "start", required = false)
        private String start;

        @Attribute(name = "stop", required = false)
        private String stop;

        @Attribute(name = "channel", required = false)
        private String channel;

        @ElementList(entry = "title", required = false, inline = true)
        private List<Title> title;

        public String getStart() {
            return TextUtils.isEmpty(start) ? "" : start;
        }

        public String getStop() {
            return TextUtils.isEmpty(stop) ? "" : stop;
        }

        public String getChannel() {
            return TextUtils.isEmpty(channel) ? "" : channel;
        }

        public String getTitle() {
            return title == null ? "" : title.stream().map(Title::getText).filter(text -> !text.isEmpty()).findFirst().orElse("");
        }
    }

    @Root(name = "title", strict = false)
    public static class Title {

        @Text(required = false)
        private String text;

        public String getText() {
            return TextUtils.isEmpty(text) ? "" : text;
        }
    }

    @Root(name = "icon")
    public static class Icon {

        @Attribute(name = "src")
        private String src;

        public String getSrc() {
            return TextUtils.isEmpty(src) ? "" : src;
        }
    }

    @Root(name = "display-name")
    public static class DisplayName {

        @Text
        private String text;

        public String getText() {
            return TextUtils.isEmpty(text) ? "" : text;
        }
    }
}
