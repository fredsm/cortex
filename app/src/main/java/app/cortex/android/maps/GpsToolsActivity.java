package app.cortex.android.maps;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.location.GnssStatus;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.Gravity;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

import java.text.DateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

public final class GpsToolsActivity extends Activity implements LocationListener {
    static final String CAR_MODE = "car_mode";
    static final String SHORTCUT = "gps_shortcut";
    private static final int LOCATION_PERMISSION = 1;
    private static final long FRESH_FIX_MILLIS = 10_000;
    private static final String[] COMPASS = {"N", "NE", "E", "SE", "S", "SW", "W", "NW"};

    enum Session { IDLE, LIVE, SAVE, FIND, WAYPOINT, LIVE_WAYPOINT, PLACE }

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable timer = this::tick;
    private final GnssStatus.Callback satellites = new GnssStatus.Callback() {
        @Override public void onSatelliteStatusChanged(GnssStatus status) {
            if (!listening) {
                return;
            }
            visibleSatellites = status.getSatelliteCount();
            usedSatellites = 0;
            for (int index = 0; index < visibleSatellites; index++) {
                if (status.usedInFix(index)) {
                    usedSatellites++;
                }
            }
            refresh();
        }
    };

    private LocationManager manager;
    private MapStore store;
    private boolean car;
    private boolean listening;
    private boolean resumed;
    private Session session;
    private Session shortcut;
    private boolean runShortcut;
    private long requestStarted;
    private Location fix;
    private MapStore.Parking parking;
    private int visibleSatellites = -1;
    private int usedSatellites;
    private TextView details;
    private Button start;
    private Button find;
    private Button map;
    private Button clear;
    private Button stop;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        manager = getSystemService(LocationManager.class);
        shortcut = Session.valueOf(getIntent().getStringExtra(SHORTCUT) == null
            ? Session.IDLE.name() : getIntent().getStringExtra(SHORTCUT));
        runShortcut = state == null && shortcut != Session.IDLE;
        car = getIntent().getBooleanExtra(CAR_MODE, false) || shortcut == Session.SAVE || shortcut == Session.FIND;
        session = state == null ? (car ? Session.IDLE : Session.LIVE)
            : Session.valueOf(state.getString("session", Session.IDLE.name()));
        try {
            app.cortex.android.CortexStorage.ensureDirectory(
                new java.io.File(app.cortex.android.CortexStorage.maps(this), "Data"));
            store = MapStore.get(this);
            parking = car ? store.parking() : null;
        } catch (java.io.IOException | android.database.sqlite.SQLiteException failure) {
            Toast.makeText(this, "Cortex could not open GPS storage.", Toast.LENGTH_LONG).show();
            finish();
            return;
        }

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(0xFF0F1514);
        ViewCompat.setOnApplyWindowInsetsListener(scroll, (target, insets) -> {
            var bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
            target.setPadding(bars.left + dp(16), bars.top + dp(6), bars.right + dp(16), bars.bottom);
            return insets;
        });
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(content);
        LinearLayout heading = row(content);
        Button back = new Button(this);
        back.setText("Back");
        back.setOnClickListener(v -> finish());
        heading.addView(back);
        String headingText = switch (shortcut) {
            case WAYPOINT -> "Save waypoint";
            case LIVE_WAYPOINT -> "Mark live waypoint";
            case PLACE -> "Save current location";
            default -> car ? "Car Finder" : "Live GPS";
        };
        TextView title = text(headingText, 24);
        heading.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        details = text("", 17);
        details.setPadding(dp(6), dp(20), dp(6), dp(20));
        if (car) {
            title.setTextColor(0xFFA0F7BC);
            details.setGravity(Gravity.CENTER);
            Button history = button(row(content), "Parking history", this::showParkingHistory);
            CollectionsActivity.styleToolButton(history, 0xFF214863);
        }
        content.addView(details);
        LinearLayout actions = row(content);
        start = button(actions, "Start GPS", () -> begin(car ? Session.SAVE : isCapture(shortcut) ? shortcut : Session.LIVE));
        find = button(actions, "Find car", () -> begin(Session.FIND));
        stop = button(actions, "Stop GPS", () -> {
            session = Session.IDLE;
            stopListening();
            refresh();
        });
        LinearLayout savedTools = row(content);
        map = button(savedTools, "Show on map", this::showParkingOnMap);
        clear = button(savedTools, "Clear parking", this::confirmClear);
        if (car) {
            CollectionsActivity.styleToolButton(start, 0xFF397D68);
        } else if (!isCapture(shortcut)) {
            LinearLayout shortcuts = row(content);
            CollectionsActivity.rowButton(shortcuts, "GPS Tools", this::finish);
            CollectionsActivity.rowButton(shortcuts, "GPS Details", () ->
                new AlertDialog.Builder(this).setTitle("GPS Details").setMessage(gpsDetails())
                    .setPositiveButton("Close", null).show());
        }
        setContentView(scroll);
        refresh();
    }

    private void begin(Session next) {
        session = next;
        stopListening();
        if (!TrackRecorder.hasPreciseLocation(this)) {
            requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION},
                LOCATION_PERMISSION);
        } else if (!manager.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
            try {
                startActivity(new Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS));
            } catch (ActivityNotFoundException missing) {
                Toast.makeText(this, "Enable location in Android Settings.", Toast.LENGTH_LONG).show();
            }
        } else {
            startListening();
        }
        refresh();
    }

    private static boolean isCapture(Session value) {
        return value == Session.WAYPOINT || value == Session.LIVE_WAYPOINT || value == Session.PLACE;
    }

    @SuppressLint("MissingPermission")
    private void startListening() {
        if (listening || !resumed || session == Session.IDLE || !TrackRecorder.hasPreciseLocation(this)
            || !manager.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
            return;
        }
        requestStarted = SystemClock.elapsedRealtimeNanos();
        fix = null;
        visibleSatellites = -1;
        try {
            manager.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1_000, 0, this, Looper.getMainLooper());
            listening = true;
            if (Build.VERSION.SDK_INT >= 30) {
                manager.registerGnssStatusCallback(getMainExecutor(), satellites);
            } else {
                registerLegacySatelliteCallback();
            }
        } catch (SecurityException | IllegalArgumentException failure) {
            stopListening();
        }
    }

    @SuppressWarnings("deprecation")
    @SuppressLint("MissingPermission")
    private void registerLegacySatelliteCallback() {
        manager.registerGnssStatusCallback(satellites, handler);
    }

    private void stopListening() {
        if (listening) {
            listening = false;
            manager.removeUpdates(this);
            manager.unregisterGnssStatusCallback(satellites);
        }
        fix = null;
        visibleSatellites = -1;
    }

    @Override public void onLocationChanged(Location location) {
        if (!listening || location.getElapsedRealtimeNanos() < requestStarted
            || (fix != null && location.getElapsedRealtimeNanos() <= fix.getElapsedRealtimeNanos())) {
            return;
        }
        fix = location;
        if (isCapture(session) && freshFix() && fix.hasAccuracy() && fix.getAccuracy() <= 50) {
            Location captured = fix;
            Session operation = session;
            session = Session.IDLE;
            stopListening();
            if (operation == Session.WAYPOINT) {
                CollectionsActivity.saveWaypointDialog(this, store, captured.getLatitude(), captured.getLongitude(),
                    captured.getTime(), captured.hasAltitude() ? captured.getAltitude() : null,
                    getIntent().getLongExtra(CollectionsActivity.MAP_GROUP, MapStore.DEFAULT_GROUP),
                    group -> {
                        Toast.makeText(this, "Waypoint saved.", Toast.LENGTH_SHORT).show();
                        finish();
                    });
            } else if (operation == Session.LIVE_WAYPOINT) {
                WaypointSessions.addPoint(this, store, getIntent().getLongExtra(WaypointSessions.EXTRA_SESSION, 0),
                    captured.getLatitude(), captured.getLongitude(), captured.getTime(),
                    captured.hasAltitude() ? captured.getAltitude() : null, () -> {
                        Toast.makeText(this, "Live waypoint saved.", Toast.LENGTH_SHORT).show();
                        finish();
                    });
            } else {
                startActivity(CollectionsActivity.newPlace(this, captured.getLatitude(), captured.getLongitude(), captured));
                finish();
            }
        }
        if (session == Session.SAVE && freshFix() && fix.hasAccuracy()) {
            MapStore.Parking next = new MapStore.Parking(fix.getLatitude(), fix.getLongitude(), fix.getTime(), fix.getAccuracy());
            try {
                store.saveParking(next);
                parking = next;
                session = Session.IDLE;
                stopListening();
                Toast.makeText(this, "Parking saved.", Toast.LENGTH_SHORT).show();
            } catch (android.database.sqlite.SQLiteException failure) {
                session = Session.IDLE;
                stopListening();
                Toast.makeText(this, "Cortex could not save this parking position.", Toast.LENGTH_LONG).show();
            }
        }
        refresh();
    }

    @Override public void onProviderDisabled(String provider) {
        fix = null;
        visibleSatellites = -1;
        refresh();
    }

    @Override public void onProviderEnabled(String provider) {
        startListening();
        refresh();
    }

    private boolean freshFix() {
        return fix != null && fixAgeMillis() <= FRESH_FIX_MILLIS;
    }

    private long fixAgeMillis() {
        return Math.max(0, TimeUnit.NANOSECONDS.toMillis(SystemClock.elapsedRealtimeNanos() - fix.getElapsedRealtimeNanos()));
    }

    private void tick() {
        refresh();
        handler.postDelayed(timer, 1_000);
    }

    private void refresh() {
        boolean canStart = !listening || !manager.isProviderEnabled(LocationManager.GPS_PROVIDER);
        start.setEnabled(car ? session != Session.SAVE || canStart : canStart);
        updateText(start, car ? parking == null ? "Save car location" : "Update car location"
            : isCapture(shortcut) ? "Get GPS fix" : "Start GPS");
        find.setVisibility(car && parking != null ? Button.VISIBLE : Button.GONE);
        find.setEnabled(session != Session.FIND || canStart);
        stop.setVisibility(session == Session.IDLE ? Button.GONE : Button.VISIBLE);
        updateText(stop, session == Session.SAVE || isCapture(session) ? "Cancel" : "Stop GPS");
        map.setVisibility(car && parking != null ? Button.VISIBLE : Button.GONE);
        clear.setVisibility(car && parking != null ? Button.VISIBLE : Button.GONE);
        if (car) {
            updateText(details, parkingDetails());
        } else if (isCapture(shortcut)) {
            updateText(details, gpsDetails());
        } else {
            String satellites = visibleSatellites < 0 ? "—" : usedSatellites + " / " + visibleSatellites;
            String accuracy = fix == null || !fix.hasAccuracy() ? "—"
                : String.format(Locale.getDefault(), "±%.0f m", fix.getAccuracy());
            String position = fix == null ? "—" : coordinates(fix.getLatitude(), fix.getLongitude());
            updateText(details, "Fix  " + receiverStatus() + "\nUsed / visible  " + satellites
                + "\nAccuracy  " + accuracy + "\nCoordinates  " + position);
        }
    }

    private static void updateText(TextView view, String value) {
        if (!android.text.TextUtils.equals(view.getText(), value)) {
            view.setText(value);
        }
    }

    private String gpsDetails() {
        StringBuilder text = new StringBuilder(receiverStatus());
        if (fix != null) {
            text.append("\n\nCoordinates  ").append(coordinates(fix.getLatitude(), fix.getLongitude()));
            text.append("\nFix age  ").append(fixAgeMillis() / 1_000).append(" s");
            text.append("\nFix time  ").append(date(fix.getTime()));
            if (fix.hasAccuracy()) {
                text.append(String.format(Locale.getDefault(), "\nAccuracy  ±%.0f m", fix.getAccuracy()));
            }
            if (fix.hasAltitude()) {
                text.append(String.format(Locale.getDefault(), "\nAltitude (ellipsoid)  %.0f m", fix.getAltitude()));
            }
            if (fix.hasSpeed()) {
                text.append(String.format(Locale.getDefault(), "\nSpeed  %.1f km/h", fix.getSpeed() * 3.6));
            }
            if (fix.hasBearing()) {
                text.append("\nCourse  ").append(bearing(fix.getBearing()));
            }
        }
        if (visibleSatellites >= 0) {
            text.append("\n\nSatellites  ").append(usedSatellites).append(" used / ").append(visibleSatellites).append(" visible");
        }
        return text.toString();
    }

    private String parkingDetails() {
        StringBuilder text = new StringBuilder();
        if (parking == null) {
            text.append("No parking position saved.");
        } else {
            text.append("Saved parking\n").append(coordinates(parking.latitude(), parking.longitude()))
                .append("\n").append(date(parking.time()))
                .append(String.format(Locale.getDefault(), "\nSaved accuracy  ±%.0f m", parking.accuracy()));
        }
        if (session == Session.SAVE) {
            text.append("\n\nSaving parking · ").append(receiverStatus());
        } else if (session == Session.FIND && parking != null) {
            if (freshFix()) {
                float[] course = new float[2];
                Location.distanceBetween(fix.getLatitude(), fix.getLongitude(), parking.latitude(), parking.longitude(), course);
                text.append("\n\nStraight-line distance  ").append(distance(course[0]));
                if (course[0] >= 5) {
                    text.append("\nBearing to car  ").append(bearing(course[1]));
                }
                if (fix.hasAccuracy()) {
                    text.append(String.format(Locale.getDefault(), "\nCurrent accuracy  ±%.0f m", fix.getAccuracy()));
                }
            } else {
                text.append("\n\nFinding car · ").append(receiverStatus());
            }
        }
        return text.toString();
    }

    private String receiverStatus() {
        if (session == Session.IDLE) {
            return "GPS stopped";
        }
        if (!TrackRecorder.hasPreciseLocation(this)) {
            return "Precise location permission is needed.";
        }
        if (!manager.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
            return "Device location is off.";
        }
        return freshFix() ? "GNSS fix" : fix == null ? "Waiting for a GPS fix…" : "GPS fix is stale.";
    }

    private void showParkingOnMap() {
        showParkingOnMap(parking);
    }

    private void showParkingOnMap(MapStore.Parking position) {
        if (position != null) {
            MapsActivity.returnToMap(this, new Intent().putExtra(CollectionsActivity.LATITUDE, position.latitude())
                .putExtra(CollectionsActivity.LONGITUDE, position.longitude()));
        }
    }

    private void showParkingHistory() {
        var history = store.parkingHistory();
        if (history.isEmpty()) {
            Toast.makeText(this, "No previous car pins.", Toast.LENGTH_SHORT).show();
            return;
        }
        String[] labels = history.stream().map(pin -> date(pin.time()) + "\n"
            + coordinates(pin.latitude(), pin.longitude())).toArray(String[]::new);
        new AlertDialog.Builder(this).setTitle("Parking history").setItems(labels, (dialog, item) -> {
            MapStore.Parking pin = history.get(item);
            new AlertDialog.Builder(this).setTitle(date(pin.time()))
                .setMessage(coordinates(pin.latitude(), pin.longitude()))
                .setPositiveButton("Show on map", (action, selected) -> showParkingOnMap(pin))
                .setNeutralButton("Restore", (action, selected) -> {
                    try {
                        parking = new MapStore.Parking(pin.latitude(), pin.longitude(), System.currentTimeMillis(), pin.accuracy());
                        store.saveParking(parking);
                        refresh();
                    } catch (android.database.sqlite.SQLiteException error) {
                        parking = store.parking();
                        Toast.makeText(this, "Cortex could not restore this car pin.", Toast.LENGTH_LONG).show();
                    }
                }).setNegativeButton("Close", null).show();
        }).setNegativeButton("Close", null).show();
    }

    private void confirmClear() {
        new AlertDialog.Builder(this).setTitle("Clear saved parking?").setNegativeButton("Cancel", null)
            .setPositiveButton("Clear", (dialog, which) -> {
                session = Session.IDLE;
                stopListening();
                try {
                    store.clearParking();
                    parking = null;
                } catch (android.database.sqlite.SQLiteException failure) {
                    Toast.makeText(this, "Cortex could not clear saved parking.", Toast.LENGTH_LONG).show();
                }
                refresh();
            }).show();
    }

    private static String coordinates(double latitude, double longitude) {
        return String.format(Locale.US, "%.6f, %.6f", latitude, longitude);
    }

    private static String date(long time) {
        return DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(new Date(time));
    }

    private static String distance(float meters) {
        return meters >= 1_000 ? String.format(Locale.getDefault(), "%.2f km", meters / 1_000)
            : String.format(Locale.getDefault(), "%.0f m", meters);
    }

    private static String bearing(float course) {
        int degrees = Math.floorMod(Math.round(course), 360);
        return String.format(Locale.getDefault(), "%d° %s", degrees, COMPASS[((degrees + 22) / 45) % COMPASS.length]);
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private TextView text(String value, int size) {
        TextView label = new TextView(this);
        label.setText(value);
        label.setTextSize(size);
        label.setTextColor(0xFFF2F6EF);
        return label;
    }

    private LinearLayout row(LinearLayout content) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        content.addView(row, new LinearLayout.LayoutParams(-1, -2));
        return row;
    }

    private Button button(LinearLayout parent, String label, Runnable action) {
        Button button = new Button(this);
        button.setAllCaps(false);
        button.setText(label);
        button.setOnClickListener(view -> action.run());
        parent.addView(button, new LinearLayout.LayoutParams(0, -2, 1));
        return button;
    }

    @Override protected void onResume() {
        super.onResume();
        if (isFinishing()) {
            return;
        }
        resumed = true;
        if (runShortcut) {
            runShortcut = false;
            if (shortcut == Session.FIND && parking == null) {
                Toast.makeText(this, "Save a parking location first.", Toast.LENGTH_SHORT).show();
            } else {
                begin(shortcut);
            }
        } else {
            startListening();
        }
        tick();
    }

    @Override protected void onPause() {
        resumed = false;
        handler.removeCallbacks(timer);
        stopListening();
        super.onPause();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putString("session", session.name());
    }

    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] grants) {
        super.onRequestPermissionsResult(request, permissions, grants);
        if (request == LOCATION_PERMISSION) {
            if (TrackRecorder.hasPreciseLocation(this)) {
                startListening();
            }
            refresh();
        }
    }
}
