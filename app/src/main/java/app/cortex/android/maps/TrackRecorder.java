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

import app.cortex.android.PowerProfile;
import app.cortex.android.R;

public final class TrackRecorder extends Service implements LocationListener {
    private static final String STOP = "app.cortex.android.maps.STOP_RECORDING";
    private static final String CHANNEL = "track_recording";
    private static final int NOTIFICATION_ID = 31;
    private static long activeTrack;
    private static int pointCount;
    private static String status = "";
    private LocationManager locations;
    private long lastFixTime;

    static long activeTrack() { return activeTrack; }
    static int pointCount() { return pointCount; }
    static String status() { return status; }

    static boolean hasPreciseLocation(Context context) {
        return context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    @SuppressLint("MissingPermission")
    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && STOP.equals(intent.getAction())) {
            stopSelf();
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
            status = "Waiting for a GPS fix…";
            PowerProfile profile = PowerProfile.load(this);
            long interval = switch (profile) {
                case PERFORMANCE -> 1_000;
                case NORMAL -> 3_000;
                case POWER_SAVING -> 10_000;
            };
            locations.requestLocationUpdates(LocationManager.GPS_PROVIDER, interval, 0, this, Looper.getMainLooper());
        } catch (SecurityException | IllegalStateException | IllegalArgumentException | SQLiteException failure) {
            status = "Cortex could not start GPS recording.";
            stopSelf();
        }
        return START_NOT_STICKY;
    }

    @Override public void onLocationChanged(Location location) {
        if (activeTrack == 0 || location.getElapsedRealtimeNanos() <= lastFixTime) {
            return;
        }
        try {
            MapStore.get(this).appendFix(activeTrack,
                new MapStore.Fix(location.getLatitude(), location.getLongitude(), location.getTime()));
            lastFixTime = location.getElapsedRealtimeNanos();
            pointCount++;
            status = "";
        } catch (SQLiteException failure) {
            status = "Recording stopped because a GPS fix could not be saved.";
            stopSelf();
        }
    }

    @Override public void onProviderDisabled(String provider) {
        status = "GPS is off. Recording is waiting for location.";
    }

    @Override public void onProviderEnabled(String provider) {
        status = "Waiting for a GPS fix…";
    }

    @Override public void onDestroy() {
        if (locations != null) {
            locations.removeUpdates(this);
        }
        long track = activeTrack;
        activeTrack = 0;
        if (track != 0 && pointCount == 0) {
            try {
                MapStore.get(this).deleteEmptyTrack(track);
            } catch (SQLiteException failure) {
                status = "Cortex could not clean up the empty recording.";
            }
        }
        if (track != 0 && status.isEmpty()) {
            status = "Track saved.";
        } else if (track != 0 && pointCount == 0 && status.startsWith("Waiting")) {
            status = "No GPS fixes were recorded.";
        }
        stopForeground(STOP_FOREGROUND_REMOVE);
        super.onDestroy();
    }

    private Notification recordingNotification() {
        getSystemService(NotificationManager.class).createNotificationChannel(
            new NotificationChannel(CHANNEL, "GPS track recording", NotificationManager.IMPORTANCE_LOW));
        int flags = PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT;
        PendingIntent open = PendingIntent.getActivity(this, 0,
            new Intent(this, MapsActivity.class).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP), flags);
        PendingIntent stop = PendingIntent.getService(this, 1,
            new Intent(this, TrackRecorder.class).setAction(STOP), flags);
        return new Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle("Cortex is recording a GPS track")
            .setContentIntent(open)
            .addAction(new Notification.Action.Builder(null, "Stop recording", stop).build())
            .setOngoing(true)
            .build();
    }
}
