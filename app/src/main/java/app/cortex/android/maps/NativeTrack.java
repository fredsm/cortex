package app.cortex.android.maps;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.zip.CRC32;

/** Callisto CTRK1/CTRK2 interchange. SQLite retains the phone's full-resolution fixes. */
final class NativeTrack {
    private static final byte[] V1 = "CTRK1\r\n\0".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] V2 = "CTRK2\r\n\0".getBytes(StandardCharsets.US_ASCII);
    private static final int BLOCK = 0x314b4c42;
    private static final int PAUSE = 0x31535550;
    private static final int ALTITUDE = 1 << 30;
    private static final int SEGMENT = 1 << 29;
    private static final int VALUE_MASK = SEGMENT - 1;
    static final int MAX_ENTRIES = 65_536;
    static final int PART_POINTS = 8_000;

    record Pause(int afterPoints, long start, long end) {}
    record Data(long started, int interval, List<MapStore.Fix> fixes, List<Pause> pauses) {}
    private record Point(int lat, int lon, int time, int meta) {}
    private record Bounds(int minLat, int maxLat, int minLon, int maxLon) {}

    static Data read(InputStream input) throws IOException {
        byte[] header = readBytes(input, 24);
        byte[] magic = Arrays.copyOf(header, 8);
        boolean v2 = Arrays.equals(magic, V2);
        ByteBuffer fields = buffer(header);
        fields.position(8);
        long started = timestamp(fields.getInt());
        int suffix = fields.getInt();
        int interval = fields.getInt();
        if ((!v2 && !Arrays.equals(magic, V1)) || suffix < 0 || suffix >= 1_000
            || !validInterval(interval) || fields.getInt() != checksum(header, 20, new byte[0])) {
            throw new IOException("Invalid Callisto TRK header.");
        }

        List<MapStore.Fix> fixes = new ArrayList<>();
        List<Pause> pauses = new ArrayList<>();
        int index = 0;
        boolean segment = false;
        for (int firstByte; (firstByte = input.read()) != -1;) {
            byte[] block = new byte[32];
            block[0] = (byte) firstByte;
            readFully(input, block, 1);
            fields = buffer(block);
            int type = fields.getInt();
            int first = fields.getInt();
            int count = fields.getInt();
            Bounds expected = new Bounds(fields.getInt(), fields.getInt(), fields.getInt(), fields.getInt());
            int crc = fields.getInt();
            if (type != BLOCK || first != index || count < 1 || count > 64 || index + count > MAX_ENTRIES) {
                throw new IOException("Invalid Callisto TRK block sequence.");
            }
            byte[] payload = readBytes(input, count * 16);
            if (crc != checksum(block, 28, payload)) {
                throw new IOException("Callisto TRK block checksum does not match.");
            }
            List<Point> points = new ArrayList<>(count);
            fields = buffer(payload);
            for (int i = 0; i < count; i++) {
                Point point = new Point(fields.getInt(), fields.getInt(), fields.getInt(), fields.getInt());
                points.add(point);
                if (v2 && point.lat() == Integer.MIN_VALUE && point.meta() == PAUSE) {
                    long start = timestamp(point.lon());
                    long end = timestamp(point.time());
                    if (start == MapStore.UNKNOWN_TIME || end <= start) {
                        throw new IOException("Invalid Callisto TRK pause.");
                    }
                    pauses.add(new Pause(fixes.size(), start, end));
                    segment = true;
                    continue;
                }
                int rawAltitude = (point.meta() << 3) >> 3;
                boolean altitude = (point.meta() & ALTITUDE) != 0;
                if (Math.abs((long) point.lat()) > 900_000_000L || Math.abs((long) point.lon()) > 1_800_000_000L
                    || (altitude ? Math.abs(rawAltitude) > 10_000_000 : rawAltitude != 0)) {
                    throw new IOException("Invalid Callisto TRK point.");
                }
                fixes.add(new MapStore.Fix(point.lat() / 1e7, point.lon() / 1e7, timestamp(point.time()),
                    null, segment || (point.meta() & SEGMENT) != 0, null, altitude ? rawAltitude / 100.0 : null,
                    null, point.meta() < 0));
                segment = false;
            }
            if (!expected.equals(bounds(points))) {
                throw new IOException("Callisto TRK block bounds do not match.");
            }
            index += count;
        }
        if (fixes.isEmpty()) {
            throw new IOException("The Callisto TRK has no track points.");
        }
        return new Data(started, interval, fixes, pauses);
    }

    static void write(OutputStream output, Data data, int suffix) throws IOException {
        if (data.fixes().isEmpty() || data.fixes().size() + data.pauses().size() > MAX_ENTRIES) {
            throw new IOException("Callisto TRK point limit exceeded.");
        }
        byte[] header = new byte[24];
        ByteBuffer fields = buffer(header);
        fields.put(V2).putInt(seconds(data.started())).putInt(suffix).putInt(data.interval())
            .putInt(checksum(header, 20, new byte[0]));
        output.write(header);

        List<Point> points = new ArrayList<>(data.fixes().size() + data.pauses().size());
        int nextPause = 0;
        for (int i = 0; i <= data.fixes().size(); i++) {
            while (nextPause < data.pauses().size() && data.pauses().get(nextPause).afterPoints() == i) {
                Pause pause = data.pauses().get(nextPause++);
                int start = seconds(pause.start());
                int end = seconds(pause.end());
                if (start != 0 && end > start) {
                    points.add(new Point(Integer.MIN_VALUE, start, end, PAUSE));
                }
            }
            if (i < data.fixes().size()) {
                MapStore.Fix fix = data.fixes().get(i);
                int meta = fix.segmentStart() ? SEGMENT : 0;
                if (fix.external()) {
                    meta |= Integer.MIN_VALUE;
                }
                if (fix.altitude() != null && Double.isFinite(fix.altitude()) && Math.abs(fix.altitude()) <= 100_000) {
                    meta |= ALTITUDE | ((int) Math.round(fix.altitude() * 100) & VALUE_MASK);
                }
                points.add(new Point((int) Math.round(fix.latitude() * 1e7), (int) Math.round(fix.longitude() * 1e7),
                    seconds(fix.time()), meta));
            }
        }
        for (int first = 0; first < points.size(); first += 64) {
            List<Point> batch = points.subList(first, Math.min(first + 64, points.size()));
            byte[] payload = new byte[batch.size() * 16];
            fields = buffer(payload);
            for (Point point : batch) {
                fields.putInt(point.lat()).putInt(point.lon()).putInt(point.time()).putInt(point.meta());
            }
            Bounds box = bounds(batch);
            byte[] block = new byte[32];
            buffer(block).putInt(BLOCK).putInt(first).putInt(batch.size()).putInt(box.minLat()).putInt(box.maxLat())
                .putInt(box.minLon()).putInt(box.maxLon()).putInt(checksum(block, 28, payload));
            output.write(block);
            output.write(payload);
        }
    }

    private static Bounds bounds(List<Point> points) {
        int minLat = Integer.MAX_VALUE;
        int maxLat = Integer.MIN_VALUE;
        int minLon = Integer.MAX_VALUE;
        int maxLon = Integer.MIN_VALUE;
        for (Point point : points) {
            if (point.lat() == Integer.MIN_VALUE) {
                continue;
            }
            minLat = Math.min(minLat, point.lat());
            maxLat = Math.max(maxLat, point.lat());
            minLon = Math.min(minLon, point.lon());
            maxLon = Math.max(maxLon, point.lon());
        }
        return minLat == Integer.MAX_VALUE ? new Bounds(0, 0, 0, 0) : new Bounds(minLat, maxLat, minLon, maxLon);
    }

    private static ByteBuffer buffer(byte[] data) {
        return ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
    }

    private static int checksum(byte[] header, int length, byte[] payload) {
        CRC32 crc = new CRC32();
        crc.update(header, 0, length);
        crc.update(payload);
        return (int) crc.getValue();
    }

    private static boolean validInterval(int interval) {
        return interval == 1 || interval == 5 || interval == 15 || interval == 30;
    }

    private static int seconds(long millis) {
        long value = millis / 1_000;
        return value >= 1_577_836_800L && value < 4_102_444_800L ? (int) value : 0;
    }

    private static long timestamp(int seconds) throws IOException {
        long value = Integer.toUnsignedLong(seconds);
        if (value == 0) {
            return MapStore.UNKNOWN_TIME;
        }
        if (value < 1_577_836_800L || value >= 4_102_444_800L) {
            throw new IOException("Invalid Callisto TRK timestamp.");
        }
        return value * 1_000;
    }

    private static byte[] readBytes(InputStream input, int count) throws IOException {
        byte[] bytes = new byte[count];
        readFully(input, bytes, 0);
        return bytes;
    }

    private static void readFully(InputStream input, byte[] bytes, int offset) throws IOException {
        while (offset < bytes.length) {
            int count = input.read(bytes, offset, bytes.length - offset);
            if (count < 0) {
                throw new EOFException("Incomplete Callisto TRK block.");
            }
            offset += count;
        }
    }
}
