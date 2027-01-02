package app.cortex.android;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;

import app.cortex.android.maps.GpsActions;

import org.json.JSONArray;
import org.json.JSONException;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

public final class ActionRegistry {
    record Action(String id, String feature, String title, String detail, boolean selectedByDefault, Consumer<Activity> run) {}

    private static final String LEGACY_SELECTION = "selected";
    private static final String ORDERED_SELECTION = "ordered_selection";

    private final Map<String, Action> actions = new LinkedHashMap<>();

    ActionRegistry() {
        GpsActions.register(this);
    }

    public void register(String feature, String id, String title, String detail, boolean selectedByDefault,
                         Consumer<Activity> run) {
        Action action = new Action(id, feature, title, detail, selectedByDefault, run);
        if (actions.putIfAbsent(id, action) != null) {
            throw new IllegalArgumentException("Action already registered: " + id);
        }
    }

    List<Action> all() {
        return new ArrayList<>(actions.values());
    }

    List<Action> visible(List<String> selection) {
        List<Action> visible = new ArrayList<>();
        for (String id : selection) {
            Action action = actions.get(id);
            if (action != null) {
                visible.add(action);
            }
        }
        return visible;
    }

    List<String> selected(Context context) {
        SharedPreferences preferences = preferences(context);
        String ordered = preferences.getString(ORDERED_SELECTION, null);
        if (ordered != null) {
            try {
                JSONArray entries = new JSONArray(ordered);
                Set<String> ids = new LinkedHashSet<>();
                for (int index = 0; index < entries.length(); index++) {
                    ids.add(entries.getString(index));
                }
                return new ArrayList<>(ids);
            } catch (JSONException unreadable) {
                // Use the legacy selection if the ordered list cannot be read.
            }
        }

        Set<String> legacy = preferences.getStringSet(LEGACY_SELECTION, null);
        List<String> selected = new ArrayList<>();
        for (Action action : actions.values()) {
            if (legacy == null ? action.selectedByDefault() : legacy.contains(action.id())) {
                selected.add(action.id());
            }
        }
        if (legacy != null) {
            // Preserve choices for entries whose owning feature is temporarily unavailable.
            for (String id : legacy) {
                if (!actions.containsKey(id)) {
                    selected.add(id);
                }
            }
        }
        return selected;
    }

    void save(Context context, List<String> selected) {
        LinkedHashSet<String> ids = new LinkedHashSet<>(selected);
        preferences(context).edit().putString(ORDERED_SELECTION, new JSONArray(ids).toString())
            .putStringSet(LEGACY_SELECTION, ids).apply();
    }

    private static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences("actions", Context.MODE_PRIVATE);
    }
}
