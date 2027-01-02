package app.cortex.android.maps;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.database.sqlite.SQLiteException;
import android.text.InputFilter;
import android.widget.EditText;
import android.widget.Toast;

import java.text.DateFormat;
import java.util.Date;
import java.util.List;

final class WaypointSessions {
    static final String EXTRA_SESSION = "waypoint_session";

    private WaypointSessions() {}

    static void manage(Activity activity, MapStore store, long preferredGroup, Runnable changed) {
        MapStore.WaypointSession active = store.liveWaypointSession();
        if (active == null) {
            new AlertDialog.Builder(activity).setTitle("Live waypoints")
                .setItems(new String[]{"Start live waypoints", "Waypoint session history"}, (dialog, which) -> {
                    if (which == 0) {
                        start(activity, store, preferredGroup, changed);
                    } else {
                        history(activity, store);
                    }
                }).setNegativeButton("Close", null).show();
            return;
        }
        new AlertDialog.Builder(activity).setTitle("Live waypoints · " + active.groupName())
            .setItems(new String[]{"Mark current position", "Show session on map · " + count(active.points()),
                "End live waypoints", "Waypoint session history"}, (dialog, which) -> {
                    switch (which) {
                        case 0 -> activity.startActivity(new Intent(activity, GpsToolsActivity.class)
                            .putExtra(GpsToolsActivity.SHORTCUT, GpsToolsActivity.Session.LIVE_WAYPOINT.name())
                            .putExtra(EXTRA_SESSION, active.id()));
                        case 1 -> openMap(activity, active.id(), store.sessionWaypoints(active.id()));
                        case 2 -> finish(activity, store, active, changed);
                        case 3 -> history(activity, store);
                        default -> { }
                    }
                }).setNegativeButton("Close", null).show();
    }

    private static void start(Activity activity, MapStore store, long preferredGroup, Runnable changed) {
        List<MapStore.Group> groups = store.groups();
        String[] names = groups.stream().map(MapStore.Group::name).toArray(String[]::new);
        int selected = Math.max(0, groups.indexOf(groups.stream()
            .filter(group -> group.id() == preferredGroup).findFirst().orElse(null)));
        var dialog = new AlertDialog.Builder(activity).setTitle("Choose session group")
            .setSingleChoiceItems(names, selected, null).setNegativeButton("Cancel", null)
            .setPositiveButton("Start", null).show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(button -> {
            try {
                store.startWaypointSession(groups.get(dialog.getListView().getCheckedItemPosition()));
                new MapLayers(activity).setVisible(MapLayers.Layer.LIVE_WAYPOINTS, true);
                dialog.dismiss();
                changed.run();
                manage(activity, store, preferredGroup, changed);
            } catch (SQLiteException failure) {
                notice(activity, "Cortex could not start the waypoint session.");
            }
        });
    }

    private static void finish(Activity activity, MapStore store, MapStore.WaypointSession active, Runnable changed) {
        try {
            store.finishWaypointSession(active.id());
            changed.run();
            notice(activity, active.points() == 0 ? "Empty waypoint session ended." : "Waypoint session saved.");
        } catch (SQLiteException failure) {
            notice(activity, "Cortex could not end the waypoint session.");
        }
    }

    static void addPoint(Activity activity, MapStore store, long session, double lat, double lon,
                         long time, Double altitude, Runnable saved) {
        EditText name = new EditText(activity);
        name.setSingleLine(true);
        name.setHint("Waypoint name (optional)");
        name.setFilters(new InputFilter[]{new InputFilter.LengthFilter(120)});
        var dialog = new AlertDialog.Builder(activity).setTitle("Mark live waypoint").setView(name)
            .setNegativeButton("Cancel", null).setPositiveButton("Save", null).show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(button -> {
            try {
                if (!store.appendLiveWaypoint(session, name.getText().toString().trim(), lat, lon, time, altitude)) {
                    notice(activity, "This waypoint session has ended.");
                    dialog.dismiss();
                    return;
                }
                dialog.dismiss();
                saved.run();
            } catch (SQLiteException failure) {
                notice(activity, "Cortex could not save the live waypoint.");
            }
        });
    }

    static void history(Activity activity, MapStore store) {
        List<MapStore.WaypointSession> sessions = store.waypointHistory();
        if (sessions.isEmpty()) {
            new AlertDialog.Builder(activity).setTitle("Waypoint session history")
                .setMessage("No completed sessions yet.").setPositiveButton("Close", null).show();
            return;
        }
        DateFormat date = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT);
        String[] titles = sessions.stream().map(session -> session.groupName() + " · " + count(session.points())
            + "\n" + date.format(new Date(session.started()))).toArray(String[]::new);
        new AlertDialog.Builder(activity).setTitle("Waypoint session history").setItems(titles, (dialog, index) -> {
            MapStore.WaypointSession session = sessions.get(index);
            List<MapStore.Waypoint> points = store.sessionWaypoints(session.id());
            var detail = new AlertDialog.Builder(activity).setTitle(session.groupName() + " · " + count(points.size()))
                .setNegativeButton("Close", null);
            if (points.isEmpty()) {
                detail.setMessage("No waypoints remain in this session.");
            } else {
                detail.setItems(points.stream().map(MapStore.Waypoint::name).toArray(String[]::new),
                    (list, point) -> openMap(activity, session.id(), List.of(points.get(point))))
                    .setPositiveButton("Show session on map", (list, which) -> openMap(activity, session.id(), points));
            }
            detail.show();
        }).setNegativeButton("Close", null).show();
    }

    private static void openMap(Activity activity, long session, List<MapStore.Waypoint> points) {
        if (points.isEmpty()) {
            notice(activity, "Mark a waypoint to view this session on the map.");
            return;
        }
        MapStore.Waypoint first = points.get(0);
        activity.startActivity(new Intent(activity, MapsActivity.class).putExtra(EXTRA_SESSION, session)
            .putExtra(CollectionsActivity.LATITUDE, first.latitude()).putExtra(CollectionsActivity.LONGITUDE, first.longitude()));
    }

    private static String count(int points) { return points + (points == 1 ? " waypoint" : " waypoints"); }

    private static void notice(Activity activity, String text) {
        Toast.makeText(activity, text, Toast.LENGTH_SHORT).show();
    }
}
