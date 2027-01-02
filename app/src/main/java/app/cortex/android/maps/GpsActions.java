package app.cortex.android.maps;

import android.app.Activity;
import android.content.Intent;
import android.widget.Toast;

import app.cortex.android.ActionRegistry;

public final class GpsActions {
    private GpsActions() {}

    public static void register(ActionRegistry registry) {
        registry.register("maps", "gps.track.start", "Start track logger", "Begin a GPS recording", true, GpsActions::startLogger);
        registry.register("maps", "gps.track.stop", "Stop track logger", "Finish and save the active recording", true, GpsActions::stopLogger);
        registry.register("maps", "gps.track.history", "Track history", "Open saved GPS tracks", true, GpsActions::trackHistory);
        registry.register("maps", "gps.car.save", "Save car location", "Use a fresh GPS fix for your parking pin", true, GpsActions::saveCar);
        registry.register("maps", "gps.car.find", "Find car", "Get distance and bearing to your parking pin", true, GpsActions::findCar);
        registry.register("maps", "gps.waypoint.save", "Save waypoint", "Name a waypoint and choose its group", true, GpsActions::saveWaypoint);
        registry.register("maps", "gps.place.save", "Save current location", "Add a saved place at your GPS position", true, GpsActions::saveLocation);
    }

    private static void startLogger(Activity activity) {
        if (TrackRecorder.activeTrack() == 0) {
            openLogger(activity, TrackLoggerActivity.START);
        } else {
            message(activity, TrackRecorder.paused() ? "Track logger is already running and paused."
                : "Track logger is already recording.");
        }
    }

    private static void stopLogger(Activity activity) {
        if (TrackRecorder.activeTrack() == 0) {
            message(activity, "No GPS track is recording.");
        } else {
            TrackRecorder.stop(activity);
            message(activity, "Stopping track logger…");
        }
    }

    private static void trackHistory(Activity activity) {
        openLogger(activity, TrackLoggerActivity.HISTORY);
    }

    private static void saveCar(Activity activity) {
        capture(activity, GpsToolsActivity.Session.SAVE);
    }

    private static void findCar(Activity activity) {
        capture(activity, GpsToolsActivity.Session.FIND);
    }

    private static void saveWaypoint(Activity activity) {
        capture(activity, GpsToolsActivity.Session.WAYPOINT);
    }

    private static void saveLocation(Activity activity) {
        capture(activity, GpsToolsActivity.Session.PLACE);
    }

    private static void openLogger(Activity activity, String action) {
        activity.startActivity(new Intent(activity, TrackLoggerActivity.class).setAction(action));
    }

    private static void capture(Activity activity, GpsToolsActivity.Session session) {
        activity.startActivity(new Intent(activity, GpsToolsActivity.class).putExtra(GpsToolsActivity.SHORTCUT, session.name()));
    }

    private static void message(Activity activity, String message) {
        Toast.makeText(activity, message, Toast.LENGTH_SHORT).show();
    }
}
