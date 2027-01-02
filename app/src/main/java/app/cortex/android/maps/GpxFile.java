package app.cortex.android.maps;

import android.util.Xml;

import org.xmlpull.v1.XmlPullParser;
import org.xmlpull.v1.XmlPullParserException;
import org.xmlpull.v1.XmlSerializer;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.time.DateTimeException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

final class GpxFile {
    private static final String GPX_11 = "http://www.topografix.com/GPX/1/1";
    private static final String GPX_10 = "http://www.topografix.com/GPX/1/0";
    private static final int MAX_BYTES = 32 * 1024 * 1024;
    private static final int MAX_POINTS = 200_000;
    private static final int MAX_WAYPOINTS = 10_000;
    private static final int MAX_TRACKS = 1_000;
    private static final int MAX_DEPTH = 48;
    private static final int MAX_TEXT = 8_192;
    private static final long EARLIEST_TIME = Instant.parse("0001-01-01T00:00:00Z").toEpochMilli();
    private static final long LATEST_TIME = Instant.parse("9999-12-31T23:59:59.999Z").toEpochMilli();

    record Track(String name, List<MapStore.Fix> fixes, boolean imported) {}
    record Data(List<MapStore.Waypoint> waypoints, List<Track> tracks) {}
    private record Point(double latitude, double longitude, long time, Double elevation, String name, String description) {}

    private GpxFile() {}

    static Data read(InputStream input) throws IOException {
        try {
            return new Reader(input).read();
        } catch (XmlPullParserException invalid) {
            throw new IOException("The selected file is not well-formed GPX.", invalid);
        }
    }

    private static final class Reader {
        private final XmlPullParser parser = Xml.newPullParser();
        private String namespace;
        private int points;

        Reader(InputStream input) throws XmlPullParserException {
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true);
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false);
            parser.setInput(new LimitedInput(input), null);
        }

        Data read() throws IOException, XmlPullParserException {
            int event;
            do {
                event = next();
            } while (event != XmlPullParser.START_TAG && event != XmlPullParser.END_DOCUMENT);
            if (event == XmlPullParser.END_DOCUMENT || !"gpx".equals(parser.getName())) {
                throw new IOException("Choose a GPX file.");
            }
            namespace = parser.getNamespace() == null ? "" : parser.getNamespace();
            String version = parser.getAttributeValue(null, "version");
            if (!(GPX_11.equals(namespace) && "1.1".equals(version)
                || GPX_10.equals(namespace) && "1.0".equals(version)
                || namespace.isEmpty() && ("1.0".equals(version) || "1.1".equals(version)))) {
                throw new IOException("Cortex supports GPX 1.0 and 1.1.");
            }
            List<MapStore.Waypoint> waypoints = new ArrayList<>();
            List<Track> tracks = new ArrayList<>();
            while (child(1)) {
                if (tag("wpt")) {
                    if (waypoints.size() >= MAX_WAYPOINTS) {
                        throw new IOException("A GPX import can contain up to 10,000 waypoints.");
                    }
                    Point point = point();
                    waypoints.add(new MapStore.Waypoint(0, MapStore.DEFAULT_GROUP,
                        named(point.name(), "Waypoint " + (waypoints.size() + 1)), point.latitude(),
                        point.longitude(), point.time(), point.elevation(), point.description()));
                } else if (tag("trk") || tag("rte")) {
                    Track track = track(tracks.size() + 1, tag("rte"));
                    if (!track.fixes().isEmpty()) {
                        if (tracks.size() >= MAX_TRACKS) {
                            throw new IOException("A GPX import can contain up to 1,000 tracks and routes.");
                        }
                        tracks.add(track);
                    }
                } else {
                    skip();
                }
            }
            while (next() != XmlPullParser.END_DOCUMENT) {
                if (parser.getEventType() == XmlPullParser.START_TAG || parser.getEventType() == XmlPullParser.TEXT
                    && !parser.isWhitespace()) {
                    throw new IOException("Unexpected content after the GPX document.");
                }
            }
            if (waypoints.isEmpty() && tracks.isEmpty()) {
                throw new IOException("This GPX file has no tracks, routes, or waypoints.");
            }
            return new Data(waypoints, tracks);
        }

        private Track track(int number, boolean route) throws IOException, XmlPullParserException {
            int depth = parser.getDepth();
            String name = "";
            List<MapStore.Fix> fixes = new ArrayList<>();
            while (child(depth)) {
                if (tag("name")) {
                    name = readText();
                } else if (route && tag("rtept")) {
                    fixes.add(fix(point(), fixes.isEmpty()));
                } else if (tag("trkseg")) {
                    int segmentDepth = parser.getDepth();
                    boolean start = true;
                    while (child(segmentDepth)) {
                        if (tag("trkpt")) {
                            fixes.add(fix(point(), start));
                            start = false;
                        } else {
                            skip();
                        }
                    }
                } else {
                    skip();
                }
            }
            return new Track(named(name, (route ? "Imported route " : "Imported track ") + number), fixes, true);
        }

        private static MapStore.Fix fix(Point point, boolean segmentStart) {
            return new MapStore.Fix(point.latitude(), point.longitude(), point.time(), null, segmentStart,
                null, point.elevation(), null);
        }

        private Point point() throws IOException, XmlPullParserException {
            if (++points > MAX_POINTS) {
                throw new IOException("A GPX import can contain up to 200,000 points.");
            }
            double lat = number(parser.getAttributeValue(null, "lat"), "latitude");
            double lon = number(parser.getAttributeValue(null, "lon"), "longitude");
            if (Math.abs(lat) > 90 || Math.abs(lon) > 180) {
                throw new IOException("A GPX point is outside the valid coordinate range.");
            }
            long time = MapStore.UNKNOWN_TIME;
            Double elevation = null;
            String name = "";
            String description = "";
            int depth = parser.getDepth();
            while (child(depth)) {
                if (tag("time")) {
                    time = time(readText());
                } else if (tag("ele")) {
                    elevation = number(readText(), "elevation");
                } else if (tag("name")) {
                    name = readText();
                } else if (tag("desc")) {
                    description = readText();
                } else {
                    skip();
                }
            }
            return new Point(lat, lon, time, elevation, name, description);
        }

        private boolean tag(String name) {
            String current = parser.getNamespace();
            return name.equals(parser.getName()) && namespace.equals(current == null ? "" : current);
        }

        private boolean child(int depth) throws IOException, XmlPullParserException {
            while (true) {
                int event = next();
                if (event == XmlPullParser.START_TAG) {
                    return true;
                }
                if (event == XmlPullParser.END_TAG && parser.getDepth() == depth) {
                    return false;
                }
                if (event == XmlPullParser.END_DOCUMENT) {
                    throw new IOException("The GPX file ended before its closing tag.");
                }
            }
        }

        private int next() throws IOException, XmlPullParserException {
            int event = parser.nextToken();
            if (event == XmlPullParser.DOCDECL || parser.getDepth() > MAX_DEPTH
                || event == XmlPullParser.ENTITY_REF && parser.getText() == null) {
                throw new IOException("Unsupported XML declarations, entity references, or nesting in GPX.");
            }
            return event;
        }

        private void skip() throws IOException, XmlPullParserException {
            int depth = parser.getDepth();
            int event;
            do {
                event = next();
            } while (event != XmlPullParser.END_DOCUMENT && (event != XmlPullParser.END_TAG || parser.getDepth() != depth));
        }

        private String readText() throws IOException, XmlPullParserException {
            StringBuilder text = new StringBuilder();
            for (int event = next(); event != XmlPullParser.END_TAG; event = next()) {
                if (event == XmlPullParser.TEXT || event == XmlPullParser.CDSECT || event == XmlPullParser.ENTITY_REF
                    || event == XmlPullParser.IGNORABLE_WHITESPACE) {
                    String section = parser.getText();
                    if (section.length() > MAX_TEXT - text.length()) {
                        throw new IOException("A GPX text field exceeds 8,192 characters.");
                    }
                    text.append(section);
                } else if (event == XmlPullParser.START_TAG || event == XmlPullParser.END_DOCUMENT) {
                    throw new IOException("A GPX text field contains unexpected markup.");
                }
            }
            return text.toString().trim();
        }
    }

    static void write(OutputStream output, List<MapStore.Waypoint> waypoints, Iterable<Track> tracks) throws IOException {
        XmlSerializer xml = Xml.newSerializer();
        xml.setOutput(output, "UTF-8");
        xml.setFeature("http://xmlpull.org/v1/doc/features.html#indent-output", true);
        xml.startDocument("UTF-8", null);
        xml.setPrefix("", GPX_11);
        xml.startTag(GPX_11, "gpx").attribute(null, "version", "1.1").attribute(null, "creator", "Cortex");
        for (MapStore.Waypoint waypoint : waypoints) {
            position(xml, "wpt", waypoint.latitude(), waypoint.longitude(), waypoint.time(), waypoint.altitude());
            element(xml, "name", waypoint.name());
            element(xml, "desc", waypoint.description());
            xml.endTag(GPX_11, "wpt");
        }
        for (Track track : tracks) {
            xml.startTag(GPX_11, "trk");
            element(xml, "name", track.name());
            List<MapStore.Fix> fixes = track.fixes();
            for (TrackTimeline.Segment segment : new TrackTimeline(fixes, track.imported()).segments) {
                xml.startTag(GPX_11, "trkseg");
                for (int index = segment.start(); index < segment.end(); index++) {
                    MapStore.Fix fix = fixes.get(index);
                    position(xml, "trkpt", fix.latitude(), fix.longitude(), fix.time(), fix.altitude());
                    xml.endTag(GPX_11, "trkpt");
                }
                xml.endTag(GPX_11, "trkseg");
            }
            xml.endTag(GPX_11, "trk");
        }
        xml.endTag(GPX_11, "gpx");
        xml.endDocument();
    }

    private static void position(XmlSerializer xml, String tag, double lat, double lon, long time, Double elevation)
        throws IOException {
        xml.startTag(GPX_11, tag).attribute(null, "lat", decimal(lat)).attribute(null, "lon", decimal(lon == 180 ? -180 : lon));
        if (elevation != null) {
            element(xml, "ele", decimal(elevation));
        }
        if (time >= EARLIEST_TIME && time <= LATEST_TIME) {
            element(xml, "time", Instant.ofEpochMilli(time).toString());
        }
    }

    private static void element(XmlSerializer xml, String name, String value) throws IOException {
        if (!value.isEmpty()) {
            StringBuilder sanitized = new StringBuilder(value.length());
            value.codePoints().filter(cp -> cp == 9 || cp == 10 || cp == 13 || cp >= 32 && cp <= 0xD7FF
                || cp >= 0xE000 && cp <= 0xFFFD || cp >= 0x10000 && cp <= 0x10FFFF).forEach(sanitized::appendCodePoint);
            xml.startTag(GPX_11, name).text(sanitized.toString()).endTag(GPX_11, name);
        }
    }

    private static String decimal(double value) {
        return BigDecimal.valueOf(value).stripTrailingZeros().toPlainString();
    }

    private static String named(String name, String fallback) {
        return name.isEmpty() ? fallback : name;
    }

    private static double number(String input, String field) throws IOException {
        try {
            if (input != null) {
                double value = Double.parseDouble(input);
                if (Double.isFinite(value)) {
                    return value;
                }
            }
        } catch (NumberFormatException ignored) {
            // Share the same diagnostic for missing, malformed, and infinite values.
        }
        throw new IOException("A GPX point has an invalid " + field + ".");
    }

    private static long time(String text) throws IOException {
        try {
            long value = Instant.parse(text).toEpochMilli();
            if (value >= EARLIEST_TIME && value <= LATEST_TIME) {
                return value;
            }
        } catch (DateTimeException | ArithmeticException ignored) {
            // The field is optional, but a supplied timestamp must be valid.
        }
        throw new IOException("A GPX point has an invalid timestamp.");
    }

    private static final class LimitedInput extends FilterInputStream {
        private int bytes;

        LimitedInput(InputStream input) {
            super(input);
        }

        @Override public int read() throws IOException {
            int value = in.read();
            count(value < 0 ? 0 : 1);
            return value;
        }

        @Override public int read(byte[] buffer, int offset, int length) throws IOException {
            int read = in.read(buffer, offset, Math.min(length, MAX_BYTES - bytes + 1));
            count(Math.max(0, read));
            return read;
        }

        private void count(int added) throws IOException {
            if ((bytes += added) > MAX_BYTES) {
                throw new IOException("GPX files can be up to 32 MB.");
            }
        }
    }
}
