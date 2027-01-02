package app.cortex.android.maps;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.database.sqlite.SQLiteConstraintException;
import android.database.sqlite.SQLiteException;
import android.os.Bundle;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextWatcher;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;

import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public final class CollectionsActivity extends Activity {
    static final String SAVED_PLACES = "saved_places";
    static final String ADD_PLACE = "add_place";
    static final String MAP_GROUP = "map_group";
    static final String LATITUDE = "latitude";
    static final String LONGITUDE = "longitude";
    static final String GPS_ALTITUDE = "gps_altitude";
    static final String GPS_ACCURACY = "gps_accuracy";
    static final String GUIDE_PLACE = "guide_place";
    private static final int NAME_LENGTH = 120;

    private MapStore store;
    private ListView list;
    private TextView empty;
    private Button groupButton;
    private EditText search;
    private CheckBox favorites;
    private long currentGroup;
    private boolean placesMode;

    static Intent newPlace(Activity activity, double latitude, double longitude, android.location.Location fix) {
        Intent place = new Intent(activity, CollectionsActivity.class).putExtra(SAVED_PLACES, true)
            .putExtra(ADD_PLACE, true).putExtra(LATITUDE, latitude).putExtra(LONGITUDE, longitude);
        if (fix != null) {
            if (fix.hasAccuracy()) {
                place.putExtra(GPS_ACCURACY, fix.getAccuracy());
            }
            if (fix.hasAltitude()) {
                place.putExtra(GPS_ALTITUDE, fix.getAltitude());
            }
        }
        return place;
    }

    static AlertDialog saveWaypointDialog(Activity activity, MapStore store, double latitude, double longitude,
                                         long time, Double altitude, long selectedGroup, java.util.function.LongConsumer onSaved) {
        EditText name = new EditText(activity);
        name.setSingleLine(true);
        name.setHint("Waypoint name");
        name.setFilters(new InputFilter[]{new InputFilter.LengthFilter(NAME_LENGTH)});
        LinearLayout fields = new LinearLayout(activity);
        fields.setOrientation(LinearLayout.VERTICAL);
        fields.setPadding(dp(activity, 18), 0, dp(activity, 18), 0);
        fields.addView(name);
        fields.addView(label(activity, "Waypoint group", 14));
        List<MapStore.Group> groups = store.groups();
        var picker = groupPicker(activity, groups, selectedGroup == 0 ? MapStore.DEFAULT_GROUP : selectedGroup);
        fields.addView(picker);
        return new AlertDialog.Builder(activity).setTitle("Save waypoint").setView(fields)
            .setNegativeButton("Cancel", null).setPositiveButton("Save", (dialog, which) -> {
                String value = value(name);
                long group = groups.get(picker.getSelectedItemPosition()).id();
                try {
                    store.saveWaypoint(new MapStore.Waypoint(0, group, value.isEmpty() ? "Waypoint" : value,
                        latitude, longitude, time, altitude, ""));
                    onSaved.accept(group);
                } catch (SQLiteException error) {
                    android.widget.Toast.makeText(activity, "Cortex could not save this waypoint.",
                        android.widget.Toast.LENGTH_LONG).show();
                }
            }).show();
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        store = MapStore.get(this);
        placesMode = getIntent().getBooleanExtra(SAVED_PLACES, false);
        currentGroup = state == null ? getIntent().getLongExtra(MAP_GROUP, 0) : state.getLong(MAP_GROUP);
        LinearLayout content = page(this, placesMode ? "Saved places" : "Waypoints");
        if (placesMode) {
            search = field("Search places", state == null ? "" : state.getString("search", ""), NAME_LENGTH);
            content.addView(search);
            favorites = new CheckBox(this);
            favorites.setText("Favorites only");
            favorites.setChecked(state != null && state.getBoolean("favorites"));
            favorites.setOnCheckedChangeListener((button, value) -> refresh());
            content.addView(favorites);
            button(content, "Add place", () -> editPlace(null));
        } else {
            groupButton = button(content, "All groups", this::chooseGroup);
            styleToolButton(groupButton, 0xFF214863);
        }
        empty = label(this, "", 15);
        content.addView(empty);
        list = new ListView(this);
        content.addView(list, new LinearLayout.LayoutParams(-1, 0, 1));
        if (!placesMode) {
            LinearLayout pointActions = new LinearLayout(this);
            content.addView(pointActions);
            rowButton(pointActions, "Save current", () -> startActivity(new Intent(this, GpsToolsActivity.class)
                .putExtra(GpsToolsActivity.SHORTCUT, GpsToolsActivity.Session.WAYPOINT.name())
                .putExtra(MAP_GROUP, currentGroup)));
            rowButton(pointActions, "Show group on map", () -> showOnMap(null, null, currentGroup));
            LinearLayout groupActions = new LinearLayout(this);
            content.addView(groupActions);
            rowButton(groupActions, "New group", () -> editGroup(0, ""));
            rowButton(groupActions, "Manage groups", this::manageGroups);
            LinearLayout sessions = new LinearLayout(this);
            content.addView(sessions);
            rowButton(sessions, "Live waypoints", () -> WaypointSessions.manage(this, store, currentGroup, this::refresh));
            rowButton(sessions, "Session history", () -> WaypointSessions.history(this, store));
        }
        if (search != null) {
            search.addTextChangedListener(new TextWatcher() {
                @Override public void beforeTextChanged(CharSequence text, int start, int count, int after) {}
                @Override public void onTextChanged(CharSequence text, int start, int before, int count) { refresh(); }
                @Override public void afterTextChanged(Editable text) {}
            });
        }
        refresh();
        if (placesMode && state == null && getIntent().getBooleanExtra(ADD_PLACE, false)) {
            editPlace(null);
        }
    }

    @Override protected void onResume() {
        super.onResume();
        refresh();
    }

    private void refresh() {
        if (list == null) {
            return;
        }
        List<String> names = new ArrayList<>();
        if (placesMode) {
            List<MapStore.Place> places = store.places(favorites.isChecked(), value(search));
            for (MapStore.Place place : places) {
                names.add((place.favorite() ? "★ " : "") + place.name()
                    + (place.category().isEmpty() ? "" : " · " + place.category()));
            }
            list.setOnItemClickListener((parent, view, index, id) -> placeDetails(places.get(index)));
            empty.setText(places.isEmpty() ? "No saved places match this view." : "");
            empty.setVisibility(places.isEmpty() ? TextView.VISIBLE : TextView.GONE);
        } else {
            List<MapStore.Group> groups = store.groups();
            if (currentGroup != 0 && groups.stream().noneMatch(group -> group.id() == currentGroup)) {
                currentGroup = 0;
            }
            groupButton.setText(currentGroup == 0 ? "All groups" : groupName(groups, currentGroup));
            List<MapStore.Waypoint> waypoints = store.waypoints(currentGroup);
            for (MapStore.Waypoint waypoint : waypoints) {
                names.add(waypoint.name() + (currentGroup == 0 ? " · " + groupName(groups, waypoint.group()) : ""));
            }
            list.setOnItemClickListener((parent, view, index, id) -> waypointDetails(waypoints.get(index)));
            empty.setText(waypoints.isEmpty() ? "Save a pin on the map or import a GPX waypoint file." : "");
            empty.setVisibility(waypoints.isEmpty() ? TextView.VISIBLE : TextView.GONE);
        }
        list.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_list_item_1, names));
    }

    private void chooseGroup() {
        List<MapStore.Group> groups = store.groups();
        List<String> names = new ArrayList<>();
        names.add("All groups");
        groups.forEach(group -> names.add(group.name() + " · " + group.points()));
        new AlertDialog.Builder(this).setTitle("Waypoint groups").setItems(names.toArray(new String[0]), (dialog, which) -> {
            currentGroup = which == 0 ? 0 : groups.get(which - 1).id();
            refresh();
        }).setNegativeButton("Cancel", null).show();
    }

    private void manageGroups() {
        List<MapStore.Group> groups = store.groups();
        groups.removeIf(group -> group.id() == MapStore.DEFAULT_GROUP);
        List<String> names = new ArrayList<>();
        names.add("New group");
        groups.forEach(group -> names.add(group.name()));
        new AlertDialog.Builder(this).setTitle("Manage groups").setItems(names.toArray(new String[0]), (dialog, which) -> {
            if (which == 0) {
                editGroup(0, "");
            } else {
                MapStore.Group group = groups.get(which - 1);
                new AlertDialog.Builder(this).setTitle(group.name())
                    .setPositiveButton("Rename", (edit, button) -> editGroup(group.id(), group.name()))
                    .setNeutralButton("Delete group", (edit, button) -> confirm("Delete this group?",
                        "Its waypoints will move to Default.", () -> store.deleteGroup(group.id())))
                    .setNegativeButton("Close", null).show();
            }
        }).setNegativeButton("Close", null).show();
    }

    private void editGroup(long id, String original) {
        EditText name = field("Group name", original, NAME_LENGTH);
        editDialog(id == 0 ? "New waypoint group" : "Rename group", name, () -> {
            String value = requiredName(name);
            store.saveGroup(id, value);
            refresh();
        });
    }

    private void waypointDetails(MapStore.Waypoint waypoint) {
        String description = coordinates(waypoint.latitude(), waypoint.longitude()) + "\n"
            + groupName(store.groups(), waypoint.group());
        if (!waypoint.description().isEmpty()) {
            description += "\n\n" + waypoint.description();
        }
        new AlertDialog.Builder(this).setTitle(waypoint.name()).setMessage(description)
            .setPositiveButton("Show on map", (dialog, which) -> showOnMap(
                waypoint.latitude(), waypoint.longitude(), waypoint.group()))
            .setNeutralButton("Edit", (dialog, which) -> editWaypoint(waypoint))
            .setNegativeButton("Close", null).show();
    }

    private void editWaypoint(MapStore.Waypoint waypoint) {
        LinearLayout fields = form();
        EditText name = labeledField(fields, "Name", waypoint.name(), NAME_LENGTH);
        EditText notes = labeledField(fields, "Description", waypoint.description(), 8_192);
        notes.setSingleLine(false);
        List<MapStore.Group> groups = store.groups();
        fields.addView(label(this, "Waypoint group", 14));
        Spinner group = groupPicker(this, groups, waypoint.group());
        fields.addView(group);
        Button delete = button(fields, "Delete waypoint", () -> {});
        AlertDialog dialog = editDialog("Edit waypoint", scroll(fields), () -> {
            store.saveWaypoint(new MapStore.Waypoint(waypoint.id(), groups.get(group.getSelectedItemPosition()).id(),
                requiredName(name), waypoint.latitude(), waypoint.longitude(), waypoint.time(), waypoint.altitude(), value(notes)));
            refresh();
        });
        delete.setOnClickListener(view -> {
            dialog.dismiss();
            confirm("Delete this waypoint?", null, () -> store.deleteWaypoint(waypoint.id()));
        });
    }

    private void placeDetails(MapStore.Place place) {
        String details = coordinates(place.latitude(), place.longitude());
        for (String line : new String[]{place.category(), place.address(), place.tags(), place.notes()}) {
            if (!line.isEmpty()) {
                details += "\n" + line;
            }
        }
        if (place.altitude() != null) {
            details += String.format(Locale.getDefault(), "\nAltitude %.0f m", place.altitude());
        }
        if (place.accuracy() != null) {
            details += String.format(Locale.getDefault(), "\nGPS accuracy ±%.0f m", place.accuracy());
        }
        new AlertDialog.Builder(this).setTitle(place.name()).setMessage(details)
            .setPositiveButton("Show on map", (dialog, action) -> showOnMap(place.latitude(), place.longitude(), null))
            .setNeutralButton("Edit", (dialog, action) -> editPlace(place))
            .setNegativeButton("Guide", (dialog, action) -> MapsActivity.returnToMap(this,
                new Intent().putExtra(LATITUDE, place.latitude()).putExtra(LONGITUDE, place.longitude())
                    .putExtra(GUIDE_PLACE, place.name()))).show();
    }

    private void editPlace(MapStore.Place place) {
        LinearLayout fields = form();
        EditText name = labeledField(fields, "Name", place == null ? "" : place.name(), NAME_LENGTH);
        double lat = place == null ? getIntent().getDoubleExtra(LATITUDE, Double.NaN) : place.latitude();
        double lon = place == null ? getIntent().getDoubleExtra(LONGITUDE, Double.NaN) : place.longitude();
        EditText latitude = coordinateField(fields, "Latitude", lat);
        EditText longitude = coordinateField(fields, "Longitude", lon);
        Double initialAltitude = place == null
            ? getIntent().hasExtra(GPS_ALTITUDE) ? getIntent().getDoubleExtra(GPS_ALTITUDE, 0) : null
            : place.altitude();
        Float initialAccuracy = place == null
            ? getIntent().hasExtra(GPS_ACCURACY) ? getIntent().getFloatExtra(GPS_ACCURACY, 0) : null
            : place.accuracy();
        EditText category = labeledField(fields, "Category", place == null ? "" : place.category(), NAME_LENGTH);
        EditText address = labeledField(fields, "Address", place == null ? "" : place.address(), 250);
        EditText tags = labeledField(fields, "Tags", place == null ? "" : place.tags(), 250);
        EditText notes = labeledField(fields, "Notes", place == null ? "" : place.notes(), 8_192);
        notes.setSingleLine(false);
        CheckBox favorite = new CheckBox(this);
        favorite.setText("Favorite");
        favorite.setChecked(place != null && place.favorite());
        fields.addView(favorite);
        Button delete = place == null ? null : button(fields, "Delete place", () -> {});
        AlertDialog dialog = editDialog(place == null ? "Add saved place" : "Edit saved place", scroll(fields), () -> {
            String required = requiredName(name);
            double savedLat = coordinate(latitude, 90, "latitude");
            double savedLon = coordinate(longitude, 180, "longitude");
            boolean samePosition = Math.abs(savedLat - lat) < 0.0000001 && Math.abs(savedLon - lon) < 0.0000001;
            long now = System.currentTimeMillis();
            store.savePlace(new MapStore.Place(place == null ? 0 : place.id(), required,
                savedLat, savedLon, value(category), value(address), value(tags), value(notes), favorite.isChecked(),
                samePosition ? initialAltitude : null, samePosition ? initialAccuracy : null,
                place == null ? now : place.created(), now));
            refresh();
        });
        if (delete != null) {
            delete.setOnClickListener(view -> {
                dialog.dismiss();
                confirm("Delete this saved place?", null, () -> store.deletePlace(place.id()));
            });
        }
    }

    private void showOnMap(Double lat, Double lon, Long group) {
        Intent result = new Intent();
        if (lat != null && lon != null) {
            result.putExtra(LATITUDE, lat).putExtra(LONGITUDE, lon);
        }
        if (group != null) {
            result.putExtra(MAP_GROUP, group);
        }
        MapsActivity.returnToMap(this, result);
    }

    private void confirm(String title, String text, Runnable action) {
        new AlertDialog.Builder(this).setTitle(title).setMessage(text).setNegativeButton("Cancel", null)
            .setPositiveButton("Delete", (dialog, which) -> {
                try {
                    action.run();
                    refresh();
                } catch (SQLiteException failure) {
                    new AlertDialog.Builder(this).setMessage("Cortex could not delete this item.")
                        .setPositiveButton("OK", null).show();
                }
            }).show();
    }

    private AlertDialog editDialog(String title, android.view.View form, Runnable save) {
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(title).setView(form)
            .setNegativeButton("Cancel", null).setPositiveButton("Save", null).create();
        dialog.setOnShowListener(shown -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            try {
                save.run();
                dialog.dismiss();
            } catch (IllegalArgumentException invalid) {
                new AlertDialog.Builder(this).setMessage(invalid.getMessage()).setPositiveButton("OK", null).show();
            } catch (SQLiteConstraintException duplicate) {
                new AlertDialog.Builder(this).setMessage("Cortex could not save this item. Use a unique group name.")
                    .setPositiveButton("OK", null).show();
            } catch (SQLiteException failure) {
                new AlertDialog.Builder(this).setMessage("Cortex could not save this item.")
                    .setPositiveButton("OK", null).show();
            }
        }));
        dialog.show();
        return dialog;
    }

    static Spinner groupPicker(Activity activity, List<MapStore.Group> groups, long selected) {
        Spinner picker = new Spinner(activity);
        List<String> names = new ArrayList<>();
        int index = 0;
        for (MapStore.Group item : groups) {
            if (item.id() == selected) {
                index = names.size();
            }
            names.add(item.name());
        }
        ArrayAdapter<String> adapter = new ArrayAdapter<>(activity, android.R.layout.simple_spinner_item, names);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        picker.setAdapter(adapter);
        picker.setSelection(index);
        picker.setContentDescription("Waypoint group");
        return picker;
    }

    private static String groupName(List<MapStore.Group> groups, long id) {
        return groups.stream().filter(group -> group.id() == id).findFirst().map(MapStore.Group::name).orElse("Default");
    }

    private LinearLayout form() {
        LinearLayout fields = new LinearLayout(this);
        fields.setOrientation(LinearLayout.VERTICAL);
        fields.setPadding(dp(this, 18), 0, dp(this, 18), 0);
        return fields;
    }

    private ScrollView scroll(LinearLayout view) {
        ScrollView scroll = new ScrollView(this);
        scroll.addView(view);
        return scroll;
    }

    private EditText coordinateField(LinearLayout parent, String title, double coordinate) {
        EditText field = labeledField(parent, title, Double.isFinite(coordinate) ? Double.toString(coordinate) : "", 30);
        field.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL | InputType.TYPE_NUMBER_FLAG_SIGNED);
        return field;
    }

    private EditText labeledField(LinearLayout parent, String title, String text, int limit) {
        parent.addView(label(this, title, 14));
        EditText field = field(title, text, limit);
        parent.addView(field);
        return field;
    }

    private EditText field(String hint, String text, int limit) {
        EditText field = new EditText(this);
        field.setSingleLine(true);
        field.setHint(hint);
        field.setFilters(new InputFilter[]{new InputFilter.LengthFilter(limit)});
        field.setText(text);
        return field;
    }

    private static String value(EditText field) { return field.getText().toString().trim(); }

    private static String requiredName(EditText field) {
        String name = value(field);
        if (name.isEmpty()) {
            throw new IllegalArgumentException("Enter a name.");
        }
        return name;
    }

    private static double coordinate(EditText field, int limit, String label) {
        try {
            double value = Double.parseDouble(value(field).replace(',', '.'));
            if (Double.isFinite(value) && Math.abs(value) <= limit) {
                return value;
            }
        } catch (NumberFormatException ignored) {
            // Show the valid range for either kind of invalid entry.
        }
        throw new IllegalArgumentException("Enter a " + label + " from −" + limit + " to " + limit + ".");
    }

    private static String coordinates(double lat, double lon) {
        return String.format(Locale.US, "%.6f, %.6f", lat, lon);
    }

    static LinearLayout page(Activity activity, String heading) {
        LinearLayout page = new LinearLayout(activity);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(0xFF0F1514);
        ViewCompat.setOnApplyWindowInsetsListener(page, (view, insets) -> {
            var bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout()
                | WindowInsetsCompat.Type.ime());
            int margin = dp(activity, 16);
            view.setPadding(bars.left + margin, bars.top + dp(activity, 6), bars.right + margin, bars.bottom);
            return insets;
        });
        LinearLayout header = new LinearLayout(activity);
        header.setGravity(android.view.Gravity.CENTER_VERTICAL);
        page.addView(header);
        button(header, "Back", activity::finish);
        header.addView(label(activity, heading, 23));
        activity.setContentView(page);
        return page;
    }

    static TextView label(Activity activity, String text, int size) {
        TextView label = new TextView(activity);
        label.setText(text);
        label.setTextSize(size);
        label.setTextColor(0xFFF2F6EF);
        label.setPadding(dp(activity, 6), dp(activity, 6), dp(activity, 6), dp(activity, 6));
        return label;
    }

    static Button button(LinearLayout parent, String text, Runnable action) {
        Button button = new Button(parent.getContext());
        button.setAllCaps(false);
        button.setText(text);
        button.setOnClickListener(view -> action.run());
        parent.addView(button);
        return button;
    }

    static void styleToolButton(Button button, int color) {
        button.setBackgroundTintList(android.content.res.ColorStateList.valueOf(color));
        button.setTextColor(0xFFF1F8FF);
        button.setMinHeight(Math.round(48 * button.getResources().getDisplayMetrics().density));
    }

    static Button rowButton(LinearLayout parent, String text, Runnable action) {
        Button button = button(parent, text, action);
        button.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1));
        styleToolButton(button, 0xFF214863);
        return button;
    }

    private static int dp(Activity activity, int size) {
        return Math.round(size * activity.getResources().getDisplayMetrics().density);
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putLong(MAP_GROUP, currentGroup);
        if (placesMode) {
            state.putString("search", value(search));
            state.putBoolean("favorites", favorites.isChecked());
        }
    }
}
