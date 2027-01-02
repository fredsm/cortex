package app.cortex.android.maps;

import android.app.Activity;
import android.content.Intent;
import android.widget.Toast;

public final class GpsActions {
    private GpsActions() {}

    public static void startLogger(Activity activity) {
        if (TrackRecorder.activeTrack() == 0) {
            openMaps(activity, MapsActivity.START_TRACK);
        } else {
            message(activity, TrackRecorder.paused() ? "Track logger is already running and paused."
                : "Track logger is already recording.");
        }
    }

    public static void stopLogger(Activity activity) {
        if (TrackRecorder.activeTrack() == 0) {
            message(activity, "No GPS track is recording.");
        } else {
            TrackRecorder.stop(activity);
            message(activity, "Stopping track logger…");
        }
    }

    public static void trackHistory(Activity activity) {
        openMaps(activity, MapsActivity.TRACK_HISTORY);
    }

    public static void saveCar(Activity activity) {
        capture(activity, GpsToolsActivity.Session.SAVE);
    }

    public static void findCar(Activity activity) {
        capture(activity, GpsToolsActivity.Session.FIND);
    }

    public static void saveWaypoint(Activity activity) {
        capture(activity, GpsToolsActivity.Session.WAYPOINT);
    }

    public static void saveLocation(Activity activity) {
        capture(activity, GpsToolsActivity.Session.PLACE);
    }

    private static void openMaps(Activity activity, String action) {
        activity.startActivity(new Intent(activity, MapsActivity.class).setAction(action));
    }

    private static void capture(Activity activity, GpsToolsActivity.Session session) {
        activity.startActivity(new Intent(activity, GpsToolsActivity.class).putExtra(GpsToolsActivity.SHORTCUT, session.name()));
    }

    private static void message(Activity activity, String message) {
        Toast.makeText(activity, message, Toast.LENGTH_SHORT).show();
    }
}
