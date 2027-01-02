package app.cortex.android.maps;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

final class TrackTimeline {
    static final long GAP_MILLIS = 15_000;
    private static final long GAP_PREVIEW_MILLIS = 400;
    private static final long MAX_PLAYBACK_STEP_MILLIS = 60_000;
    private static final double EARTH_RADIUS_METERS = 6_371_000;

    record Segment(int start, int end) {}

    private final long[] offsets;
    final List<Segment> segments = new ArrayList<>();
    long recordedMillis;
    double distanceMeters;

    TrackTimeline(List<MapStore.Fix> fixes) {
        this(fixes, false);
    }

    TrackTimeline(List<MapStore.Fix> fixes, boolean imported) {
        offsets = new long[fixes.size()];
        int segmentStart = 0;
        for (int index = 1; index < fixes.size(); index++) {
            MapStore.Fix previous = fixes.get(index - 1);
            MapStore.Fix current = fixes.get(index);
            long elapsed = elapsedBetween(previous, current);
            if (current.segmentStart() || !imported && recordingGap(current, elapsed)) {
                segments.add(new Segment(segmentStart, index));
                segmentStart = index;
                offsets[index] = offsets[index - 1] + GAP_PREVIEW_MILLIS;
            } else {
                recordedMillis += Math.min(Math.max(0, elapsed), Long.MAX_VALUE - recordedMillis);
                distanceMeters += distance(previous, current);
                offsets[index] = offsets[index - 1] + (elapsed < 0 ? 1_000 : Math.max(1, Math.min(MAX_PLAYBACK_STEP_MILLIS, elapsed)));
            }
        }
        if (!fixes.isEmpty()) {
            segments.add(new Segment(segmentStart, fixes.size()));
        }
    }

    long duration() {
        return offsets.length == 0 ? 0 : offsets[offsets.length - 1];
    }

    long offset(int point) {
        return offsets[point];
    }

    int pointAt(long millis) {
        int index = Arrays.binarySearch(offsets, millis);
        return index >= 0 ? index : Math.max(0, -index - 2);
    }

    static long elapsedBetween(MapStore.Fix previous, MapStore.Fix current) {
        boolean timed = previous.time() != MapStore.UNKNOWN_TIME && current.time() != MapStore.UNKNOWN_TIME;
        return previous.elapsedMillis() != null && current.elapsedMillis() != null
            ? current.elapsedMillis() - previous.elapsedMillis() : timed ? current.time() - previous.time() : -1;
    }

    static boolean recordingGap(MapStore.Fix current, long elapsed) {
        return elapsed < 0 || current.elapsedMillis() == null && elapsed >= GAP_MILLIS;
    }

    static double distance(MapStore.Fix a, MapStore.Fix b) {
        double lat1 = Math.toRadians(a.latitude());
        double lat2 = Math.toRadians(b.latitude());
        double lat = Math.sin((lat2 - lat1) / 2);
        double lon = Math.sin(Math.toRadians(b.longitude() - a.longitude()) / 2);
        double arc = lat * lat + Math.cos(lat1) * Math.cos(lat2) * lon * lon;
        return 2 * EARTH_RADIUS_METERS * Math.asin(Math.sqrt(Math.max(0, Math.min(1, arc))));
    }
}
