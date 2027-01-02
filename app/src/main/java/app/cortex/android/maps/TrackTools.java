package app.cortex.android.maps;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ComponentName;
import android.content.Context;
import android.content.pm.PackageManager;
import android.location.LocationManager;
import android.os.Build;
import android.widget.Toast;

import java.util.List;
import java.util.function.LongConsumer;

final class TrackTools {
    private static final int[] INTERVALS = {0, 1, 5, 15, 30};

    private TrackTools() {}

    static boolean canStart(Activity activity, int locationRequest, int notificationRequest) {
        if (!TrackRecorder.hasPreciseLocation(activity)) {
            activity.requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION}, locationRequest);
            return false;
        }
        if (!activity.getSystemService(LocationManager.class).isProviderEnabled(LocationManager.GPS_PROVIDER)) {
            Toast.makeText(activity, "Turn on device location to record a GPS track.", Toast.LENGTH_LONG).show();
            return false;
        }
        String key = new ComponentName(activity, MapsActivity.class).getShortClassName();
        var preferences = activity.getSharedPreferences(key.startsWith(".") ? key.substring(1) : key, Context.MODE_PRIVATE);
        if (Build.VERSION.SDK_INT >= 33
            && activity.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            && !preferences.getBoolean("asked_notifications", false)) {
            preferences.edit().putBoolean("asked_notifications", true).apply();
            activity.requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, notificationRequest);
            return false;
        }
        return true;
    }

    static void history(Activity activity, MapStore store, LongConsumer onSelection) {
        List<MapStore.Track> tracks = store.tracks();
        tracks.removeIf(track -> track.id() == TrackRecorder.activeTrack());
        if (tracks.isEmpty()) {
            Toast.makeText(activity, "No tracks saved yet.", Toast.LENGTH_SHORT).show();
            return;
        }
        String[] options = tracks.stream().map(track -> track.title() + " · " + track.points() + " fixes")
            .toArray(String[]::new);
        new AlertDialog.Builder(activity).setTitle("Recorded tracks")
            .setItems(options, (dialog, index) -> onSelection.accept(tracks.get(index).id()))
            .setNegativeButton("Close", null).show();
    }

    static String intervalLabel(Context context) {
        int seconds = context.getSharedPreferences("track_logger", Context.MODE_PRIVATE).getInt("interval", 0);
        return seconds == 0 ? "Interval · Power profile" : "Interval · " + seconds + " s";
    }

    static void chooseInterval(Activity activity, Runnable onChange) {
        var preferences = activity.getSharedPreferences("track_logger", Context.MODE_PRIVATE);
        int current = preferences.getInt("interval", 0);
        int selected = 0;
        for (int i = 0; i < INTERVALS.length; i++) {
            if (INTERVALS[i] == current) {
                selected = i;
            }
        }
        new AlertDialog.Builder(activity).setTitle("Interval for new recordings")
            .setSingleChoiceItems(new String[]{"Follow power profile", "1 second", "5 seconds", "15 seconds", "30 seconds"},
                selected, (dialog, item) -> {
                    preferences.edit().putInt("interval", INTERVALS[item]).apply();
                    dialog.dismiss();
                    onChange.run();
                }).setNegativeButton("Close", null).show();
    }

    static AlertDialog stationaryPrompt(Activity activity) {
        return new AlertDialog.Builder(activity).setTitle("Stationary for 15 minutes")
            .setMessage("Pause or stop recording, or keep recording. Cortex stops after one hour without movement.")
            .setPositiveButton("Keep recording", (dialog, which) -> TrackRecorder.dismissReminder(activity))
            .setNeutralButton("Pause", (dialog, which) -> TrackRecorder.togglePause(activity))
            .setNegativeButton("Stop", (dialog, which) -> TrackRecorder.stop(activity))
            .setOnCancelListener(dialog -> TrackRecorder.dismissReminder(activity)).show();
    }
}
