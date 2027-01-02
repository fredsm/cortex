package app.cortex.android.maps;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.database.sqlite.SQLiteException;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Build;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;

import app.cortex.android.PowerProfile;
import app.cortex.android.R;

import java.util.concurrent.TimeUnit;

public final class TrackRecorder extends Service implements LocationListener {
    private static final String STOP = "app.cortex.android.maps.STOP_RECORDING";
    private static final String PAUSE = "app.cortex.android.maps.PAUSE_RECORDING";
    private static final String RESUME = "app.cortex.android.maps.RESUME_RECORDING";
    private static final String DISMISS = "app.cortex.android.maps.DISMISS_STATIONARY";
    private static final String CHANNEL = "track_recording";
    private static final int NOTIFICATION_ID = 31;
    private static volatile long activeTrack;
    private static int pointCount;
    private static TrackMetrics metrics = new TrackMetrics();
    private static String status = "";
    private static boolean paused;
    private static boolean reminding;
    private LocationManager locations;
    private long requestStarted;
    private long interval;
    private long pauseStarted;
    private long pauseStartedElapsed;
    private RecordingPolicy policy;
    private Location latest;

    static long activeTrack() { return activeTrack; }
    static int pointCount() { return pointCount; }
    static String metricsSummary() { return metrics.summary(); }
    static String status() { return status; }
    static boolean paused() { return paused; }
    static boolean reminding() { return reminding; }

    static void stop(Context context) {
        context.startService(new Intent(context, TrackRecorder.class).setAction(STOP));
    }

    static void dismissReminder(Context context) {
        context.startService(new Intent(context, TrackRecorder.class).setAction(DISMISS));
    }

    static void togglePause(Context context) {
        if (activeTrack != 0) {
            context.startService(new Intent(context, TrackRecorder.class).setAction(paused ? RESUME : PAUSE));
        }
    }

    static boolean hasPreciseLocation(Context context) {
        return context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    @SuppressLint("MissingPermission")
    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getAction();
        if (STOP.equals(action)) {
            finishRecording(false);
            return START_NOT_STICKY;
        }
        if (DISMISS.equals(action)) {
            if (activeTrack == 0) {
                stopSelf();
            } else {
                clearReminder();
            }
            return START_NOT_STICKY;
        }
        if (PAUSE.equals(action) || RESUME.equals(action)) {
            if (activeTrack == 0) {
                stopSelf();
            } else if (PAUSE.equals(action) && !paused) {
                locations.removeUpdates(this);
                paused = true;
                pauseStarted = System.currentTimeMillis();
                pauseStartedElapsed = SystemClock.elapsedRealtime();
                policy.interrupt();
                latest = null;
                clearReminder();
                status = "Recording paused.";
                showNotification();
            } else if (RESUME.equals(action) && paused) {
                resumeRecording();
            }
            return START_NOT_STICKY;
        }
        if (activeTrack != 0) {
            return START_NOT_STICKY;
        }
        locations = getSystemService(LocationManager.class);
        if (!hasPreciseLocation(this) || !locations.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
            status = "Enable precise location and GPS to record.";
            stopSelf();
            return START_NOT_STICKY;
        }
        try {
            Notification notification = recordingNotification();
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION);
            } else {
                startForeground(NOTIFICATION_ID, notification);
            }
            pointCount = 0;
            metrics = new TrackMetrics();
            policy = new RecordingPolicy();
            latest = null;
            reminding = false;
            PowerProfile profile = PowerProfile.load(this);
            int preferred = getSharedPreferences("track_logger", MODE_PRIVATE).getInt("interval", 0);
            interval = preferred > 0 ? preferred * 1_000L : switch (profile) {
                case PERFORMANCE -> 1_000;
                case NORMAL -> 5_000;
                case POWER_SAVING -> 15_000;
            };
            activeTrack = MapStore.get(this).createTrack((int) (interval / 1_000));
            subscribe();
        } catch (SecurityException | IllegalStateException | IllegalArgumentException | SQLiteException failure) {
            status = "Cortex could not start GPS recording.";
            stopSelf();
        }
        return START_NOT_STICKY;
    }

    @SuppressLint("MissingPermission")
    private void subscribe() {
        requestStarted = SystemClock.elapsedRealtimeNanos();
        locations.requestLocationUpdates(LocationManager.GPS_PROVIDER, Math.min(interval, 2_000), 0, this, Looper.getMainLooper());
        paused = false;
        status = "Waiting for a GPS fix…";
    }

    private void resumeRecording() {
        if (!hasPreciseLocation(this) || !locations.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
            status = "Enable precise location and GPS to resume.";
            return;
        }
        try {
            policy.interrupt();
            subscribe();
            savePause();
            showNotification();
        } catch (SecurityException | IllegalArgumentException failure) {
            status = "Cortex could not resume GPS recording.";
        }
    }

    @Override public void onLocationChanged(Location location) {
        long elapsed = location.getElapsedRealtimeNanos();
        if (activeTrack == 0 || paused || elapsed < requestStarted
            || SystemClock.elapsedRealtimeNanos() - elapsed >= TimeUnit.MILLISECONDS.toNanos(RecordingPolicy.FIX_GAP)
            || !location.hasAccuracy() || location.getAccuracy() > 50
            || latest != null && elapsed <= latest.getElapsedRealtimeNanos()) {
            return;
        }
        long millis = TimeUnit.NANOSECONDS.toMillis(elapsed);
        latest = location;
        RecordingPolicy.Decision decision = policy.observe(position(location), millis, interval);
        if (decision.segment() && reminding) {
            clearReminder();
        }
        if (decision.store() && !store(location, decision.segment())) {
            return;
        }
        status = "";
        if (decision.stop()) {
            finishRecording(true);
        } else if (decision.reminder()) {
            reminding = true;
            showReminder();
        } else if (reminding && policy.reminderReset()) {
            clearReminder();
        }
    }

    private static GuidanceGeometry.Position position(Location location) {
        return new GuidanceGeometry.Position(location.getLatitude(), location.getLongitude());
    }

    private boolean store(Location location, boolean segment) {
        long elapsed = TimeUnit.NANOSECONDS.toMillis(location.getElapsedRealtimeNanos());
        try {
            MapStore.Fix fix = new MapStore.Fix(location.getLatitude(), location.getLongitude(), location.getTime(),
                elapsed, segment, location.hasAccuracy() ? location.getAccuracy() : null,
                location.hasAltitude() ? location.getAltitude() : null, location.hasSpeed() ? location.getSpeed() : null);
            MapStore.get(this).appendFix(activeTrack, fix);
            metrics.append(fix);
            policy.stored(position(location), elapsed);
            pointCount++;
            return true;
        } catch (SQLiteException failure) {
            status = "Recording stopped because a GPS fix could not be saved.";
            stopSelf();
            return false;
        }
    }

    private void finishRecording(boolean automatic) {
        if (activeTrack != 0 && !paused && latest != null) {
            long nanos = latest.getElapsedRealtimeNanos();
            if (SystemClock.elapsedRealtimeNanos() - nanos < TimeUnit.MILLISECONDS.toNanos(RecordingPolicy.FIX_GAP)
                && policy.pending(TimeUnit.NANOSECONDS.toMillis(nanos))
                && !store(latest, policy.segmentPending())) {
                return;
            }
        }
        if (automatic) {
            status = "Track saved after one hour stationary.";
        }
        stopSelf();
    }

    private void savePause() {
        long end = System.currentTimeMillis();
        long elapsed = SystemClock.elapsedRealtime() - pauseStartedElapsed;
        if (activeTrack != 0 && pointCount > 0 && pauseStarted > 0 && end / 1_000 > pauseStarted / 1_000
            && Math.abs(end - pauseStarted - elapsed) <= 2_000) {
            try {
                MapStore.get(this).appendPause(activeTrack, new NativeTrack.Pause(pointCount, pauseStarted, end));
            } catch (SQLiteException failure) {
                android.util.Log.w("CortexTracks", "Could not save track pause", failure);
            }
        }
        pauseStarted = 0;
    }

    @Override public void onProviderDisabled(String provider) {
        if (!paused) {
            policy.interrupt();
            latest = null;
            clearReminder();
            status = "GPS is off. Recording is waiting for location.";
        }
    }

    @Override public void onProviderEnabled(String provider) {
        if (!paused) {
            status = "Waiting for a GPS fix…";
        }
    }

    @Override public void onDestroy() {
        if (locations != null) {
            locations.removeUpdates(this);
        }
        long track = activeTrack;
        activeTrack = 0;
        if (track != 0 && pointCount > 0) {
            TrackArchive.save(this, track);
        }
        clearReminder();
        boolean wasPaused = paused;
        paused = false;
        if (track != 0 && pointCount == 0) {
            try {
                MapStore.get(this).deleteEmptyTrack(track);
            } catch (SQLiteException failure) {
                status = "Cortex could not clean up the empty recording.";
            }
        }
        if (track != 0 && pointCount > 0 && (wasPaused || status.isEmpty() || status.startsWith("Waiting") || status.startsWith("GPS is off"))) {
            status = "Track saved.";
        } else if (track != 0 && pointCount == 0 && (wasPaused || status.startsWith("Waiting"))) {
            status = "No GPS fixes were recorded.";
        }
        stopForeground(STOP_FOREGROUND_REMOVE);
        super.onDestroy();
    }

    private void clearReminder() {
        reminding = false;
        getSystemService(NotificationManager.class).cancel(NOTIFICATION_ID + 1);
    }

    private void showReminder() {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            return;
        }
        NotificationManager manager = getSystemService(NotificationManager.class);
        String channel = "track_stationary";
        manager.createNotificationChannel(new NotificationChannel(channel, "Track recording reminders", NotificationManager.IMPORTANCE_LOW));
        int flags = PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT;
        PendingIntent pause = PendingIntent.getService(this, 2, new Intent(this, TrackRecorder.class).setAction(PAUSE), flags);
        PendingIntent stop = PendingIntent.getService(this, 1, new Intent(this, TrackRecorder.class).setAction(STOP), flags);
        PendingIntent dismiss = PendingIntent.getService(this, 4, new Intent(this, TrackRecorder.class).setAction(DISMISS), flags);
        manager.notify(NOTIFICATION_ID + 1, new Notification.Builder(this, channel)
            .setSmallIcon(R.drawable.ic_launcher).setContentTitle("Stationary for 15 minutes")
            .setContentText("Pause, stop, or continue this track.").setVisibility(Notification.VISIBILITY_PRIVATE)
            .setDeleteIntent(dismiss)
            .addAction(new Notification.Action.Builder(null, "Pause", pause).build())
            .addAction(new Notification.Action.Builder(null, "Stop", stop).build())
            .addAction(new Notification.Action.Builder(null, "Continue", dismiss).build()).build());
    }

    private void showNotification() {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            return;
        }
        getSystemService(NotificationManager.class).notify(NOTIFICATION_ID, recordingNotification());
    }

    private Notification recordingNotification() {
        getSystemService(NotificationManager.class).createNotificationChannel(
            new NotificationChannel(CHANNEL, "GPS track recording", NotificationManager.IMPORTANCE_LOW));
        int flags = PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT;
        PendingIntent open = PendingIntent.getActivity(this, 0,
            new Intent(this, MapsActivity.class).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP), flags);
        PendingIntent stop = PendingIntent.getService(this, 1,
            new Intent(this, TrackRecorder.class).setAction(STOP), flags);
        PendingIntent toggle = PendingIntent.getService(this, paused ? 3 : 2,
            new Intent(this, TrackRecorder.class).setAction(paused ? RESUME : PAUSE), flags);
        return new Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle(paused ? "Cortex GPS recording paused" : "Cortex is recording a GPS track")
            .setContentIntent(open)
            .addAction(new Notification.Action.Builder(null, paused ? "Resume" : "Pause", toggle).build())
            .addAction(new Notification.Action.Builder(null, "Stop recording", stop).build())
            .setOngoing(true)
            .build();
    }
}
