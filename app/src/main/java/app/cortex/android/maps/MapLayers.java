package app.cortex.android.maps;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

final class MapLayers {
    enum Layer {
        LIVE_TRACK("Live track", true), SAVED_TRACKS("Saved tracks", true),
        WAYPOINTS("Waypoints", true), PLACES("Saved places", true),
        CAR("Current car pin", true), CAR_HISTORY("Car pin history", false),
        GPS("Live GPS position", true), LAST_GPS("Last known GPS position", false),
        LIVE_WAYPOINTS("Live waypoints", true);

        final String label;
        final boolean initial;

        Layer(String label, boolean initial) {
            this.label = label;
            this.initial = initial;
        }
    }

    enum Vector {
        WATER("Water"), LAND("Land & parks"), BUILDINGS("Buildings"), BOUNDARIES("Boundaries"),
        ROADS("Roads & rail"), STREET_NAMES("Street names"), PLACES("Place labels"),
        TRAILS("Trails"), POI("Points of interest");

        final String label;

        Vector(String label) {
            this.label = label;
        }
    }

    private final SharedPreferences settings;

    MapLayers(Context context) {
        settings = context.getSharedPreferences("map_layers", Context.MODE_PRIVATE);
    }

    boolean visible(Layer layer) {
        return settings.getBoolean(layer.name(), layer.initial);
    }

    void setVisible(Layer layer, boolean visible) {
        settings.edit().putBoolean(layer.name(), visible).apply();
    }

    boolean[] visibility() {
        Layer[] layers = Layer.values();
        boolean[] selected = new boolean[layers.length];
        for (int index = 0; index < layers.length; index++) {
            selected[index] = visible(layers[index]);
        }
        return selected;
    }

    void visibility(boolean[] selected) {
        var edit = settings.edit();
        Layer[] layers = Layer.values();
        for (int index = 0; index < layers.length; index++) {
            edit.putBoolean(layers[index].name(), selected[index]);
        }
        edit.apply();
    }

    boolean vector(Vector group) {
        return settings.getBoolean("vector." + group.name(), true);
    }

    void vector(boolean[] selected) {
        var edit = settings.edit();
        Vector[] groups = Vector.values();
        for (int index = 0; index < groups.length; index++) {
            edit.putBoolean("vector." + groups[index].name(), selected[index]);
        }
        edit.apply();
    }

    boolean includes(String selection, long id) {
        Set<String> selected = settings.getStringSet(selection, null);
        return selected == null || selected.contains(Long.toString(id));
    }

    void selection(String selection, List<Long> ids, boolean[] selected) {
        Set<String> included = new HashSet<>();
        for (int index = 0; index < selected.length; index++) {
            if (selected[index]) {
                included.add(Long.toString(ids.get(index)));
            }
        }
        var edit = settings.edit();
        // An explicit all-items mode also shows newly recorded tracks or newly added groups.
        if (included.size() == ids.size()) {
            edit.remove(selection);
        } else {
            edit.putStringSet(selection, included);
        }
        edit.apply();
    }
}
