package app.cortex.android.maps;

import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.zip.CRC32;

final class Rg2Graph implements Closeable {
    enum Profile {
        WALK("Walking", 2, false), HIKE("Hiking", 1, true), CYCLE("Cycling", 4, false), DRIVE("Driving", 8, false);

        final String label;
        final int mask;
        final boolean preferTrails;

        Profile(String label, int mask, boolean preferTrails) {
            this.label = label;
            this.mask = mask;
            this.preferTrails = preferTrails;
        }
    }

    record Result(int[] coordinates, double distance, double originSnap, double destinationSnap) {}
    private record Bounds(int south, int west, int north, int east) {
        boolean contains(int lat, int lon) { return lat >= south && lat <= north && lon >= west && lon <= east; }

        boolean near(GuidanceGeometry.Position point) {
            // The latitude band and conservative longitude margin bound the 1 km snap search.
            double lat = point.latitude();
            if (lat + SNAP_DEGREES < south / E7 || lat - SNAP_DEGREES > north / E7) {
                return false;
            }
            double lon = point.longitude();
            double minLon = west / E7;
            double maxLon = east / E7;
            if (lon >= minLon && lon <= maxLon) {
                return true;
            }
            double edge = Math.min(Math.abs(wrap(lon - minLon)), Math.abs(wrap(lon - maxLon)));
            double polar = Math.min(90, Math.abs(lat) + SNAP_DEGREES);
            return edge <= SNAP_DEGREES / Math.cos(Math.toRadians(polar));
        }
    }

    private record Entry(Bounds bounds, long offset, int bytes, int crc, int end) {}
    private record Node(int lat, int lon, int start, int access) {
        GuidanceGeometry.Position position() { return new GuidanceGeometry.Position(lat / E7, lon / E7); }
    }
    private record Edge(int target, long length, int flags) {}
    private record Cell(Node[] nodes, Edge[] edges) {}
    private record Snap(int address, double meters) {}
    private record Endpoints(Snap start, Snap finish) {}
    private record Visit(int address, long cost, long distance, Visit previous) {}
    private record Pending(Visit visit, long priority) {}

    private static final int PAGE_BYTES = 4096;
    private static final int ENTRIES_PER_PAGE = 127;
    private static final int MAX_CELL_BYTES = 65_536;
    private static final int MAX_SEARCH = 250_000;
    private static final int MAX_QUEUE = 500_000;
    private static final int MAX_POINTS = 16_384;
    private static final double E7 = 10_000_000;
    private static final double SNAP_METERS = 1_000;
    private static final double SNAP_DEGREES = 0.0091;
    private static final int MAX_SNAPS = 6;
    private static final int MAX_SNAP_PAIRS = 12;

    private final RandomAccessFile input;
    private final long length;
    private final int entries;
    private final long cellStart;
    private final double costScale;
    private final Bounds bounds;
    private final Map<Integer, ByteBuffer> pages = cache(24);
    private final Map<Integer, Cell> cells = cache(64);

    Rg2Graph(File file) throws IOException {
        input = new RandomAccessFile(file, "r");
        try {
            length = input.length();
            ByteBuffer header = pageAt(0);
            if (header.getInt(0) != 0x32524752 || header.getInt(4) != 2 || unsigned(header.getInt(8)) != length) {
                throw corrupt();
            }
            entries = header.getInt(12);
            int scale = header.getInt(24);
            if (entries <= 0 || entries >= 1 << 23 || header.getInt(16) == 0 || header.getInt(20) == 0
                || scale < 0 || scale > 100_000) {
                throw corrupt();
            }
            costScale = scale / 1_000d;
            cellStart = (1L + (entries + ENTRIES_PER_PAGE - 1) / ENTRIES_PER_PAGE) * PAGE_BYTES;
            bounds = bounds(header, 32);
            Entry root = entry(0);
            if (!root.bounds().equals(bounds) || root.end() != entries) {
                throw corrupt();
            }
        } catch (IOException | RuntimeException failure) {
            input.close();
            throw failure;
        }
    }

    boolean covers(GuidanceGeometry.Position origin, GuidanceGeometry.Position destination) {
        return bounds.near(origin) && bounds.near(destination);
    }

    Result route(GuidanceGeometry.Position origin, GuidanceGeometry.Position destination, Profile profile, boolean avoidHighways)
        throws IOException {
        List<Snap> starts = snaps(origin, profile, avoidHighways, false);
        List<Snap> finishes = snaps(destination, profile, avoidHighways, true);
        if (starts.isEmpty() || finishes.isEmpty()) {
            throw new NoRoute("No suitable road or trail near one of the endpoints for this profile.");
        }
        List<Endpoints> pairs = new ArrayList<>();
        for (Snap start : starts) {
            for (Snap finish : finishes) {
                if (start.address() != finish.address()) {
                    pairs.add(new Endpoints(start, finish));
                }
            }
        }
        if (pairs.isEmpty()) {
            throw new NoRoute("Both locations match the same routing point.");
        }
        // Try the nearest eligible pairing first. A nearby spur can be isolated from the main network.
        pairs.sort(Comparator.comparingDouble(pair -> pair.start().meters() + pair.finish().meters()));
        SearchBudget budget = new SearchBudget();
        for (int index = 0; index < Math.min(MAX_SNAP_PAIRS, pairs.size()); index++) {
            Endpoints pair = pairs.get(index);
            Result result = search(pair.start(), pair.finish(), profile, avoidHighways, budget);
            if (result != null) {
                return result;
            }
        }
        throw new NoRoute("No connected route for this travel profile in the selected pack.");
    }

    private static final class SearchBudget {
        int remaining = MAX_SEARCH;
    }

    private Result search(Snap start, Snap finish, Profile profile, boolean avoidHighways, SearchBudget budget)
        throws IOException {
        Node goal = node(finish.address());
        GuidanceGeometry.Position goalPosition = goal.position();
        Map<Integer, Visit> best = new HashMap<>();
        PriorityQueue<Pending> pending = new PriorityQueue<>(Comparator.comparingLong(Pending::priority));
        Visit initial = new Visit(start.address(), 0, 0, null);
        best.put(initial.address(), initial);
        pending.add(new Pending(initial, estimate(node(initial.address()), goalPosition)));
        while (!pending.isEmpty()) {
            checkCancelled();
            Visit current = pending.remove().visit();
            if (best.get(current.address()) != current) {
                continue;
            }
            if (--budget.remaining < 0) {
                throw new NoRoute("This route exceeded the search limit. Try a shorter trip.");
            }
            if (current.address() == finish.address()) {
                return result(current, start, finish);
            }
            Cell cell = cell(current.address() >>> 9);
            int slot = current.address() & 511;
            if (slot >= cell.nodes().length) {
                throw corrupt();
            }
            for (int i = cell.nodes()[slot].start(), limit = edgeEnd(cell, slot); i < limit; i++) {
                Edge edge = cell.edges()[i];
                if (!eligible(edge, profile, avoidHighways)) {
                    continue;
                }
                long penalty = profile.preferTrails && (edge.flags() & 32) == 0 ? edge.length() / 4 : 0;
                long cost = current.cost() + edge.length() + penalty;
                Visit prior = best.get(edge.target());
                if (prior != null && prior.cost() <= cost) {
                    continue;
                }
                if ((prior == null && best.size() >= MAX_SEARCH) || pending.size() >= MAX_QUEUE) {
                    throw new NoRoute("This route exceeded the search limit. Try a shorter trip.");
                }
                Visit candidate = new Visit(edge.target(), cost, current.distance() + edge.length(), current);
                best.put(candidate.address(), candidate);
                pending.add(new Pending(candidate, cost + estimate(node(candidate.address()), goalPosition)));
            }
        }
        return null;
    }

    private Result result(Visit goal, Snap start, Snap finish) throws IOException {
        List<Node> path = new ArrayList<>();
        for (Visit visit = goal; visit != null; visit = visit.previous()) {
            checkCancelled();
            Node point = node(visit.address());
            Node last = path.isEmpty() ? null : path.get(path.size() - 1);
            if (last == null || last.lat() != point.lat() || last.lon() != point.lon()) {
                if (path.size() >= MAX_POINTS) {
                    throw new NoRoute("This route is too long to display. Try a shorter trip.");
                }
                path.add(point);
            }
        }
        if (path.size() < 2) {
            throw new NoRoute("The route has no distinct display points.");
        }
        Collections.reverse(path);
        int[] coordinates = new int[path.size() * 2];
        for (int index = 0; index < path.size(); index++) {
            coordinates[index * 2] = path.get(index).lat();
            coordinates[index * 2 + 1] = path.get(index).lon();
        }
        return new Result(coordinates, goal.distance() / 100d, start.meters(), finish.meters());
    }

    private long estimate(Node node, GuidanceGeometry.Position goal) {
        return (long) (GuidanceGeometry.distance(node.position(), goal) * costScale);
    }

    private List<Snap> snaps(GuidanceGeometry.Position point, Profile profile, boolean avoidHighways, boolean incoming)
        throws IOException {
        List<Snap> closest = new ArrayList<>(MAX_SNAPS + 1);
        double nearestGeometry = Double.POSITIVE_INFINITY;
        int mask = avoidHighways ? profile.mask << 4 : profile.mask;
        for (int index = 0; index < entries;) {
            checkCancelled();
            Entry entry = entry(index);
            if (!entry.bounds().near(point)) {
                index = entry.end();
                continue;
            }
            if (entry.offset() != 0) {
                Cell cell = cell(index);
                for (int slot = 0; slot < cell.nodes().length; slot++) {
                    Node node = cell.nodes()[slot];
                    double distance = GuidanceGeometry.distance(point, node.position());
                    nearestGeometry = Math.min(nearestGeometry, distance);
                    if (distance <= SNAP_METERS && (closest.size() < MAX_SNAPS || distance < closest.get(closest.size() - 1).meters())
                        && (incoming ? (node.access() & mask) != 0 : hasExit(cell, slot, profile, avoidHighways))) {
                        closest.add(new Snap(index << 9 | slot, distance));
                        closest.sort(Comparator.comparingDouble(Snap::meters));
                        if (closest.size() > MAX_SNAPS) {
                            closest.remove(closest.size() - 1);
                        }
                    }
                }
            }
            index++;
        }
        if (!closest.isEmpty()) {
            double limit = nearestGeometry <= 20 ? 35 : Math.min(SNAP_METERS, closest.get(0).meters() + 60);
            closest.removeIf(candidate -> candidate.meters() > limit);
        }
        return closest;
    }

    private static boolean hasExit(Cell cell, int slot, Profile profile, boolean avoidHighways) {
        for (int i = cell.nodes()[slot].start(), end = edgeEnd(cell, slot); i < end; i++) {
            if (eligible(cell.edges()[i], profile, avoidHighways)) {
                return true;
            }
        }
        return false;
    }

    private static boolean eligible(Edge edge, Profile profile, boolean avoidHighways) {
        return (edge.flags() & profile.mask) != 0 && (!avoidHighways || (edge.flags() & 16) == 0);
    }

    private static int edgeEnd(Cell cell, int slot) {
        return slot + 1 == cell.nodes().length ? cell.edges().length : cell.nodes()[slot + 1].start();
    }

    private Node node(int address) throws IOException {
        Cell cell = cell(address >>> 9);
        int slot = address & 511;
        if (slot >= cell.nodes().length) {
            throw corrupt();
        }
        return cell.nodes()[slot];
    }

    private Cell cell(int index) throws IOException {
        Cell cached = cells.get(index);
        if (cached != null) {
            return cached;
        }
        Entry entry = entry(index);
        if (entry.offset() == 0) {
            throw corrupt();
        }
        ByteBuffer data = read(entry.offset(), entry.bytes());
        checkCrc(data, entry.bytes(), entry.crc());
        int nodeCount = data.getInt();
        int edgeCount = data.getInt();
        int extras = data.getInt();
        if (nodeCount <= 0 || nodeCount > 512 || edgeCount < 0 || extras < 0
            || 12L + 16L * nodeCount + 12L * edgeCount + extras > entry.bytes()) {
            throw corrupt();
        }
        Node[] nodes = new Node[nodeCount];
        int prior = 0;
        for (int indexInCell = 0; indexInCell < nodes.length; indexInCell++) {
            Node node = new Node(data.getInt(), data.getInt(), data.getInt(), data.getInt());
            if (!entry.bounds().contains(node.lat(), node.lon()) || node.start() < prior || node.start() > edgeCount
                || (indexInCell == 0 && node.start() != 0) || (node.access() & ~511) != 0) {
                throw corrupt();
            }
            prior = node.start();
            nodes[indexInCell] = node;
        }
        Edge[] edges = new Edge[edgeCount];
        for (int i = 0; i < edges.length; i++) {
            Edge edge = new Edge(data.getInt(), unsigned(data.getInt()), data.getInt());
            if ((edge.target() >>> 9) >= entries || edge.length() == 0 || (edge.flags() & 15) == 0
                || (edge.flags() & 192) != 0) {
                throw corrupt();
            }
            edges[i] = edge;
        }
        Cell loaded = new Cell(nodes, edges);
        cells.put(index, loaded);
        return loaded;
    }

    private Entry entry(int index) throws IOException {
        if (index < 0 || index >= entries) {
            throw corrupt();
        }
        int page = index / ENTRIES_PER_PAGE;
        ByteBuffer data = pages.get(page);
        if (data == null) {
            data = pageAt((page + 1L) * PAGE_BYTES);
            if (data.getInt(0) != page) {
                throw corrupt();
            }
            pages.put(page, data);
        }
        int base = 4 + index % ENTRIES_PER_PAGE * 32;
        long offset = unsigned(data.getInt(base + 16));
        int bytes = data.getInt(base + 20);
        int end = data.getInt(base + 28);
        if (end <= index || end > entries
            || (offset == 0 ? (end <= index + 1 || bytes != 0)
                : (end != index + 1 || offset < cellStart || bytes < 12 || bytes > MAX_CELL_BYTES || offset + bytes > length))) {
            throw corrupt();
        }
        return new Entry(bounds(data, base), offset, bytes, data.getInt(base + 24), end);
    }

    private static Bounds bounds(ByteBuffer data, int offset) throws IOException {
        Bounds result = new Bounds(data.getInt(offset), data.getInt(offset + 4), data.getInt(offset + 8), data.getInt(offset + 12));
        if (result.south() < -90 * E7 || result.north() > 90 * E7 || result.west() < -180 * E7
            || result.east() > 180 * E7 || result.south() > result.north() || result.west() > result.east()) {
            throw corrupt();
        }
        return result;
    }

    private ByteBuffer pageAt(long offset) throws IOException {
        ByteBuffer data = read(offset, PAGE_BYTES);
        checkCrc(data, PAGE_BYTES - 4, data.getInt(PAGE_BYTES - 4));
        return data;
    }

    private ByteBuffer read(long offset, int count) throws IOException {
        if (offset < 0 || offset + count > length) {
            throw corrupt();
        }
        byte[] bytes = new byte[count];
        input.seek(offset);
        input.readFully(bytes);
        return ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
    }

    private static void checkCrc(ByteBuffer data, int count, int expected) throws IOException {
        CRC32 crc = new CRC32();
        crc.update(data.array(), 0, count);
        if ((int) crc.getValue() != expected) {
            throw corrupt();
        }
    }

    private static long unsigned(int value) { return Integer.toUnsignedLong(value); }
    private static double wrap(double lon) { return lon - 360 * Math.floor((lon + 180) / 360); }

    static void checkCancelled() throws InterruptedIOException {
        if (Thread.currentThread().isInterrupted()) {
            throw new InterruptedIOException("Routing cancelled.");
        }
    }

    private static IOException corrupt() {
        return new IOException("Invalid or damaged Callisto RG2 routing pack.");
    }

    private static <V> Map<Integer, V> cache(int limit) {
        return new LinkedHashMap<Integer, V>(limit, 0.75f, true) {
            @Override protected boolean removeEldestEntry(Map.Entry<Integer, V> eldest) { return size() > limit; }
        };
    }

    @Override public void close() throws IOException { input.close(); }

    static final class NoRoute extends IOException {
        NoRoute(String message) { super(message); }
    }
}
