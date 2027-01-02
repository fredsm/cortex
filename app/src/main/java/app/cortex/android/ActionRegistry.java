package app.cortex.android;

import android.app.Activity;
import android.content.Context;

import app.cortex.android.maps.GpsActions;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

final class ActionRegistry {
    record Action(String id, String title, String detail, GlyphView.Glyph glyph, Consumer<Activity> run) {}

    private static final List<Action> ACTIONS = List.of(
        new Action("gps.track.start", "Start track logger", "Begin a GPS recording", GlyphView.Glyph.MAP, GpsActions::startLogger),
        new Action("gps.track.stop", "Stop track logger", "Finish and save the active recording", GlyphView.Glyph.MAP, GpsActions::stopLogger),
        new Action("gps.track.history", "Track history", "Open saved GPS tracks", GlyphView.Glyph.MAP, GpsActions::trackHistory),
        new Action("gps.car.save", "Save car location", "Use a fresh GPS fix for your parking pin", GlyphView.Glyph.MAP, GpsActions::saveCar),
        new Action("gps.car.find", "Find car", "Get distance and bearing to your parking pin", GlyphView.Glyph.MAP, GpsActions::findCar),
        new Action("gps.waypoint.save", "Save waypoint", "Name a waypoint and choose its group", GlyphView.Glyph.MAP, GpsActions::saveWaypoint),
        new Action("gps.place.save", "Save current location", "Add a saved place at your GPS position", GlyphView.Glyph.MAP, GpsActions::saveLocation)
    );

    static List<Action> all() {
        return ACTIONS;
    }

    static Set<String> selected(Context context) {
        Set<String> saved = context.getSharedPreferences("actions", Context.MODE_PRIVATE).getStringSet("selected", null);
        if (saved != null) {
            return saved;
        }
        Set<String> defaults = new HashSet<>();
        for (Action action : ACTIONS) {
            defaults.add(action.id());
        }
        return defaults;
    }

    static void save(Context context, Set<String> selected) {
        context.getSharedPreferences("actions", Context.MODE_PRIVATE).edit()
            .putStringSet("selected", new HashSet<>(selected)).apply();
    }
}
