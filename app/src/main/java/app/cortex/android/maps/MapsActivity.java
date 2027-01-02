package app.cortex.android.maps;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.sqlite.SQLiteException;
import android.location.LocationManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.Html;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;
import android.text.format.Formatter;

import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

import org.json.JSONException;
import org.maplibre.android.MapLibre;
import org.maplibre.android.camera.CameraPosition;
import org.maplibre.android.camera.CameraUpdateFactory;
import org.maplibre.android.geometry.LatLng;
import org.maplibre.android.geometry.LatLngBounds;
import org.maplibre.android.maps.MapLibreMap;
import org.maplibre.android.maps.MapView;
import org.maplibre.android.maps.Style;

import app.cortex.android.CortexStorage;

import java.io.File;
import java.io.IOException;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MapsActivity extends Activity {
    private static final int PICK_ARCHIVE = 1;
    private static final int LOCATION_PERMISSION = 2;
    private static final int NOTIFICATION_PERMISSION = 3;
    private static final int CAR_FINDER = 4;
    private static final int COLLECTIONS = 5;
    private static final int OFFLINE_SEARCH = 6;
    private static final int GUIDANCE_PERMISSION = 7;
    private static final int OFFLINE_ROUTE = 8;
    private static final int[] PLAYBACK_SPEEDS = {1, 5, 10, 25};
    private static final int SEEK_STEPS = 1_000;
    private static final ExecutorService ARCHIVE_IO = Executors.newSingleThreadExecutor();

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable tick = this::updateView;
    private MapStore store;
    private MapView view;
    private MapLibreMap map;
    private OfflineMap archive;
    private Button importButton;
    private Button libraryButton;
    private Button recordButton;
    private Button pauseRecordingButton;
    private Button playButton;
    private Button playbackRateButton;
    private Button guideTrackButton;
    private Button guideCenterButton;
    private Button startRouteButton;
    private Button stopGuideButton;
    private LinearLayout guidancePanel;
    private LinearLayout playbackControls;
    private TextView guidanceStatus;
    private GuidanceController guidance;
    private TextView mapStatus;
    private TextView trackStatus;
    private SeekBar timeline;
    private boolean importing;
    private boolean awaitingRecording;
    private boolean centered;
    private long activeTrack;
    private int activeFixes;
    private long selectedTrack;
    private List<MapStore.Fix> route = Collections.emptyList();
    private TrackTimeline trackTimeline = new TrackTimeline(Collections.emptyList());
    private int playbackSpeed = 10;
    private long playbackOffset;
    private long displayedPlaybackPosition;
    private long playbackStarted = -1;
    private int playheadIndex;
    private boolean started;
    private boolean resumed;
    private LatLng pendingFocus;
    private long waypointGroup;
    private long guidedTrack;
    private boolean guidanceReverse;
    private boolean centerFirstGuidanceFix;
    private Intent pendingSearchResult;
    private Bundle pendingRouteResult;
    private CalculatedPreview calculatedPreview;
    private android.net.Uri pendingArchive;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        TextView progress = label("Opening Maps & GPS…", 16);
        progress.setGravity(android.view.Gravity.CENTER);
        setContentView(progress);
        var context = getApplicationContext();
        ARCHIVE_IO.execute(() -> {
            try {
                CortexStorage.ensureDirectory(new File(CortexStorage.maps(context), "Data"));
                MapStore ready = MapStore.get(context);
                ready.getWritableDatabase();
                handler.post(() -> {
                    if (!isDestroyed()) {
                        store = ready;
                        buildScreen(state);
                    }
                });
            } catch (IOException | SQLiteException failure) {
                handler.post(() -> {
                    if (!isDestroyed()) {
                        progress.setText("Cortex could not open map data. Tap to retry.");
                        progress.setOnClickListener(view -> recreate());
                    }
                });
            }
        });
    }

    private void buildScreen(Bundle state) {
        MapLibre.getInstance(this);
        selectedTrack = state == null ? 0 : state.getLong("selected_track");
        playbackSpeed = state == null ? 10 : state.getInt("playback_speed", 10);
        centered = state != null && state.getBoolean("map_centered");
        waypointGroup = state == null ? 0 : state.getLong("waypoint_group");

        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setBackgroundColor(0xFF0F1514);
        ViewCompat.setOnApplyWindowInsetsListener(content, (target, insets) -> {
            var bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
            target.setPadding(bars.left + dp(12), bars.top, bars.right + dp(12), bars.bottom + dp(6));
            return insets;
        });

        LinearLayout header = row(content);
        Button back = new Button(this);
        back.setText("Back");
        back.setOnClickListener(button -> finish());
        header.addView(back);
        TextView title = label("Maps & GPS", 22);
        header.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        importButton = button(header, "Import PMTiles", this::chooseArchive);

        mapStatus = label("Import a PMTiles map to see offline coverage.", 13);
        content.addView(mapStatus);
        view = new MapView(this);
        view.setId(View.generateViewId());
        content.addView(view, new LinearLayout.LayoutParams(-1, 0, 1));
        view.onCreate(state == null ? null : state.getBundle("map"));
        view.addOnDidFailLoadingMapListener(error -> {
            if (archive != null) {
                mapStatus.setText("Could not display this offline map. Try another PMTiles archive.");
            }
        });
        view.getMapAsync(ready -> {
            map = ready;
            map.getUiSettings().setCompassEnabled(true);
            map.addOnMapLongClickListener(point -> {
                nameWaypoint(point);
                return true;
            });
            loadStyle(state == null);
        });

        LinearLayout tools = row(content);
        button(tools, "Save pin", () -> {
            if (map != null) {
                nameWaypoint(map.getCameraPosition().target);
            }
        });
        button(tools, "Waypoints", () -> openCollections(false));
        recordButton = button(tools, "Record GPS", this::toggleRecording);
        button(tools, "Tracks", this::showTracks);
        LinearLayout gpsTools = row(content);
        libraryButton = button(gpsTools, "Map library", this::showLibrary);
        button(gpsTools, "Live GPS", () -> startActivity(new Intent(this, GpsToolsActivity.class)));
        button(gpsTools, "Car Finder", () -> startActivityForResult(
            new Intent(this, GpsToolsActivity.class).putExtra(GpsToolsActivity.CAR_MODE, true), CAR_FINDER));
        pauseRecordingButton = button(gpsTools, "Pause GPS", () -> TrackRecorder.togglePause(this));
        pauseRecordingButton.setVisibility(View.GONE);
        LinearLayout dataTools = row(content);
        button(dataTools, "Saved places", () -> openCollections(true));
        button(dataTools, "GPX files", () -> startActivity(new Intent(this, GpxExchangeActivity.class)));
        button(dataTools, "Search", () -> startActivityForResult(new Intent(this, OfflineSearchActivity.class), OFFLINE_SEARCH));
        guideTrackButton = button(dataTools, "Guide track", this::chooseRouteDirection);

        guidancePanel = new LinearLayout(this);
        guidancePanel.setOrientation(LinearLayout.VERTICAL);
        guidanceStatus = label("", 15);
        guidanceStatus.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        guidancePanel.addView(guidanceStatus);
        LinearLayout navigationActions = row(guidancePanel);
        guideCenterButton = button(navigationActions, "Center GPS", this::guidanceCenterAction);
        startRouteButton = button(navigationActions, "Start route guidance", this::routeAction);
        stopGuideButton = button(navigationActions, "Stop guidance", this::stopGuidance);
        content.addView(guidancePanel);
        guidance = new GuidanceController(this, this::refreshGuidance);
        trackStatus = label("Long-press the map to save a waypoint.", 13);
        content.addView(trackStatus);

        LinearLayout playback = row(content);
        playbackControls = playback;
        playButton = new Button(this);
        playButton.setText("Play");
        playButton.setOnClickListener(button -> togglePlayback());
        playback.addView(playButton);
        playbackRateButton = new Button(this);
        playbackRateButton.setOnClickListener(button -> choosePlaybackSpeed());
        playback.addView(playbackRateButton);
        timeline = new SeekBar(this);
        timeline.setContentDescription("Track position");
        timeline.setMax(SEEK_STEPS);
        timeline.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onStartTrackingTouch(SeekBar bar) { pausePlayback(); }
            @Override public void onStopTrackingTouch(SeekBar bar) {}
            @Override public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                if (fromUser && !route.isEmpty()) {
                    seek(duration() * progress / SEEK_STEPS, true);
                }
            }
        });
        playback.addView(timeline, new LinearLayout.LayoutParams(0, -2, 1));
        setContentView(content);
        refreshPlaybackControls();
        restoreGuidance(state);
        if (pendingSearchResult != null) {
            handleSearchResult(pendingSearchResult);
            pendingSearchResult = null;
        }
        if (pendingRouteResult != null) {
            showCalculatedRoute(pendingRouteResult);
            pendingRouteResult = null;
        }
        refreshGuidance();
        if (started) {
            startMapView();
        }
        if (resumed) {
            view.onResume();
            guidance.resume();
            updateView();
        }
        readArchive(pendingArchive);
        pendingArchive = null;
    }

    private void chooseArchive() {
        Intent picker = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
        try {
            startActivityForResult(picker, PICK_ARCHIVE);
        } catch (android.content.ActivityNotFoundException unavailable) {
            message("No Android document picker is available.");
        }
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == PICK_ARCHIVE && result == RESULT_OK && data != null && data.getData() != null) {
            if (view == null) {
                pendingArchive = data.getData();
            } else {
                readArchive(data.getData());
            }
        } else if (request == OFFLINE_SEARCH && result == RESULT_OK && data != null) {
            if (guidance == null) {
                pendingSearchResult = data;
            } else {
                handleSearchResult(data);
            }
        } else if (request == OFFLINE_ROUTE && result == RESULT_OK && data != null) {
            if (guidance == null) {
                pendingRouteResult = data.getExtras();
            } else {
                showCalculatedRoute(data.getExtras());
            }
        } else if ((request == CAR_FINDER || request == COLLECTIONS) && result == RESULT_OK && data != null) {
            if (data.hasExtra(CollectionsActivity.MAP_GROUP)) {
                waypointGroup = data.getLongExtra(CollectionsActivity.MAP_GROUP, 0);
            }
            if (data.hasExtra(CollectionsActivity.LATITUDE) && data.hasExtra(CollectionsActivity.LONGITUDE)) {
                pendingFocus = new LatLng(data.getDoubleExtra(CollectionsActivity.LATITUDE, 0),
                    data.getDoubleExtra(CollectionsActivity.LONGITUDE, 0));
                focusPendingLocation();
            }
        }
    }

    private void handleSearchResult(Intent data) {
        double lat = data.getDoubleExtra(CollectionsActivity.LATITUDE, 0);
        double lon = data.getDoubleExtra(CollectionsActivity.LONGITUDE, 0);
        waypointGroup = data.getLongExtra(CollectionsActivity.MAP_GROUP, waypointGroup);
        pendingFocus = new LatLng(lat, lon);
        focusPendingLocation();
        if (data.getBooleanExtra(OfflineSearchActivity.ROUTE, false)) {
            startActivityForResult(new Intent(this, OfflineRoutingActivity.class)
                .putExtra(OfflineRoutingActivity.TARGET_NAME, data.getStringExtra(OfflineSearchActivity.NAME))
                .putExtra(CollectionsActivity.LATITUDE, lat).putExtra(CollectionsActivity.LONGITUDE, lon), OFFLINE_ROUTE);
        } else if (data.getBooleanExtra(OfflineSearchActivity.GUIDE, false)) {
            startGuidance(data.getStringExtra(OfflineSearchActivity.NAME),
                new GuidanceGeometry.Position(lat, lon), 0, false, null, true);
        }
    }

    private void openCollections(boolean places) {
        Intent intent = new Intent(this, CollectionsActivity.class).putExtra(CollectionsActivity.SAVED_PLACES, places)
            .putExtra(CollectionsActivity.MAP_GROUP, waypointGroup);
        if (map != null) {
            LatLng point = map.getCameraPosition().target;
            intent.putExtra(CollectionsActivity.LATITUDE, point.getLatitude())
                .putExtra(CollectionsActivity.LONGITUDE, point.getLongitude());
        }
        startActivityForResult(intent, COLLECTIONS);
    }

    private void readArchive(android.net.Uri uri) {
        updateArchive(() -> uri == null ? OfflineMap.load(getApplicationContext())
            : OfflineMap.importArchive(getApplicationContext(), uri), uri != null, uri != null ? "Importing offline map…" : null);
    }

    @FunctionalInterface private interface ArchiveAction {
        OfflineMap run() throws IOException, JSONException;
    }

    private void updateArchive(ArchiveAction action, boolean focusArchive, String progress) {
        importing = true;
        importButton.setEnabled(false);
        libraryButton.setEnabled(false);
        if (progress != null) {
            mapStatus.setText(progress);
        }
        ARCHIVE_IO.execute(() -> {
            try {
                OfflineMap loaded = action.run();
                handler.post(() -> {
                    if (isDestroyed()) {
                        return;
                    }
                    importing = false;
                    importButton.setEnabled(true);
                    libraryButton.setEnabled(true);
                    archive = loaded;
                    loadStyle(focusArchive || !centered);
                });
            } catch (IOException | JSONException | SecurityException failure) {
                handler.post(() -> {
                    if (!isDestroyed()) {
                        importing = false;
                        importButton.setEnabled(true);
                        libraryButton.setEnabled(true);
                        mapStatus.setText(mapStatusText());
                        message(failure instanceof IOException && failure.getMessage() != null
                            ? failure.getMessage() : "Cortex could not read the PMTiles archive.");
                    }
                });
            }
        });
    }

    private void showLibrary() {
        libraryButton.setEnabled(false);
        importButton.setEnabled(false);
        ARCHIVE_IO.execute(() -> {
            try {
                List<OfflineMap> maps = OfflineMap.library(getApplicationContext());
                handler.post(() -> {
                    if (!isDestroyed()) {
                        libraryButton.setEnabled(!importing);
                        importButton.setEnabled(!importing);
                        displayLibrary(maps);
                    }
                });
            } catch (IOException failure) {
                handler.post(() -> {
                    if (!isDestroyed()) {
                        libraryButton.setEnabled(!importing);
                        importButton.setEnabled(!importing);
                        message("Cortex could not open the offline map library.");
                    }
                });
            }
        });
    }

    private void displayLibrary(List<OfflineMap> maps) {
        String[] names = new String[maps.size()];
        for (int i = 0; i < names.length; i++) {
            OfflineMap item = maps.get(i);
            names[i] = (archive != null && archive.file().equals(item.file()) ? "Active · " : "") + item.title();
        }
        AlertDialog.Builder library = new AlertDialog.Builder(this).setTitle("Offline map library")
            .setPositiveButton("Import PMTiles", (dialog, which) -> chooseArchive()).setNegativeButton("Close", null)
            .setNeutralButton("Routing packs", (dialog, which) -> startActivity(new Intent(this, OfflineRoutingActivity.class)));
        if (maps.isEmpty()) {
            library.setMessage("Import a raster or vector PMTiles archive to start your library.");
        } else {
            library.setItems(names, (dialog, index) -> mapDetails(maps.get(index)));
        }
        library.show();
    }

    private void mapDetails(OfflineMap item) {
        String details = String.format(Locale.getDefault(), "%s · Zoom %d–%d\n%s\nCenter %.4f, %.4f",
            item.vector() ? "Vector" : "Raster", item.minZoom(), item.maxZoom(),
            Formatter.formatFileSize(this, item.file().length()), item.center().getLatitude(), item.center().getLongitude());
        if (!item.attribution().isEmpty()) {
            details += "\n" + Html.fromHtml(item.attribution(), Html.FROM_HTML_MODE_LEGACY).toString().trim();
        }
        new AlertDialog.Builder(this).setTitle(item.title()).setMessage(details)
            .setPositiveButton("Use map", (dialog, which) -> updateArchive(
                () -> OfflineMap.select(getApplicationContext(), item), true, "Opening offline map…"))
            .setNeutralButton("Remove", (dialog, which) -> new AlertDialog.Builder(this)
                .setTitle("Remove offline map?").setMessage(item.title()).setNegativeButton("Cancel", null)
                .setPositiveButton("Remove", (confirm, choice) -> updateArchive(
                    () -> OfflineMap.remove(getApplicationContext(), item), false, "Removing offline map…")).show())
            .setNegativeButton("Close", null).show();
    }

    private CharSequence mapStatusText() {
        if (archive == null) {
            return "Import a PMTiles map to see offline coverage.";
        }
        String credit = Html.fromHtml(archive.attribution(), Html.FROM_HTML_MODE_LEGACY).toString().trim();
        return credit.isEmpty() || credit.equals(archive.title()) ? archive.title() : archive.title() + " · " + credit;
    }

    private void loadStyle(boolean focusArchive) {
        if (map == null || importing) {
            return;
        }
        try {
            map.setStyle(MapStyle.build(archive), style -> {
                mapStatus.setText(mapStatusText());
                displayCollections(style);
                MapStyle.parking(style, store.parking());
                renderRoute(style);
                if (guidance != null) {
                    MapStyle.guidanceRoute(style, visibleGuidanceRoute());
                    renderGuidancePosition(style);
                }
                if (focusArchive && archive != null) {
                    center(archive.center(), archive.zoom());
                    centered = true;
                }
                focusPendingLocation();
                fitCalculatedPreview();
            });
        } catch (JSONException unsupported) {
            mapStatus.setText("Cortex could not style this PMTiles archive.");
        }
    }

    private void focusPendingLocation() {
        if (pendingFocus != null && map != null) {
            center(pendingFocus, 16);
            if (!importing) {
                pendingFocus = null;
            }
        }
    }

    private void nameWaypoint(LatLng position) {
        EditText name = new EditText(this);
        name.setSingleLine(true);
        name.setHint("Waypoint name");
        name.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(120)});
        LinearLayout fields = new LinearLayout(this);
        fields.setOrientation(LinearLayout.VERTICAL);
        fields.setPadding(dp(18), 0, dp(18), 0);
        fields.addView(name);
        fields.addView(CollectionsActivity.label(this, "Waypoint group", 14));
        List<MapStore.Group> groups = store.groups();
        var picker = CollectionsActivity.groupPicker(this, groups, waypointGroup == 0 ? MapStore.DEFAULT_GROUP : waypointGroup);
        fields.addView(picker);
        new AlertDialog.Builder(this).setTitle("Save waypoint").setView(fields).setNegativeButton("Cancel", null)
            .setPositiveButton("Save", (dialog, which) -> {
                String value = name.getText().toString().trim();
                long group = groups.get(picker.getSelectedItemPosition()).id();
                try {
                    store.saveWaypoint(new MapStore.Waypoint(0, group, value.isEmpty() ? "Waypoint" : value,
                        position.getLatitude(), position.getLongitude(), System.currentTimeMillis(), null, ""));
                    if (waypointGroup != 0) {
                        waypointGroup = group;
                    }
                    if (map != null) {
                        map.getStyle(this::displayCollections);
                    }
                } catch (SQLiteException error) {
                    message("Cortex could not save this waypoint.");
                }
            }).show();
    }

    private void displayCollections(Style style) {
        if (waypointGroup != 0 && store.groups().stream().noneMatch(group -> group.id() == waypointGroup)) {
            waypointGroup = 0;
        }
        MapStyle.waypoints(style, store.waypoints(waypointGroup));
        MapStyle.places(style, store.places(false, ""));
    }

    private void toggleRecording() {
        if (TrackRecorder.activeTrack() != 0) {
            stopService(new Intent(this, TrackRecorder.class));
            return;
        }
        if (!TrackRecorder.hasPreciseLocation(this)) {
            requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION},
                LOCATION_PERMISSION);
        } else {
            prepareRecording();
        }
    }

    private void prepareRecording() {
        if (!getSystemService(LocationManager.class).isProviderEnabled(LocationManager.GPS_PROVIDER)) {
            message("Turn on device location to record a GPS track.");
            return;
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED &&
            !getPreferences(MODE_PRIVATE).getBoolean("asked_notifications", false)) {
            getPreferences(MODE_PRIVATE).edit().putBoolean("asked_notifications", true).apply();
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, NOTIFICATION_PERMISSION);
        } else {
            startRecording();
        }
    }

    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(request, permissions, results);
        if (request == LOCATION_PERMISSION) {
            if (TrackRecorder.hasPreciseLocation(this)) {
                prepareRecording();
            } else {
                message("Enable precise location permission for Cortex to record GPS tracks.");
            }
        } else if (request == NOTIFICATION_PERMISSION) {
            startRecording();
        } else if (request == GUIDANCE_PERMISSION && guidance != null) {
            guidance.attemptLocation();
        }
    }

    private void chooseRouteDirection() {
        if (selectedTrack == 0 || route.size() < 2) {
            return;
        }
        long track = selectedTrack;
        new AlertDialog.Builder(this).setTitle("Follow saved track")
            .setItems(new String[]{"Forward", "Reverse"}, (dialog, direction) -> guideTrack(track, direction == 1, true))
            .setNegativeButton("Cancel", null).show();
    }

    private void guideTrack(long track, boolean reverse, boolean prompt) {
        List<MapStore.Fix> fixes = store.fixes(track);
        TrackTimeline timeline = new TrackTimeline(fixes, store.isImportedTrack(track));
        List<List<GuidanceGeometry.Position>> paths = new java.util.ArrayList<>();
        for (TrackTimeline.Segment segment : timeline.segments) {
            List<GuidanceGeometry.Position> points = new java.util.ArrayList<>();
            for (int i = segment.start(); i < segment.end(); i++) {
                MapStore.Fix point = fixes.get(i);
                points.add(new GuidanceGeometry.Position(point.latitude(), point.longitude()));
            }
            paths.add(points);
        }
        GuidanceGeometry.Route plan = new GuidanceGeometry.Route(paths, reverse);
        if (!plan.usable()) {
            if (prompt) {
                message("This track needs two distinct points in a continuous segment for guidance.");
            }
            return;
        }
        String title = store.tracks().stream().filter(item -> item.id() == track)
            .findFirst().map(MapStore.Track::title).orElse("Saved track");
        startGuidance(title, plan.destination(), track, reverse, plan, prompt);
    }

    private void startGuidance(String name, GuidanceGeometry.Position destination, long track, boolean reverse,
                               GuidanceGeometry.Route route, boolean prompt) {
        pausePlayback();
        if (calculatedPreview != null && route != calculatedPreview.route()) {
            calculatedPreview = null;
        }
        guidedTrack = track;
        guidanceReverse = reverse;
        centerFirstGuidanceFix = true;
        guidance.guide(name == null ? "Destination" : name, destination, route);
        refreshGuidance();
        updateGuidanceRoute();
        if (prompt && !guidance.hasPermission()) {
            requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION},
                GUIDANCE_PERMISSION);
        }
    }

    private void restoreGuidance(Bundle state) {
        if (state != null && state.containsKey("calculated_preview")) {
            showCalculatedRoute(state.getBundle("calculated_preview"));
            if (calculatedPreview != null && state.getBoolean("calculated_following")) {
                startCalculatedGuidance();
            }
            return;
        }
        if (state == null || !state.containsKey("guidance_name")) {
            return;
        }
        long track = state.getLong("guidance_track");
        if (track != 0) {
            guideTrack(track, state.getBoolean("guidance_reverse"), false);
        } else {
            startGuidance(state.getString("guidance_name"),
                new GuidanceGeometry.Position(state.getDouble("guidance_lat"), state.getDouble("guidance_lon")),
                0, false, null, false);
        }
    }

    private void stopGuidance() {
        calculatedPreview = null;
        guidance.stop();
        guidedTrack = 0;
        updateGuidanceRoute();
    }

    private void guidanceCenterAction() {
        if (!guidance.hasPermission()) {
            requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION},
                GUIDANCE_PERMISSION);
        } else if (!guidance.gpsEnabled()) {
            try {
                startActivity(new Intent(android.provider.Settings.ACTION_LOCATION_SOURCE_SETTINGS));
            } catch (android.content.ActivityNotFoundException unavailable) {
                message("Enable location in Android Settings.");
            }
        } else {
            centerOnGuidanceFix();
        }
    }

    private void centerOnGuidanceFix() {
        GuidanceGeometry.Position position = guidance.current();
        if (position != null && map != null) {
            centerFirstGuidanceFix = false;
            pendingFocus = new LatLng(Math.max(-85.05, Math.min(85.05, position.latitude())), position.longitude());
            focusPendingLocation();
        }
    }

    private void refreshGuidance() {
        boolean guiding = guidance.active();
        boolean previewing = !guiding && calculatedPreview != null;
        boolean finalApproach = canGuideToPin();
        guidancePanel.setVisibility(guiding || previewing ? View.VISIBLE : View.GONE);
        playbackControls.setVisibility(guiding || previewing ? View.GONE : View.VISIBLE);
        guideCenterButton.setVisibility(guiding ? View.VISIBLE : View.GONE);
        startRouteButton.setVisibility(previewing || finalApproach ? View.VISIBLE : View.GONE);
        startRouteButton.setText(finalApproach ? "Guide to pin" : "Start route guidance");
        stopGuideButton.setText(previewing ? "Clear route" : "Stop guidance");
        if (previewing) {
            Bundle details = calculatedPreview.result();
            guidanceStatus.setText("Route to " + details.getString(OfflineRoutingActivity.TARGET_NAME) + "\n"
                + routeDistance(details.getDouble(OfflineRoutingActivity.DISTANCE)) + " · "
                + details.getString(OfflineRoutingActivity.PROFILE) + " · " + details.getString(OfflineRoutingActivity.PACK)
                + (details.containsKey(OfflineRoutingActivity.DURATION) ? " · "
                    + (details.getLong(OfflineRoutingActivity.DURATION) + 59) / 60 + " min" : "")
                + "\nGPS snap " + routeDistance(details.getDouble(OfflineRoutingActivity.ORIGIN_SNAP))
                + " · Destination snap " + routeDistance(details.getDouble(OfflineRoutingActivity.DESTINATION_SNAP)));
        }
        if (guiding) {
            String mode = guidance.route() == null ? "Direct to " : guidanceReverse ? "Reverse · " : "Following ";
            String status = finalApproach ? "Arrived at route endpoint · "
                + routeDistance(calculatedPreview.result().getDouble(OfflineRoutingActivity.DESTINATION_SNAP))
                + " from the pin." : guidance.status();
            guidanceStatus.setText(mode + guidance.name() + "\n" + status);
            boolean ready = guidance.hasPermission() && guidance.gpsEnabled();
            guideCenterButton.setText(ready ? "Center GPS" : "Enable GPS");
            guideCenterButton.setEnabled(!ready || guidance.current() != null);
            if (centerFirstGuidanceFix && guidance.current() != null) {
                centerOnGuidanceFix();
            }
        }
        if (map != null) {
            map.getStyle(this::renderGuidancePosition);
        }
    }

    private void updateGuidanceRoute() {
        if (map != null) {
            map.getStyle(style -> MapStyle.guidanceRoute(style, visibleGuidanceRoute()));
        }
    }

    private GuidanceGeometry.Route visibleGuidanceRoute() {
        return calculatedPreview == null ? guidance.route() : calculatedPreview.route();
    }

    private void renderGuidancePosition(Style style) {
        if (!guidance.active() && calculatedPreview != null) {
            MapStyle.guidancePosition(style, calculatedPreview.route().destination(), calculatedPreview.start(), null);
        } else {
            MapStyle.guidancePosition(style, guidance.target(), guidance.current(), guidance.aim());
        }
    }

    private record CalculatedPreview(Bundle result, GuidanceGeometry.Route route, GuidanceGeometry.Position start) {}

    private void showCalculatedRoute(Bundle result) {
        int[] values = result == null ? null : result.getIntArray(OfflineRoutingActivity.COORDINATES);
        if (values == null || values.length < 4 || values.length > 32_768 || values.length % 2 != 0) {
            message("Cortex could not display the calculated route.");
            return;
        }
        List<GuidanceGeometry.Position> points = new java.util.ArrayList<>(values.length / 2);
        for (int index = 0; index < values.length; index += 2) {
            points.add(new GuidanceGeometry.Position(values[index] / 1e7, values[index + 1] / 1e7));
        }
        GuidanceGeometry.Route plan = new GuidanceGeometry.Route(Collections.singletonList(points), false);
        if (!plan.usable()) {
            message("The calculated route has no usable path.");
            return;
        }
        pausePlayback();
        calculatedPreview = new CalculatedPreview(result, plan, points.get(0));
        pendingFocus = null;
        stopGuideButton.setText("Clear route");
        guidance.stop();
        updateGuidanceRoute();
        fitCalculatedPreview();
    }

    private void fitCalculatedPreview() {
        if (map == null || calculatedPreview == null || guidance.active()) {
            return;
        }
        double south = 85.05;
        double north = -85.05;
        double west = 180;
        double east = -180;
        for (GuidanceGeometry.Position point : calculatedPreview.route().paths().get(0)) {
            south = Math.min(south, point.latitude());
            north = Math.max(north, point.latitude());
            west = Math.min(west, point.longitude());
            east = Math.max(east, point.longitude());
        }
        if (east - west > 180 || south < -85.05 || north > 85.05
            || view.getWidth() <= dp(72) || view.getHeight() <= dp(72)) {
            GuidanceGeometry.Position start = calculatedPreview.start();
            center(new LatLng(Math.max(-85.05, Math.min(85.05, start.latitude())), start.longitude()), 14);
            return;
        }
        LatLngBounds bounds = new LatLngBounds.Builder()
            .include(new LatLng(Math.max(-85.05, south - .0001), Math.max(-180, west - .0001)))
            .include(new LatLng(Math.min(85.05, north + .0001), Math.min(180, east + .0001))).build();
        map.moveCamera(CameraUpdateFactory.newLatLngBounds(bounds, dp(32)));
    }

    private void startCalculatedGuidance() {
        if (calculatedPreview != null) {
            GuidanceGeometry.Route route = calculatedPreview.route();
            startGuidance(calculatedPreview.result().getString(OfflineRoutingActivity.TARGET_NAME),
                route.destination(), 0, false, route, true);
            guidance.setManeuvers(routeManeuvers(calculatedPreview));
        }
    }

    private static List<GuidanceController.Maneuver> routeManeuvers(CalculatedPreview preview) {
        int[] indices = preview.result().getIntArray(OfflineRoutingActivity.MANEUVER_INDICES);
        String[] text = preview.result().getStringArray(OfflineRoutingActivity.MANEUVER_TEXT);
        List<GuidanceController.Maneuver> result = new java.util.ArrayList<>();
        if (indices == null || text == null || indices.length != text.length) {
            return result;
        }
        List<GuidanceGeometry.Position> points = preview.route().paths().get(0);
        double distance = 0;
        int point = 0;
        for (int index = 0; index < indices.length; index++) {
            if (indices[index] < point || indices[index] >= points.size()) {
                return Collections.emptyList();
            }
            while (point < indices[index]) {
                distance += GuidanceGeometry.distance(points.get(point), points.get(point + 1));
                point++;
            }
            result.add(new GuidanceController.Maneuver(distance, text[index]));
        }
        return result;
    }

    private boolean canGuideToPin() {
        return calculatedPreview != null && guidance.active() && guidance.arrived()
            && calculatedPreview.result().getDouble(OfflineRoutingActivity.DESTINATION_SNAP) > 15;
    }

    private void routeAction() {
        if (canGuideToPin()) {
            Bundle route = calculatedPreview.result();
            startGuidance(route.getString(OfflineRoutingActivity.TARGET_NAME),
                new GuidanceGeometry.Position(route.getDouble(CollectionsActivity.LATITUDE),
                    route.getDouble(CollectionsActivity.LONGITUDE)), 0, false, null, true);
        } else {
            startCalculatedGuidance();
        }
    }

    private static String routeDistance(double meters) {
        return meters >= 1000 ? String.format(Locale.getDefault(), "%.2f km", meters / 1000)
            : String.format(Locale.getDefault(), "%.0f m", meters);
    }

    private void startRecording() {
        try {
            pausePlayback();
            selectedTrack = 0;
            setRoute(Collections.emptyList());
            awaitingRecording = true;
            startForegroundService(new Intent(this, TrackRecorder.class));
        } catch (IllegalStateException | SecurityException failure) {
            awaitingRecording = false;
            message("Open Maps & GPS and grant precise location before recording.");
        }
    }

    private void showTracks() {
        List<MapStore.Track> tracks = store.tracks();
        tracks.removeIf(track -> track.id() == TrackRecorder.activeTrack());
        if (tracks.isEmpty()) {
            message("No tracks saved yet.");
            return;
        }
        String[] options = new String[tracks.size()];
        for (int index = 0; index < options.length; index++) {
            MapStore.Track track = tracks.get(index);
            options[index] = track.title() + " · " + track.points() + " fixes";
        }
        new AlertDialog.Builder(this).setTitle("Recorded tracks").setItems(options, (dialog, index) -> {
            selectedTrack = tracks.get(index).id();
            setRoute(store.fixes(selectedTrack));
            seek(0, true);
        }).setNegativeButton("Close", null).show();
    }

    private void updateView() {
        handler.removeCallbacks(tick);
        long recording = TrackRecorder.activeTrack();
        int count = TrackRecorder.pointCount();
        if (recording != activeTrack || count != activeFixes || awaitingRecording) {
            boolean stopped = activeTrack != 0 && recording == 0;
            if (selectedTrack == 0 && recording != 0) {
                boolean firstFix = route.isEmpty() && count > 0;
                setRoute(store.fixes(recording));
                if (firstFix) {
                    center(fixPosition(route.get(0)), Math.max(14, map == null ? 0 : map.getCameraPosition().zoom));
                }
            }
            if (stopped && selectedTrack == 0 && !route.isEmpty()) {
                selectedTrack = activeTrack;
                setRoute(store.fixes(selectedTrack));
            }
            activeTrack = recording;
            activeFixes = count;
            awaitingRecording = false;
            refreshPlaybackControls();
        }
        recordButton.setText(recording == 0 ? "Record GPS" : "Stop GPS");
        pauseRecordingButton.setVisibility(recording == 0 ? View.GONE : View.VISIBLE);
        pauseRecordingButton.setText(TrackRecorder.paused() ? "Resume GPS" : "Pause GPS");
        if (playbackStarted >= 0) {
            long position = currentPlaybackPosition();
            seek(position, true);
            if (position == duration()) {
                pausePlayback();
            }
        }
        String status = TrackRecorder.status();
        if (recording != 0) {
            trackStatus.setText(status.isEmpty() ? "Recording · " + count + " fixes" : status);
        } else if (selectedTrack != 0 && !route.isEmpty()) {
            trackStatus.setText(trackSummary());
        } else {
            trackStatus.setText(status.isEmpty() ? "Long-press the map to save a waypoint." : status);
        }
        handler.postDelayed(tick, playbackStarted >= 0 ? 100 : 750);
    }

    private void setRoute(List<MapStore.Fix> points) {
        pausePlayback();
        route = points;
        trackTimeline = new TrackTimeline(points, selectedTrack != 0 && store.isImportedTrack(selectedTrack));
        playheadIndex = 0;
        playbackOffset = 0;
        displayedPlaybackPosition = 0;
        timeline.setProgress(0);
        if (map != null) {
            map.getStyle(this::renderRoute);
        }
        refreshPlaybackControls();
    }

    private void renderRoute(Style style) {
        MapStyle.track(style, route, trackTimeline.segments);
        MapStyle.playhead(style, route.isEmpty() ? null
            : route.get(selectedTrack == 0 ? route.size() - 1 : playheadIndex));
    }

    private long duration() { return trackTimeline.duration(); }

    private String trackSummary() {
        double distance = trackTimeline.distanceMeters;
        String length = distance >= 1_000
            ? String.format(Locale.getDefault(), "%.2f km", distance / 1_000)
            : String.format(Locale.getDefault(), "%.0f m", distance);
        long seconds = trackTimeline.recordedMillis / 1_000;
        String elapsed = seconds >= 60 ? (seconds / 60) + " min " + (seconds % 60) + " s" : seconds + " s";
        int gaps = Math.max(0, trackTimeline.segments.size() - 1);
        String summary = length + " · " + elapsed + " recorded · " + route.size() + " fixes";
        if (gaps > 0) {
            summary += " · " + gaps + (gaps == 1 ? " gap" : " gaps");
        }
        if (duration() > 0) {
            summary += "\nPlayback " + playbackTime(displayedPlaybackPosition) + " / " + playbackTime(duration());
        }
        MapStore.Fix fix = route.get(playheadIndex);
        if (fix.altitude() != null || fix.speed() != null || fix.accuracy() != null) {
            StringBuilder sample = new StringBuilder(summary).append("\nCurrent playback fix");
            if (fix.speed() != null) {
                sample.append(String.format(Locale.getDefault(), " · %.1f km/h", fix.speed() * 3.6));
            }
            if (fix.altitude() != null) {
                sample.append(String.format(Locale.getDefault(), " · %.0f m alt", fix.altitude()));
            }
            if (fix.accuracy() != null) {
                sample.append(String.format(Locale.getDefault(), " · ±%.0f m", fix.accuracy()));
            }
            return sample.toString();
        }
        return summary;
    }

    private static String playbackTime(long millis) {
        long seconds = millis / 1_000;
        return String.format(Locale.getDefault(), "%d:%02d", seconds / 60, seconds % 60);
    }

    private void seek(long position, boolean follow) {
        if (route.isEmpty()) {
            return;
        }
        int next = trackTimeline.pointAt(position);
        displayedPlaybackPosition = position;
        if (playbackStarted < 0) {
            playbackOffset = position;
        }
        timeline.setProgress(duration() == 0 ? 0 : (int) (position * SEEK_STEPS / duration()));
        if (map != null && (next != playheadIndex || follow && playbackStarted < 0)) {
            MapStore.Fix fix = route.get(next);
            map.getStyle(style -> MapStyle.playhead(style, fix));
            if (follow) {
                center(fixPosition(fix), Math.max(13, map.getCameraPosition().zoom));
            }
        }
        playheadIndex = next;
    }

    private void togglePlayback() {
        if (playbackStarted >= 0) {
            pausePlayback();
        } else if (duration() > 0) {
            if (playbackOffset >= duration()) {
                seek(0, true);
            }
            playbackStarted = SystemClock.elapsedRealtime();
            refreshPlaybackControls();
            updateView();
        }
    }

    private void pausePlayback() {
        if (playbackStarted >= 0) {
            playbackOffset = currentPlaybackPosition();
            playbackStarted = -1;
        }
        if (playButton != null) {
            refreshPlaybackControls();
        }
    }

    private long currentPlaybackPosition() {
        return Math.min(duration(), playbackOffset + (SystemClock.elapsedRealtime() - playbackStarted) * playbackSpeed);
    }

    private void choosePlaybackSpeed() {
        String[] options = new String[PLAYBACK_SPEEDS.length];
        int selected = 0;
        for (int index = 0; index < options.length; index++) {
            options[index] = PLAYBACK_SPEEDS[index] + "×";
            if (PLAYBACK_SPEEDS[index] == playbackSpeed) {
                selected = index;
            }
        }
        new AlertDialog.Builder(this).setTitle("Playback speed").setSingleChoiceItems(options, selected, (dialog, which) -> {
            if (playbackStarted >= 0) {
                playbackOffset = currentPlaybackPosition();
                playbackStarted = SystemClock.elapsedRealtime();
            }
            playbackSpeed = PLAYBACK_SPEEDS[which];
            refreshPlaybackControls();
            dialog.dismiss();
        }).setNegativeButton("Close", null).show();
    }

    private void refreshPlaybackControls() {
        boolean canPlay = selectedTrack != 0 && duration() > 0;
        guideTrackButton.setVisibility(selectedTrack != 0 && route.size() >= 2 ? View.VISIBLE : View.GONE);
        playButton.setEnabled(canPlay);
        playButton.setText(playbackStarted < 0 ? "Play" : "Pause");
        playbackRateButton.setText(playbackSpeed + "×");
        playbackRateButton.setContentDescription("Playback speed " + playbackSpeed + " times");
        playbackRateButton.setEnabled(canPlay);
        timeline.setEnabled(canPlay);
    }

    private void center(LatLng target, double zoom) {
        if (map != null) {
            map.moveCamera(CameraUpdateFactory.newCameraPosition(
                new CameraPosition.Builder().target(target).zoom(zoom).build()));
        }
    }

    private static LatLng fixPosition(MapStore.Fix fix) { return new LatLng(fix.latitude(), fix.longitude()); }
    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
    private void message(String text) { Toast.makeText(this, text, Toast.LENGTH_LONG).show(); }

    private TextView label(String text, int size) {
        TextView label = new TextView(this);
        label.setTextColor(0xFFF2F6EF);
        label.setTextSize(size);
        label.setText(text);
        label.setPadding(dp(4), dp(6), dp(4), dp(6));
        return label;
    }

    private LinearLayout row(LinearLayout parent) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(android.view.Gravity.CENTER_VERTICAL);
        parent.addView(row, new LinearLayout.LayoutParams(-1, -2));
        return row;
    }

    private Button button(LinearLayout parent, String text, Runnable action) {
        Button button = new Button(this);
        button.setText(text);
        button.setAllCaps(false);
        button.setOnClickListener(view -> action.run());
        parent.addView(button, new LinearLayout.LayoutParams(0, -2, 1));
        return button;
    }

    @Override protected void onStart() {
        super.onStart();
        started = true;
        if (view != null) {
            startMapView();
        }
    }

    private void startMapView() {
        view.onStart();
        if (selectedTrack != 0 && route.isEmpty()) {
            setRoute(store.fixes(selectedTrack));
        }
    }

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        if (view != null) {
            view.onResume();
            guidance.resume();
            if (map != null) {
                map.getStyle(style -> {
                    displayCollections(style);
                    MapStyle.parking(style, store.parking());
                });
            }
            updateView();
        }
    }

    @Override protected void onPause() {
        resumed = false;
        handler.removeCallbacks(tick);
        pausePlayback();
        if (view != null) {
            guidance.pause();
            view.onPause();
        }
        super.onPause();
    }

    @Override protected void onStop() {
        started = false;
        if (view != null) {
            view.onStop();
        }
        super.onStop();
    }

    @Override protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        if (view != null) {
            view.onDestroy();
        }
        super.onDestroy();
    }

    @Override public void onLowMemory() {
        super.onLowMemory();
        if (view != null) {
            view.onLowMemory();
        }
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        Bundle mapState = new Bundle();
        if (view != null) {
            view.onSaveInstanceState(mapState);
        }
        state.putBundle("map", mapState);
        state.putLong("selected_track", selectedTrack);
        state.putInt("playback_speed", playbackSpeed);
        state.putBoolean("map_centered", centered);
        state.putLong("waypoint_group", waypointGroup);
        if (calculatedPreview != null) {
            state.putBundle("calculated_preview", calculatedPreview.result());
            state.putBoolean("calculated_following", guidance.active());
        }
        if (guidance != null && guidance.active()) {
            state.putString("guidance_name", guidance.name());
            state.putDouble("guidance_lat", guidance.target().latitude());
            state.putDouble("guidance_lon", guidance.target().longitude());
            state.putLong("guidance_track", guidedTrack);
            state.putBoolean("guidance_reverse", guidanceReverse);
        }
    }
}
