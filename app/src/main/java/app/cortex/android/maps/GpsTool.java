package app.cortex.android.maps;

import android.app.Activity;
import android.content.Intent;

public enum GpsTool {
    MAPS("Maps", "Explore offline maps and navigate"),
    TRACK_LOGGER("Track Logger", "Record a GPS track or open its history"),
    WAYPOINTS("Waypoints", "Save positions and manage waypoint groups"),
    SAVED_PLACES("Saved Places", "Find favorite places and locations"),
    CAR_FINDER("Car Finder", "Save parking and find your car"),
    LIVE_GPS("Live GPS", "View GPS fix, accuracy and satellites");

    public final String title;
    public final String description;

    GpsTool(String title, String description) {
        this.title = title;
        this.description = description;
    }

    public void open(Activity activity) {
        Intent intent = switch (this) {
            case MAPS -> new Intent(activity, MapsActivity.class);
            case TRACK_LOGGER -> new Intent(activity, TrackLoggerActivity.class);
            case WAYPOINTS -> new Intent(activity, CollectionsActivity.class);
            case SAVED_PLACES -> new Intent(activity, CollectionsActivity.class)
                .putExtra(CollectionsActivity.SAVED_PLACES, true);
            case CAR_FINDER -> new Intent(activity, GpsToolsActivity.class).putExtra(GpsToolsActivity.CAR_MODE, true);
            case LIVE_GPS -> new Intent(activity, GpsToolsActivity.class);
        };
        activity.startActivity(intent);
    }
}
