package app.cortex.android.maps;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.format.Formatter;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.Spinner;
import android.widget.TextView;

import java.io.IOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

public final class OfflineRoutingActivity extends Activity implements LocationListener {
    static final String TARGET_NAME = "route_destination";
    static final String COORDINATES = "route_coordinates";
    static final String PACK = "route_pack";
    static final String PROFILE = "route_profile";
    static final String DISTANCE = "route_distance";
    static final String ORIGIN_SNAP = "route_origin_snap";
    static final String DESTINATION_SNAP = "route_destination_snap";
    static final String DURATION = "route_duration";
    static final String MANEUVER_INDICES = "route_maneuver_indices";
    static final String MANEUVER_TEXT = "route_maneuver_text";
    private static final int IMPORT_PACK = 1;
    private static final int LOCATION_PERMISSION = 2;
    private static final long GPS_TIMEOUT_MILLIS = 40_000;
    private static final long MAX_FIX_AGE_NANOS = TimeUnit.SECONDS.toNanos(10);
    private static final ExecutorService ROUTING_IO = Executors.newSingleThreadExecutor();

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable gpsTimeout = this::onGpsTimeout;
    private RoutingPacks packs;
    private LocationManager locations;
    private GuidanceGeometry.Position destination;
    private String destinationName;
    private Spinner profiles;
    private Spinner source;
    private CheckBox avoidHighways;
    private TextView status;
    private TextView inventory;
    private Button importButton;
    private Button manageButton;
    private Button calculateButton;
    private Button cancelButton;
    private boolean listening;
    private boolean requestedFix;
    private boolean visible;
    private boolean inventoryReady;
    private int packCount;
    private long job;
    private Future<?> worker;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        locations = getSystemService(LocationManager.class);
        packs = new RoutingPacks(this);
        requestedFix = state != null && state.getBoolean("requested_fix");
        destinationName = getIntent().getStringExtra(TARGET_NAME);
        if (destinationName != null) {
            destination = new GuidanceGeometry.Position(getIntent().getDoubleExtra(CollectionsActivity.LATITUDE, 0),
                getIntent().getDoubleExtra(CollectionsActivity.LONGITUDE, 0));
        }
        LinearLayout content = CollectionsActivity.page(this, destination == null ? "Routing packs" : "Plan route");
        if (destination != null) {
            content.addView(CollectionsActivity.label(this, "To " + destinationName, 18));
            source = new Spinner(this);
            source.setContentDescription("Routing source");
            List<String> engines = new ArrayList<>();
            for (MapProviders.Source option : MapProviders.Source.values()) {
                engines.add(option.label);
            }
            ArrayAdapter<String> available = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, engines);
            available.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
            source.setAdapter(available);
            source.setSelection(state == null ? 0 : state.getInt("source"));
            content.addView(source);
            profiles = new Spinner(this);
            profiles.setContentDescription("Travel profile");
            List<String> names = new ArrayList<>();
            for (Rg2Graph.Profile value : Rg2Graph.Profile.values()) {
                names.add(value.label);
            }
            ArrayAdapter<String> options = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, names);
            options.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
            profiles.setAdapter(options);
            int saved = getPreferences(MODE_PRIVATE).getInt(PROFILE, 0);
            profiles.setSelection(state == null ? saved : state.getInt(PROFILE, saved));
            content.addView(profiles);
            avoidHighways = new CheckBox(this);
            avoidHighways.setText("Avoid highways");
            avoidHighways.setChecked(state == null ? getPreferences(MODE_PRIVATE).getBoolean("avoid_highways", false)
                : state.getBoolean("avoid_highways"));
            content.addView(avoidHighways);
            calculateButton = CollectionsActivity.button(content, "Calculate from GPS", this::calculate);
        }
        inventory = CollectionsActivity.label(this, "", 15);
        content.addView(inventory);
        importButton = CollectionsActivity.button(content, "Import RG2 pack", this::pickPack);
        manageButton = CollectionsActivity.button(content, "Manage routing packs", this::managePacks);
        CollectionsActivity.button(content, "Data sources", () -> startActivity(new Intent(this, MapSourcesActivity.class)));
        cancelButton = CollectionsActivity.button(content, "Cancel operation", () -> {
            cancelOperation();
            status.setText("Cancelled.");
        });
        status = CollectionsActivity.label(this, "", 15);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        content.addView(status);
        if (source != null) {
            source.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
                @Override public void onItemSelected(AdapterView<?> parent, View view, int position, long id) { refreshControls(); }
                @Override public void onNothingSelected(AdapterView<?> parent) {}
            });
        }
        refreshPacks();
    }

    private void refreshPacks() {
        execute("Checking routing packs…", packs::list, results -> {
            updateCount(results);
            status.setText(results.isEmpty() ? "Import an RG2 pack for offline routing." : "");
        });
    }

    private void updateCount(List<RegionalMapFiles.Pack> results) {
        packCount = results.size();
        inventoryReady = true;
        inventory.setText(packCount + (packCount == 1 ? " routing pack installed" : " routing packs installed"));
        refreshControls();
    }

    private void pickPack() {
        Intent picker = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
        try {
            startActivityForResult(picker, IMPORT_PACK);
        } catch (ActivityNotFoundException missing) {
            status.setText("No Android document picker is available.");
        }
    }

    private void managePacks() {
        execute("Opening routing packs…", packs::list, items -> {
            updateCount(items);
            status.setText("");
            String[] options = new String[items.size()];
            for (int i = 0; i < options.length; i++) {
                RegionalMapFiles.Pack pack = items.get(i);
                options[i] = pack.name() + " · " + Formatter.formatFileSize(this, pack.file().length());
            }
            new AlertDialog.Builder(this).setTitle("Routing packs").setItems(options, (dialog, index) -> {
                RegionalMapFiles.Pack pack = items.get(index);
                new AlertDialog.Builder(this).setTitle("Remove routing pack?").setMessage(pack.name())
                    .setNegativeButton("Cancel", null).setPositiveButton("Remove", (confirm, choice) -> execute(
                        "Removing routing pack…", () -> {
                            packs.remove(pack);
                            return packs.list();
                        }, remaining -> {
                            updateCount(remaining);
                            status.setText("Routing pack removed.");
                        })).show();
            }).setNegativeButton("Close", null).show();
        });
    }

    private void calculate() {
        if (source() != MapProviders.Source.RG2 && remoteEndpoint() == null) {
            return;
        }
        if (!TrackRecorder.hasPreciseLocation(this)) {
            requestedFix = true;
            requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION},
                LOCATION_PERMISSION);
        } else if (!locations.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
            status.setText("Turn on device location, then calculate again.");
            try {
                startActivity(new Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS));
            } catch (ActivityNotFoundException unavailable) {
                // The status also tells the user how to enable location manually.
            }
        } else {
            startGps();
        }
    }

    @SuppressLint("MissingPermission")
    private void startGps() {
        if (!visible || listening) {
            return;
        }
        try {
            locations.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1_000, 0, this, Looper.getMainLooper());
            listening = true;
            status.setText("Waiting for a fresh GPS fix…");
            handler.postDelayed(gpsTimeout, GPS_TIMEOUT_MILLIS);
            refreshControls();
        } catch (SecurityException | IllegalArgumentException unavailable) {
            status.setText("Cortex could not start GPS.");
        }
    }

    @Override public void onLocationChanged(Location fix) {
        long age = SystemClock.elapsedRealtimeNanos() - fix.getElapsedRealtimeNanos();
        if (!listening || age < 0 || age > MAX_FIX_AGE_NANOS || !fix.hasAccuracy() || fix.getAccuracy() > 75) {
            return;
        }
        stopGps();
        Rg2Graph.Profile profile = Rg2Graph.Profile.values()[profiles.getSelectedItemPosition()];
        boolean avoid = avoidHighways.isChecked();
        getPreferences(MODE_PRIVATE).edit().putInt(PROFILE, profile.ordinal()).putBoolean("avoid_highways", avoid).apply();
        GuidanceGeometry.Position start = new GuidanceGeometry.Position(fix.getLatitude(), fix.getLongitude());
        MapProviders.Source selected = source();
        if (selected != MapProviders.Source.RG2) {
            URI endpoint = remoteEndpoint();
            if (endpoint != null) {
                execute("Calculating with " + selected.label + "…",
                    () -> RemoteMaps.route(endpoint, selected.protocol(), start, destination, profile, avoid), route ->
                        returnRoute(selected.label, profile, route.coordinates(), route.distance(), route.originSnap(),
                            route.destinationSnap(), route));
            }
            return;
        }
        execute("Calculating route offline…", () -> packs.route(start, destination, profile, avoid), route -> {
            Rg2Graph.Result result = route.result();
            returnRoute(route.pack(), profile, result.coordinates(), result.distance(), result.originSnap(),
                result.destinationSnap(), null);
        });
    }

    private void returnRoute(String name, Rg2Graph.Profile profile, int[] coordinates, double distance,
                             double originSnap, double destinationSnap, RemoteMaps.Route remote) {
        Intent result = new Intent().putExtra(TARGET_NAME, destinationName)
            .putExtra(CollectionsActivity.LATITUDE, destination.latitude())
            .putExtra(CollectionsActivity.LONGITUDE, destination.longitude())
            .putExtra(COORDINATES, coordinates).putExtra(PACK, name).putExtra(PROFILE, profile.label)
            .putExtra(DISTANCE, distance).putExtra(ORIGIN_SNAP, originSnap).putExtra(DESTINATION_SNAP, destinationSnap);
        if (remote != null) {
            result.putExtra(DURATION, remote.seconds()).putExtra(MANEUVER_INDICES, remote.indices())
                .putExtra(MANEUVER_TEXT, remote.instructions());
        }
        setResult(RESULT_OK, result);
        finish();
    }

    private MapProviders.Source source() {
        int selected = source == null ? 0 : Math.max(0, source.getSelectedItemPosition());
        return MapProviders.Source.values()[selected];
    }

    private URI remoteEndpoint() {
        try {
            URI endpoint = new MapProviders(this).routing(source());
            if (endpoint == null) {
                status.setText("Set the " + source().label + " endpoint in Data sources.");
            }
            return endpoint;
        } catch (IllegalArgumentException invalid) {
            status.setText(invalid.getMessage());
            return null;
        }
    }

    @Override public void onProviderDisabled(String provider) {
        if (listening) {
            stopGps();
            status.setText("Device location was turned off.");
        }
    }

    private void stopGps() {
        handler.removeCallbacks(gpsTimeout);
        if (listening) {
            listening = false;
            locations.removeUpdates(this);
        }
        refreshControls();
    }

    private void onGpsTimeout() {
        stopGps();
        status.setText("Cortex could not get a fresh GPS fix. Try again with a clear view of the sky.");
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == IMPORT_PACK && result == RESULT_OK && data != null && data.getData() != null) {
            var uri = data.getData();
            execute("Copying and checking routing pack…", () -> packs.importPack(uri), title -> execute(
                "Checking routing packs…", packs::list, updated -> {
                    updateCount(updated);
                    status.setText("Installed " + title + ".");
                }));
        }
    }

    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(request, permissions, results);
        if (request == LOCATION_PERMISSION) {
            if (!TrackRecorder.hasPreciseLocation(this)) {
                requestedFix = false;
                status.setText("Allow precise location to calculate from GPS.");
            } else if (visible && requestedFix) {
                requestedFix = false;
                calculate();
            }
        }
    }

    @FunctionalInterface private interface Work<T> { T run() throws IOException; }

    private <T> void execute(String label, Work<T> work, Consumer<T> finished) {
        long generation = ++job;
        status.setText(label);
        worker = ROUTING_IO.submit(() -> {
            try {
                T result = work.run();
                deliver(generation, () -> finished.accept(result));
            } catch (IOException | SecurityException failure) {
                deliver(generation, () -> status.setText(failure instanceof IOException && failure.getMessage() != null
                    ? failure.getMessage() : "Android could not access the routing pack."));
            }
        });
        refreshControls();
    }

    private void deliver(long generation, Runnable result) {
        handler.post(() -> {
            if (job == generation && !isDestroyed()) {
                worker = null;
                refreshControls();
                result.run();
            }
        });
    }

    private void refreshControls() {
        boolean busy = worker != null || listening;
        importButton.setEnabled(!busy);
        manageButton.setEnabled(!busy && packCount > 0);
        cancelButton.setVisibility(busy ? View.VISIBLE : View.GONE);
        if (calculateButton != null) {
            boolean remote = source() != MapProviders.Source.RG2;
            calculateButton.setEnabled(!busy && (remote || packCount > 0));
            calculateButton.setText(remote ? "Send GPS and calculate" : "Calculate from GPS");
            source.setEnabled(!busy);
            profiles.setEnabled(!busy);
            avoidHighways.setEnabled(!busy);
        }
    }

    private void cancelOperation() {
        job++;
        if (worker != null) {
            worker.cancel(true);
            worker = null;
        }
        stopGps();
    }

    @Override protected void onResume() {
        super.onResume();
        visible = true;
        if (worker == null && !inventoryReady) {
            refreshPacks();
        }
        if (requestedFix && TrackRecorder.hasPreciseLocation(this)) {
            requestedFix = false;
            calculate();
        }
    }

    @Override protected void onPause() {
        visible = false;
        super.onPause();
    }

    @Override protected void onStop() {
        if (worker != null || listening) {
            if (worker != null) {
                inventoryReady = false;
            }
            cancelOperation();
            status.setText("Operation paused. Choose an action to try again.");
        }
        super.onStop();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putBoolean("requested_fix", requestedFix);
        if (profiles != null) {
            state.putInt(PROFILE, profiles.getSelectedItemPosition());
            state.putInt("source", source.getSelectedItemPosition());
            state.putBoolean("avoid_highways", avoidHighways.isChecked());
        }
    }
}
