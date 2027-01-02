package app.cortex.android.maps;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

final class GuidanceGeometry {
    record Position(double latitude, double longitude) {}
    record Match(Position closest, Position ahead, double offset, double along, double remaining,
                 boolean gapAhead, boolean atLastSegment) {}

    private static final double RADIUS = 6_371_000;
    private static final double METERS_PER_DEGREE = Math.PI * RADIUS / 180;
    private static final double LOOKAHEAD_METERS = 35;
    private static final double PROGRESS_WINDOW_METERS = 100;

    private GuidanceGeometry() {}

    static double distance(Position from, Position to) {
        double start = Math.toRadians(from.latitude());
        double end = Math.toRadians(to.latitude());
        double lat = Math.sin((end - start) / 2);
        double lon = Math.sin(Math.toRadians(wrap(to.longitude() - from.longitude())) / 2);
        double angle = lat * lat + Math.cos(start) * Math.cos(end) * lon * lon;
        return RADIUS * 2 * Math.asin(Math.sqrt(Math.max(0, Math.min(1, angle))));
    }

    static double bearing(Position from, Position to) {
        double start = Math.toRadians(from.latitude());
        double end = Math.toRadians(to.latitude());
        double delta = Math.toRadians(wrap(to.longitude() - from.longitude()));
        double y = Math.sin(delta) * Math.cos(end);
        double x = Math.cos(start) * Math.sin(end) - Math.sin(start) * Math.cos(end) * Math.cos(delta);
        return (Math.toDegrees(Math.atan2(y, x)) + 360) % 360;
    }

    static final class Route {
        private final List<List<Position>> paths = new ArrayList<>();
        private final List<Leg> legs = new ArrayList<>();
        private final List<Integer> endLegs = new ArrayList<>();
        private double total;

        Route(List<List<Position>> source, boolean reverse) {
            List<List<Position>> ordered = new ArrayList<>(source);
            if (reverse) {
                Collections.reverse(ordered);
            }
            for (List<Position> part : ordered) {
                List<Position> path = new ArrayList<>(part);
                if (reverse) {
                    Collections.reverse(path);
                }
                append(path);
            }
        }

        private void append(List<Position> path) {
            int first = legs.size();
            for (int index = 1; index < path.size(); index++) {
                Position from = path.get(index - 1);
                Position to = path.get(index);
                double length = distance(from, to);
                if (length >= 0.05) {
                    legs.add(new Leg(from, to, total, length, paths.size()));
                    total += length;
                }
            }
            if (first < legs.size()) {
                paths.add(path);
                endLegs.add(legs.size() - 1);
            }
        }

        boolean usable() { return !legs.isEmpty(); }
        Position destination() { return legs.get(legs.size() - 1).to; }
        List<List<Position>> paths() { return paths; }

        Match match(Position fix, double priorAlong) {
            int nearest = 0;
            int nearby = -1;
            double nearestOffset = Double.POSITIVE_INFINITY;
            double nearbyOffset = Double.POSITIVE_INFINITY;
            double nearestFraction = 0;
            double nearbyFraction = 0;
            for (int index = 0; index < legs.size(); index++) {
                Leg leg = legs.get(index);
                double dx = wrap(fix.longitude() - leg.from.longitude()) * leg.scale;
                double dy = fix.latitude() - leg.from.latitude();
                double fraction = Math.max(0, Math.min(1, (dx * leg.x + dy * leg.y) / leg.squared));
                double offset = Math.hypot(dx - fraction * leg.x, dy - fraction * leg.y) * METERS_PER_DEGREE;
                if (offset < nearestOffset) {
                    nearest = index;
                    nearestOffset = offset;
                    nearestFraction = fraction;
                }
                if (priorAlong >= 0 && Math.abs(leg.start + fraction * leg.length - priorAlong) <= PROGRESS_WINDOW_METERS
                    && offset < nearbyOffset) {
                    nearby = index;
                    nearbyOffset = offset;
                    nearbyFraction = fraction;
                }
            }
            if (nearby >= 0 && nearbyOffset <= nearestOffset + 6) {
                nearest = nearby;
                nearestOffset = nearbyOffset;
                nearestFraction = nearbyFraction;
            }
            Leg leg = legs.get(nearest);
            double along = leg.start + nearestFraction * leg.length;
            int lastLeg = endLegs.get(leg.segment);
            double segmentEnd = legs.get(lastLeg).end();
            boolean lastSegment = leg.segment == paths.size() - 1;
            double lookahead = Math.min(along + LOOKAHEAD_METERS, segmentEnd);
            int aheadIndex = nearest;
            while (aheadIndex < lastLeg && legs.get(aheadIndex).end() < lookahead) {
                aheadIndex++;
            }
            Leg ahead = legs.get(aheadIndex);
            return new Match(leg.point(nearestFraction), ahead.point((lookahead - ahead.start) / ahead.length),
                nearestOffset, along, Math.max(0, total - along), !lastSegment && segmentEnd - along <= 15, lastSegment);
        }
    }

    private static final class Leg {
        final Position from;
        final Position to;
        final double start;
        final double length;
        final int segment;
        final double longitudeStep;
        final double scale;
        final double x;
        final double y;
        final double squared;

        Leg(Position from, Position to, double start, double length, int segment) {
            this.from = from;
            this.to = to;
            this.start = start;
            this.length = length;
            this.segment = segment;
            longitudeStep = wrap(to.longitude() - from.longitude());
            scale = Math.cos(Math.toRadians((from.latitude() + to.latitude()) / 2));
            x = longitudeStep * scale;
            y = to.latitude() - from.latitude();
            squared = x * x + y * y;
        }

        double end() { return start + length; }

        Position point(double fraction) {
            return new Position(from.latitude() + fraction * y, wrap(from.longitude() + fraction * longitudeStep));
        }
    }

    static List<List<Position>> splitAtDateline(List<Position> path) {
        List<List<Position>> lines = new ArrayList<>();
        if (path.size() < 2) {
            return lines;
        }
        List<Position> line = new ArrayList<>();
        Position before = normalized(path.get(0));
        line.add(before);
        for (int index = 1; index < path.size(); index++) {
            Position after = normalized(path.get(index));
            double step = wrap(after.longitude() - before.longitude());
            double unwrapped = before.longitude() + step;
            if (unwrapped >= 180 || unwrapped < -180) {
                double edge = unwrapped >= 180 ? 180 : -180;
                double fraction = (edge - before.longitude()) / step;
                double latitude = before.latitude() + fraction * (after.latitude() - before.latitude());
                line.add(new Position(latitude, edge));
                lines.add(line);
                line = new ArrayList<>();
                line.add(new Position(latitude, -edge));
            }
            line.add(after);
            before = after;
        }
        lines.add(line);
        return lines;
    }

    private static Position normalized(Position point) {
        return new Position(point.latitude(), wrap(point.longitude()));
    }

    private static double wrap(double longitude) {
        return longitude - 360 * Math.floor((longitude + 180) / 360);
    }
}
