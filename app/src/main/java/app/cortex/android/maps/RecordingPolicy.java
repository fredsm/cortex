package app.cortex.android.maps;

final class RecordingPolicy {
    static final long FIX_GAP = 15_000;
    private static final long REMINDER_AFTER = 15 * 60_000;
    private static final long STOP_AFTER = 60 * 60_000;
    private static final double FILTER_METERS = 3;
    private static final double AUTO_STOP_METERS = 10;

    record Decision(boolean store, boolean segment, boolean reminder, boolean stop) {}

    private GuidanceGeometry.Position lastPoint;
    private long lastObserved = -1;
    private long lastStored = -1;
    private long nextSample;
    private boolean segment = true;
    private GuidanceGeometry.Position reminderAnchor;
    private GuidanceGeometry.Position stopAnchor;
    private long reminderStart;
    private long stopStart;
    private boolean reminderShown;

    void interrupt() {
        lastObserved = -1;
        segment = true;
        reminderAnchor = null;
        stopAnchor = null;
        reminderShown = false;
    }

    Decision observe(GuidanceGeometry.Position point, long elapsed, long interval) {
        if (lastObserved >= elapsed) {
            return new Decision(false, false, false, false);
        }
        if (lastObserved >= 0 && elapsed - lastObserved >= FIX_GAP) {
            interrupt();
        }
        lastObserved = elapsed;
        if (reminderAnchor == null || GuidanceGeometry.distance(reminderAnchor, point) >= FILTER_METERS) {
            reminderAnchor = point;
            reminderStart = elapsed;
            reminderShown = false;
        }
        if (stopAnchor == null || GuidanceGeometry.distance(stopAnchor, point) >= AUTO_STOP_METERS) {
            stopAnchor = point;
            stopStart = elapsed;
        }
        boolean stop = elapsed - stopStart >= STOP_AFTER;
        boolean reminder = !stop && !reminderShown && elapsed - reminderStart >= REMINDER_AFTER;
        reminderShown |= reminder;
        boolean sample = segment || elapsed >= nextSample;
        if (sample) {
            nextSample = elapsed + interval;
        }
        boolean store = sample && (segment || lastPoint == null || GuidanceGeometry.distance(lastPoint, point) >= FILTER_METERS);
        return new Decision(store, segment, reminder, stop);
    }

    void stored(GuidanceGeometry.Position point, long elapsed) {
        lastPoint = point;
        lastStored = elapsed;
        segment = false;
    }

    boolean pending(long time) { return lastObserved == time && time != lastStored; }
    boolean segmentPending() { return segment; }
    boolean reminderReset() { return !reminderShown; }
}
