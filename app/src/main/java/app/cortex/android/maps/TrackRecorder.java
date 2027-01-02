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
    private static final String CHANNEL = "track_recording";
    private static final int NOTIFICATION_ID = 31;
    private static volatile long activeTrack;
    private static int pointCount;
    private static String status = "";
    private static boolean paused;
    private LocationManager locations;
    private long lastFixTime;
    private long requestStarted;
    private long interval;
    private boolean newSegment;

    static long activeTrack() { return activeTrack; }
    static int pointCount() { return pointCount; }
    static String status() { return status; }
    static boolean paused() { return paused; }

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
            stopSelf();
            return START_NOT_STICKY;
        }
        if (PAUSE.equals(action) || RESUME.equals(action)) {
            if (activeTrack == 0) {
                stopSelf();
            } else if (PAUSE.equals(action) && !paused) {
                locations.removeUpdates(this);
                paused = true;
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
            activeTrack = MapStore.get(this).createTrack();
            pointCount = 0;
            lastFixTime = 0;
            newSegment = true;
            PowerProfile profile = PowerProfile.load(this);
            interval = switch (profile) {
                case PERFORMANCE -> 1_000;
                case NORMAL -> 3_000;
                case POWER_SAVING -> 10_000;
            };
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
        locations.requestLocationUpdates(LocationManager.GPS_PROVIDER, interval, 0, this, Looper.getMainLooper());
        paused = false;
        status = "Waiting for a GPS fix…";
    }

    private void resumeRecording() {
        if (!hasPreciseLocation(this) || !locations.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
            status = "Enable precise location and GPS to resume.";
            return;
        }
        try {
            newSegment = true;
            subscribe();
            showNotification();
        } catch (SecurityException | IllegalArgumentException failure) {
            status = "Cortex could not resume GPS recording.";
        }
    }

    @Override public void onLocationChanged(Location location) {
        long elapsed = location.getElapsedRealtimeNanos();
        if (activeTrack == 0 || paused || elapsed <= lastFixTime || elapsed < requestStarted) {
            return;
        }
        try {
            boolean gap = lastFixTime != 0 && elapsed - lastFixTime >= TimeUnit.MILLISECONDS.toNanos(TrackTimeline.GAP_MILLIS);
            MapStore.get(this).appendFix(activeTrack,
                new MapStore.Fix(location.getLatitude(), location.getLongitude(), location.getTime(),
                    TimeUnit.NANOSECONDS.toMillis(elapsed), newSegment || gap,
                    location.hasAccuracy() ? location.getAccuracy() : null,
                    location.hasAltitude() ? location.getAltitude() : null,
                    location.hasSpeed() ? location.getSpeed() : null));
            lastFixTime = elapsed;
            newSegment = false;
            pointCount++;
            status = "";
        } catch (SQLiteException failure) {
            status = "Recording stopped because a GPS fix could not be saved.";
            stopSelf();
        }
    }

    @Override public void onProviderDisabled(String provider) {
        if (!paused) {
            newSegment = true;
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
