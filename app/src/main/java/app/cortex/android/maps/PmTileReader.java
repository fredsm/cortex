package app.cortex.android.maps;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.GZIPInputStream;

/** Reads the PMTiles v3 directory and individual tiles without expanding the archive. */
final class PmTileReader {
    private static final int HEADER_SIZE = 127;
    private static final int MAX_DIRECTORY = 8 * 1024 * 1024;
    private static final int MAX_TILE = 16 * 1024 * 1024;
    private static final int MAX_ENTRIES = 262_144;
    private static final int MAX_CACHED_LEAF_ENTRIES = 24_000;
    static final int MAX_ZOOM = 24;

    record Tile(byte[] bytes, String type) {}
    private record Range(long offset, long length) {}

    private record Directory(long[] ids, int[] runs, int[] lengths, long[] offsets) {
        int find(long id) {
            int index = java.util.Arrays.binarySearch(ids, id);
            return index >= 0 ? index : -index - 2;
        }

        int size() {
            return ids.length;
        }
    }

    private final Range rootRange;
    private final Range leavesRange;
    private final Range tilesRange;
    private final int internalCompression;
    private final int tileCompression;
    private final String contentType;
    private final File file;
    private final Map<Range, Directory> leaves = new LinkedHashMap<>(8, 0.75f, true);
    private Directory root;
    private int cachedLeafEntries;

    PmTileReader(File file) throws IOException {
        this.file = file;
        try (RandomAccessFile input = new RandomAccessFile(file, "r")) {
            byte[] bytes = new byte[HEADER_SIZE];
            input.readFully(bytes);
            var header = java.nio.ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN);
            rootRange = range(header.getLong(8), header.getLong(16), input.length());
            leavesRange = range(header.getLong(40), header.getLong(48), input.length());
            tilesRange = range(header.getLong(56), header.getLong(64), input.length());
            internalCompression = Byte.toUnsignedInt(bytes[97]);
            tileCompression = Byte.toUnsignedInt(bytes[98]);
            if (internalCompression < 1 || internalCompression > 2 || tileCompression > 2) {
                throw new IOException("Unsupported PMTiles compression.");
            }
            contentType = switch (bytes[99]) {
                case 1 -> "application/vnd.mapbox-vector-tile";
                case 2 -> "image/png";
                case 3 -> "image/jpeg";
                case 4 -> "image/webp";
                default -> throw new IOException("Unsupported PMTiles tile type.");
            };
        }
    }

    Tile tile(int zoom, int x, int y) throws IOException {
        long id = tileId(zoom, x, y);
        try (RandomAccessFile input = new RandomAccessFile(file, "r")) {
            Directory directory = root(input);
            for (int depth = 0; depth < 4; depth++) {
                int index = directory.find(id);
                if (index < 0) {
                    return null;
                }
                int run = directory.runs()[index];
                if (run > 0) {
                    if (id - directory.ids()[index] >= run) {
                        return null;
                    }
                    Range tile = section(tilesRange, directory.offsets()[index], directory.lengths()[index]);
                    return new Tile(read(input, tile, tileCompression, MAX_TILE), contentType);
                }
                Range leaf = section(leavesRange, directory.offsets()[index], directory.lengths()[index]);
                directory = leaf(input, leaf);
            }
            throw new IOException("PMTiles directory nesting is too deep.");
        }
    }

    private synchronized Directory root(RandomAccessFile input) throws IOException {
        if (root == null) {
            root = directory(read(input, rootRange, internalCompression, MAX_DIRECTORY));
        }
        return root;
    }

    private synchronized Directory leaf(RandomAccessFile input, Range range) throws IOException {
        Directory cached = leaves.get(range);
        if (cached != null) {
            return cached;
        }
        Directory decoded = directory(read(input, range, internalCompression, MAX_DIRECTORY));
        if (decoded.size() <= MAX_CACHED_LEAF_ENTRIES) {
            var oldest = leaves.entrySet().iterator();
            while (cachedLeafEntries + decoded.size() > MAX_CACHED_LEAF_ENTRIES && oldest.hasNext()) {
                cachedLeafEntries -= oldest.next().getValue().size();
                oldest.remove();
            }
            leaves.put(range, decoded);
            cachedLeafEntries += decoded.size();
        }
        return decoded;
    }

    private static Directory directory(byte[] bytes) throws IOException {
        var input = new ByteArrayInputStream(bytes);
        int count = integer(varint(input), MAX_ENTRIES);
        if (count > input.available() / 4) {
            throw new IOException("PMTiles directory is incomplete.");
        }
        long[] ids = new long[count];
        int[] runs = new int[count];
        int[] lengths = new int[count];
        long[] offsets = new long[count];
        long id = 0;
        for (int index = 0; index < count; index++) {
            long delta = varint(input);
            if ((index > 0 && delta == 0) || delta > Long.MAX_VALUE - id) {
                throw new IOException("Invalid PMTiles tile index.");
            }
            id += delta;
            ids[index] = id;
        }
        for (int index = 0; index < count; index++) {
            runs[index] = integer(varint(input), Integer.MAX_VALUE);
        }
        for (int index = 0; index < count; index++) {
            lengths[index] = integer(varint(input), MAX_TILE);
        }
        for (int index = 0; index < count; index++) {
            long encoded = varint(input);
            if (encoded == 0) {
                if (index == 0 || offsets[index - 1] > Long.MAX_VALUE - lengths[index - 1]) {
                    throw new IOException("Invalid PMTiles offset.");
                }
                offsets[index] = offsets[index - 1] + lengths[index - 1];
            } else {
                offsets[index] = encoded - 1;
            }
        }
        return new Directory(ids, runs, lengths, offsets);
    }

    private static Range range(long offset, long length, long fileSize) throws IOException {
        if (offset < 0 || length < 0 || offset > fileSize || length > fileSize - offset ||
            (length > 0 && offset < HEADER_SIZE)) {
            throw new IOException("PMTiles index is outside the archive.");
        }
        return new Range(offset, length);
    }

    private static Range section(Range section, long offset, long length) throws IOException {
        if (offset < 0 || length <= 0 || offset > section.length() || length > section.length() - offset) {
            throw new IOException("PMTiles entry is outside its section.");
        }
        return new Range(section.offset() + offset, length);
    }

    private static byte[] read(RandomAccessFile input, Range range, int compression, int limit) throws IOException {
        int length = integer(range.length(), limit);
        input.seek(range.offset());
        byte[] bytes = new byte[length];
        input.readFully(bytes);
        if (compression != 2) {
            return bytes;
        }
        try (GZIPInputStream gzip = new GZIPInputStream(new ByteArrayInputStream(bytes));
             ByteArrayOutputStream decoded = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            for (int count; (count = gzip.read(buffer)) != -1;) {
                if (count > limit - decoded.size()) {
                    throw new IOException("Expanded PMTiles entry is too large.");
                }
                decoded.write(buffer, 0, count);
            }
            return decoded.toByteArray();
        }
    }

    private static int integer(long value, int maximum) throws IOException {
        if (value < 0 || value > maximum) {
            throw new IOException("PMTiles entry exceeds its size limit.");
        }
        return (int) value;
    }

    private static long varint(InputStream input) throws IOException {
        long result = 0;
        for (int shift = 0; shift <= 56; shift += 7) {
            int next = input.read();
            if (next < 0) {
                throw new EOFException("Incomplete PMTiles variable-length integer.");
            }
            result |= (long) (next & 127) << shift;
            if (next < 128) {
                return result;
            }
        }
        throw new IOException("Oversized PMTiles variable-length integer.");
    }

    static long tileId(int zoom, int x, int y) throws IOException {
        if (zoom < 0 || zoom > MAX_ZOOM || x < 0 || y < 0 || x >= (1 << zoom) || y >= (1 << zoom)) {
            throw new IOException("Invalid PMTiles coordinates.");
        }
        long id = ((1L << (zoom * 2)) - 1) / 3;
        for (int step = (1 << zoom) / 2; step > 0; step /= 2) {
            int east = (x & step) == 0 ? 0 : 1;
            int south = (y & step) == 0 ? 0 : 1;
            id += (long) step * step * ((3 * east) ^ south);
            if (south == 0) {
                if (east == 1) {
                    x = step - 1 - x;
                    y = step - 1 - y;
                }
                int previousX = x;
                x = y;
                y = previousX;
            }
        }
        return id;
    }
}
