package app.cortex.android.maps;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.IntToDoubleFunction;

final class MapSampling {
    static final int TRACK_LAYER_POINTS = 20_000;
    static final int PLAYBACK_POINTS = 4_096;
    private static final int SINGLE_TRACK_POINTS = 8_000;

    record Track(long id, List<MapStore.Fix> fixes, TrackTimeline timeline) {}
    record Sample(MapStore.Fix fix, long offset, String label, long source) {
        Sample(MapStore.Fix fix, long offset, String label) {
            this(fix, offset, label, 0);
        }
    }
    record Slice(long id, List<Sample> samples) {}

    private record Range(Track track, int start, int end) {
        int size() { return end - start; }
    }

    static List<Slice> layer(List<Track> tracks) {
        return layer(tracks, TRACK_LAYER_POINTS);
    }

    static List<Slice> layer(List<Track> tracks, int budget) {
        List<Range> ranges = new ArrayList<>();
        long allPoints = 0;
        for (Track track : tracks) {
            for (TrackTimeline.Segment segment : track.timeline().segments) {
                ranges.add(new Range(track, segment.start(), segment.end()));
                allPoints += segment.end() - segment.start();
            }
        }
        int remaining = budget;
        List<Slice> result = new ArrayList<>();
        for (Range range : ranges) {
            if (remaining == 0) {
                break;
            }
            int share = (int) Math.round(remaining * (range.size() / (double) allPoints));
            int count = Math.min(remaining, Math.min(range.size(),
                Math.min(SINGLE_TRACK_POINTS, Math.max(share, 2))));
            List<Sample> sampled = new ArrayList<>(count);
            for (int relative : indices(range.size(), count, index ->
                corner(range.track().fixes(), range.start() + index))) {
                int index = range.start() + relative;
                sampled.add(new Sample(range.track().fixes().get(index), range.track().timeline().offset(index), "", range.track().id()));
            }
            result.add(new Slice(range.track().id(), sampled));
            remaining -= count;
            allPoints -= range.size();
        }
        return result;
    }

    static List<Sample> playback(List<Slice> layer, long track) {
        List<Sample> points = new ArrayList<>();
        for (Slice slice : layer) {
            if (slice.id() == track) {
                points.addAll(slice.samples());
            }
        }
        return playbackSample(points);
    }

    static List<Sample> chronological(List<Slice> layer, List<Sample> markers) {
        List<Sample> events = new ArrayList<>();
        for (Slice slice : layer) {
            for (Sample sample : slice.samples()) {
                if (sample.fix().time() != MapStore.UNKNOWN_TIME) {
                    events.add(new Sample(sample.fix(), sample.offset(), "Recorded track", sample.source()));
                }
            }
        }
        events.addAll(markers);
        events.sort(Comparator.comparingLong(event -> event.fix().time()));
        List<Sample> timeline = new ArrayList<>(events.size());
        long offset = 0;
        Sample previous = null;
        for (Sample event : events) {
            if (previous != null) {
                long delta = event.source() != 0 && event.source() == previous.source() && event.offset() >= previous.offset()
                    ? event.offset() - previous.offset() : Math.min(5_000, event.fix().time() - previous.fix().time());
                offset += Math.max(1, delta);
            }
            timeline.add(new Sample(event.fix(), offset, event.label(), event.source()));
            previous = event;
        }
        return playbackSample(timeline);
    }

    private static List<Sample> playbackSample(List<Sample> points) {
        if (points.size() <= PLAYBACK_POINTS) {
            return points;
        }
        List<Sample> result = new ArrayList<>(PLAYBACK_POINTS);
        for (int index : indices(points.size(), PLAYBACK_POINTS, i ->
            points.get(i).source() == 0 ? 1 : 0)) {
            result.add(points.get(index));
        }
        return result;
    }

    static int pointAt(List<Sample> points, long offset) {
        int low = 0;
        int high = points.size() - 1;
        while (low < high) {
            int middle = (low + high + 1) >>> 1;
            if (points.get(middle).offset() <= offset) {
                low = middle;
            } else {
                high = middle - 1;
            }
        }
        return low;
    }

    private static List<Integer> indices(int size, int count, IntToDoubleFunction score) {
        List<Integer> result = new ArrayList<>(count);
        result.add(0);
        for (int bucket = 0; bucket < count - 2; bucket++) {
            int lo = 1 + (int) ((long) bucket * (size - 2) / (count - 2));
            int hi = 1 + (int) ((long) (bucket + 1) * (size - 2) / (count - 2));
            int best = (lo + hi - 1) / 2;
            double bestScore = score.applyAsDouble(best);
            for (int index = lo; index < hi; index++) {
                double value = score.applyAsDouble(index);
                if (value > bestScore) {
                    best = index;
                    bestScore = value;
                }
            }
            result.add(best);
        }
        if (count > 1) {
            result.add(size - 1);
        }
        return result;
    }

    private static double corner(List<MapStore.Fix> points, int index) {
        MapStore.Fix before = points.get(index - 1);
        MapStore.Fix middle = points.get(index);
        MapStore.Fix after = points.get(index + 1);
        double ax = Math.IEEEremainder(middle.longitude() - before.longitude(), 360);
        double ay = middle.latitude() - before.latitude();
        double bx = Math.IEEEremainder(after.longitude() - middle.longitude(), 360);
        double by = after.latitude() - middle.latitude();
        double dot = ax * bx + ay * by;
        return Math.abs(ax * by - ay * bx) / Math.max(1e-12, Math.hypot(ax + bx, ay + by))
            + (dot < 0 ? Math.min(Math.hypot(ax, ay), Math.hypot(bx, by)) : 0);
    }
}
