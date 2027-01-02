package app.cortex.android.maps;

import java.util.Locale;

final class TrackMetrics {
    private MapStore.Fix previous;
    private double meters;
    private long millis;
    private int points;

    void append(MapStore.Fix fix) {
        if (previous != null && !fix.segmentStart()) {
            long elapsed = TrackTimeline.elapsedBetween(previous, fix);
            if (!TrackTimeline.recordingGap(fix, elapsed)) {
                meters += TrackTimeline.distance(previous, fix);
                millis += Math.min(elapsed, Long.MAX_VALUE - millis);
            }
        }
        previous = fix;
        points++;
    }

    String summary() {
        if (points == 0) {
            return "";
        }
        Locale locale = Locale.getDefault();
        String distance = meters < 1_000 ? String.format(locale, "%.0f m", meters)
            : String.format(locale, "%.2f km", meters / 1_000);
        String speed = millis == 0 ? "—" : String.format(locale, "%.1f km/h", meters * 3_600 / millis);
        return "Distance " + distance + " · Avg speed " + speed;
    }
}
