package app.cortex.android.maps;

import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.PriorityQueue;

final class Gsi2Index implements Closeable {
    static final int RESULT_LIMIT = 32;
    private static final int HEADER = 64;
    private static final int DICTIONARY = 44;
    private static final int POSTING = 8;
    private static final int RECORD = 12;
    private static final int MAX_TERMS = 1024;
    private static final String[] KINDS = {"Place", "Street", "Address", "POI", "Trail"};
    static final Comparator<Hit> ORDER = Comparator.comparingInt(Hit::rank)
        .thenComparing(Hit::name, String.CASE_INSENSITIVE_ORDER).thenComparing(Hit::address)
        .thenComparingDouble(Hit::latitude).thenComparingDouble(Hit::longitude);

    record Hit(String name, String address, String category, String kind, double latitude, double longitude, int rank) {}
    private record Term(byte[] value, int first, int count) {}
    static final class Budget {
        int remaining = 8192;
        boolean limited;
    }

    private final RandomAccessFile input;
    private final long length;
    private final int records;
    private final int terms;
    private final int postings;
    private final long postingStart;
    private final long directoryStart;
    private final long recordStart;

    Gsi2Index(File file) throws IOException {
        input = new RandomAccessFile(file, "r");
        try {
            length = input.length();
            ByteBuffer header = read(0, HEADER);
            if (header.getInt(0) != 0x32495347 || header.getInt(4) != 2 || u32(header.getInt(8)) != length
                || header.getInt(24) != HEADER || hash(header.array(), 60) != header.getInt(60)) {
                throw invalid();
            }
            records = header.getInt(12);
            terms = header.getInt(16);
            postings = header.getInt(20);
            postingStart = u32(header.getInt(28));
            directoryStart = u32(header.getInt(32));
            recordStart = u32(header.getInt(36));
            if (records < 0 || records > 1_000_000 || terms < 0 || terms > 2_000_000
                || postings < 0 || postings > 16_000_000
                || postingStart != HEADER + (long) DICTIONARY * terms
                || directoryStart != postingStart + (long) POSTING * postings
                || recordStart != directoryStart + (long) RECORD * records || recordStart > length) {
                throw invalid();
            }
            for (int i = 40; i < 60; i++) {
                if (header.get(i) != 0) {
                    throw invalid();
                }
            }
        } catch (IOException | RuntimeException failure) {
            input.close();
            throw failure;
        }
    }

    List<Hit> search(String query, Budget budget) throws IOException {
        List<String> words = words(query, 16);
        if (words.isEmpty()) {
            return new ArrayList<>();
        }
        byte[] anchor = words.stream().map(word -> word.getBytes(StandardCharsets.ISO_8859_1))
            .max(Comparator.comparingInt(value -> value.length)).orElse(new byte[0]);
        int index = lowerBound(anchor);
        BitSet seen = new BitSet(records);
        PriorityQueue<Hit> results = new PriorityQueue<>(RESULT_LIMIT, ORDER.reversed());
        for (int scanned = 0; index < terms; index++, scanned++) {
            Rg2Graph.checkCancelled();
            Term term = term(index);
            if (!startsWith(term.value(), anchor)) {
                break;
            }
            if (scanned >= MAX_TERMS) {
                budget.limited = true;
                break;
            }
            int last = -1;
            for (int slot = term.first(); slot < term.first() + term.count(); slot++) {
                Rg2Graph.checkCancelled();
                if (budget.remaining == 0) {
                    budget.limited = true;
                    return sorted(results);
                }
                budget.remaining--;
                int id = posting(slot, index);
                if (id <= last) {
                    throw invalid();
                }
                last = id;
                if (seen.get(id)) {
                    continue;
                }
                seen.set(id);
                Hit hit = record(id, query, words);
                if (hit != null && (results.size() < RESULT_LIMIT || ORDER.compare(hit, results.peek()) < 0)) {
                    if (results.size() == RESULT_LIMIT) {
                        results.remove();
                    }
                    results.add(hit);
                }
            }
        }
        return sorted(results);
    }

    private static List<Hit> sorted(PriorityQueue<Hit> results) {
        List<Hit> sorted = new ArrayList<>(results);
        sorted.sort(ORDER);
        return sorted;
    }

    private int lowerBound(byte[] prefix) throws IOException {
        int lo = 0;
        int hi = terms;
        while (lo < hi) {
            int mid = lo + (hi - lo) / 2;
            if (compare(term(mid).value(), prefix) < 0) {
                lo = mid + 1;
            } else {
                hi = mid;
            }
        }
        return lo;
    }

    private Term term(int index) throws IOException {
        ByteBuffer bytes = read(HEADER + (long) index * DICTIONARY, DICTIONARY);
        if (addInt(hash(bytes.array(), 40), index) != bytes.getInt(40)) {
            throw invalid();
        }
        int length = 0;
        while (length < 32 && bytes.get(length) != 0) {
            length++;
        }
        if (length == 0 || length > 31) {
            throw invalid();
        }
        for (int i = length; i < 32; i++) {
            if (bytes.get(i) != 0) {
                throw invalid();
            }
        }
        int first = bytes.getInt(32);
        int count = bytes.getInt(36);
        if (first < 0 || count <= 0 || (long) first + count > postings) {
            throw invalid();
        }
        return new Term(Arrays.copyOf(bytes.array(), length), first, count);
    }

    private int posting(int slot, int dictionaryIndex) throws IOException {
        ByteBuffer bytes = read(postingStart + (long) POSTING * slot, POSTING);
        int id = bytes.getInt(0);
        if (id < 0 || id >= records || addInt(addInt(hash(bytes.array(), 4), dictionaryIndex), slot) != bytes.getInt(4)) {
            throw invalid();
        }
        return id;
    }

    private Hit record(int id, String query, List<String> queryWords) throws IOException {
        ByteBuffer entry = read(directoryStart + (long) id * RECORD, RECORD);
        int count = entry.getInt(4);
        if (count < 13 || count > 233) {
            throw invalid();
        }
        ByteBuffer bytes = read(recordStart + u32(entry.getInt(0)), count);
        if (hash(addInt(hash(entry.array(), 8), id), bytes.array(), count) != entry.getInt(8)) {
            throw invalid();
        }
        double lat = bytes.getInt() / 1e7;
        double lon = bytes.getInt() / 1e7;
        int kind = Byte.toUnsignedInt(bytes.get());
        int nameSize = Byte.toUnsignedInt(bytes.get());
        int addressSize = Byte.toUnsignedInt(bytes.get());
        int categorySize = Byte.toUnsignedInt(bytes.get());
        if (Math.abs(lat) > 90 || Math.abs(lon) > 180 || kind >= KINDS.length || nameSize == 0
            || nameSize > 63 || addressSize > 127 || categorySize > 31
            || 12 + nameSize + addressSize + categorySize != count) {
            throw invalid();
        }
        String name = field(bytes, nameSize);
        String address = field(bytes, addressSize);
        String category = field(bytes, categorySize);
        List<String> primary = words(name + " " + address, Integer.MAX_VALUE);
        List<String> categories = words(category, Integer.MAX_VALUE);
        boolean categoryMatch = false;
        for (String word : queryWords) {
            if (primary.stream().anyMatch(token -> token.startsWith(word))) {
                continue;
            }
            if (categories.stream().noneMatch(token -> token.startsWith(word))) {
                return null;
            }
            categoryMatch = true;
        }
        int rank = name.equalsIgnoreCase(query) || address.equalsIgnoreCase(query) ? 0 : categoryMatch ? 2 : 1;
        return new Hit(name, address, category, KINDS[kind], lat, lon, rank);
    }

    private static String field(ByteBuffer bytes, int length) throws IOException {
        byte[] text = new byte[length];
        bytes.get(text);
        for (byte value : text) {
            int n = Byte.toUnsignedInt(value);
            if (n < 32 || n == 127) {
                throw invalid();
            }
        }
        return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(text)).toString();
    }

    private static List<String> words(String text, int cap) {
        LinkedHashSet<String> result = new LinkedHashSet<>();
        byte[] source = text.getBytes(StandardCharsets.UTF_8);
        StringBuilder word = new StringBuilder(31);
        // Keep one Java character per UTF-8 byte to match Callisto even if byte 31 splits a code point.
        for (int offset = 0; offset <= source.length; offset++) {
            int value = offset == source.length ? 32 : Byte.toUnsignedInt(source[offset]);
            if (value >= 'A' && value <= 'Z') {
                value += 32;
            }
            if (value >= 128 || value >= 'a' && value <= 'z' || value >= '0' && value <= '9') {
                if (word.length() < 31) {
                    word.append((char) value);
                }
            } else if (word.length() > 0) {
                result.add(word.toString());
                word.setLength(0);
                if (result.size() == cap) {
                    break;
                }
            }
        }
        return new ArrayList<>(result);
    }

    private static int compare(byte[] a, byte[] b) {
        for (int i = 0; i < Math.min(a.length, b.length); i++) {
            int diff = Byte.toUnsignedInt(a[i]) - Byte.toUnsignedInt(b[i]);
            if (diff != 0) {
                return diff;
            }
        }
        return a.length - b.length;
    }

    private static boolean startsWith(byte[] value, byte[] prefix) {
        if (value.length < prefix.length) {
            return false;
        }
        for (int index = 0; index < prefix.length; index++) {
            if (value[index] != prefix[index]) {
                return false;
            }
        }
        return true;
    }

    private ByteBuffer read(long offset, int size) throws IOException {
        if (offset < 0 || offset > length - size) {
            throw invalid();
        }
        byte[] bytes = new byte[size];
        input.seek(offset);
        input.readFully(bytes);
        return ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
    }

    private static int hash(byte[] bytes, int size) { return hash(0x811c9dc5, bytes, size); }

    private static int hash(int value, byte[] bytes, int size) {
        for (int i = 0; i < size; i++) {
            value = (value ^ Byte.toUnsignedInt(bytes[i])) * 16_777_619;
        }
        return value;
    }

    private static int addInt(int hash, int value) {
        for (int shift = 0; shift < 32; shift += 8) {
            hash = (hash ^ (value >>> shift & 255)) * 16_777_619;
        }
        return hash;
    }

    private static long u32(int value) { return Integer.toUnsignedLong(value); }
    private static IOException invalid() { return new IOException("Invalid or damaged GSI2 search index."); }
    @Override public void close() throws IOException { input.close(); }
}
