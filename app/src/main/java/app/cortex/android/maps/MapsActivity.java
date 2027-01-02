package app.cortex.android.maps;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.database.sqlite.SQLiteException;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.location.LocationManager;
import android.location.Location;
import android.location.LocationListener;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.Html;
import android.view.View;
import android.view.Gravity;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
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
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.stream.Collectors;

import static app.cortex.android.maps.MapLayers.Layer.*;

public final class MapsActivity extends Activity {
    static final String SELECTED_TRACK = "selected_track";
    private static final String SHOW_POSITION = "app.cortex.android.maps.SHOW_POSITION";
    private static final int PICK_ARCHIVE = 1;
    private static final int CAR_FINDER = 4;
    private static final int COLLECTIONS = 5;
    private static final int OFFLINE_SEARCH = 6;
    private static final int GUIDANCE_PERMISSION = 7;
    private static final int OFFLINE_ROUTE = 8;
    private static final int MAP_LOCATION_PERMISSION = 9;
    private static final int[] PLAYBACK_SPEEDS = {5, 10, 20, 50, 100, 250};
    private static final int SEEK_STEPS = 1_000;
    private static final ExecutorService ARCHIVE_IO = Executors.newSingleThreadExecutor();
    private static final ExecutorService TRACK_LAYER_IO = Executors.newSingleThreadExecutor();

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable tick = this::updateView;
    private MapStore store;
    private MapLayers layers;
    private final MapVectorLabels vectorLabels = new MapVectorLabels();
    private final Runnable refreshVectorLabels = this::updateVectorLabels;
    private List<MapSampling.Slice> savedLayer = List.of();
    private List<MapSampling.Slice> liveLayer = List.of();
    private List<MapSampling.Sample> playbackSamples = List.of();
    private List<MapSampling.Sample> layerPlayback = List.of();
    private boolean playingLayers;
    private boolean playheadVisible;
    private int layerMarkerCount;
    private Button searchControl;
    private Button destinationControl;
    private Button recenterControl;
    private View zoomControls;
    private LatLng destinationPin;
    private java.util.function.Consumer<LatLng> mapPicker;
    private int layerRevision;
    private long renderedLiveTrack;
    private int renderedLiveCount;
    private boolean liveSampling;
    private boolean watchingLocation;
    private boolean centerNextFix;
    private boolean followGps;
    private MapStore.Parking livePosition;
    private MapStore.Parking lastPosition;
    private Location latestMapFix;
    private final LocationListener mapLocationListener = new LocationListener() {
        @Override public void onLocationChanged(Location location) {
            onMapFix(location);
        }

        @Override public void onProviderDisabled(String provider) {
            latestMapFix = null;
            if (map != null) {
                map.getStyle(MapsActivity.this::renderLocation);
            }
        }

        @Override public void onProviderEnabled(String provider) {}

        @Override public void onStatusChanged(String provider, int status, Bundle extras) {}
    };
    private AlertDialog stationaryPrompt;
    private MapView view;
    private MapLibreMap map;
    private OfflineMap archive;
    private OfflineTileSet offlineTiles;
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
    private LinearLayout recordingControls;
    private TextView guidanceStatus;
    private GuidanceController guidance;
    private TextView mapStatus;
    private TextView mapPosition;
    private TextView trackStatus;
    private SeekBar timeline;
    private SeekBar zoomSlider;
    private boolean importing;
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
    private long waypointSession;
    private long waypointGroup;
    private long guidedTrack;
    private boolean guidanceReverse;
    private boolean centerFirstGuidanceFix;
    private Intent pendingSearchResult;
    private Bundle pendingRouteResult;
    private CalculatedPreview calculatedPreview;
    private android.net.Uri pendingArchive;
    private String entryAction;

    static void returnToMap(Activity source, Intent position) {
        if (source.getCallingActivity() != null) {
            source.setResult(RESULT_OK, position);
        } else {
            source.startActivity(position.setClass(source, MapsActivity.class).setAction(SHOW_POSITION));
        }
        source.finish();
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        entryAction = state == null ? getIntent().getAction() : state.getString("entry_action");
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
        layers = new MapLayers(this);
        lastPosition = store.lastPosition();
        TrackArchive.recover(this);
        selectedTrack = state == null ? getIntent().getLongExtra(SELECTED_TRACK, 0) : state.getLong(SELECTED_TRACK);
        if (state == null && selectedTrack != 0) {
            MapStore.Fix first = store.firstFix(selectedTrack);
            if (first != null) {
                pendingFocus = fixPosition(first);
            }
        }
        playbackSpeed = state == null ? 10 : state.getInt("playback_speed_tenths", 10);
        if (state != null && state.containsKey("destination_lat")) {
            destinationPin = new LatLng(state.getDouble("destination_lat"), state.getDouble("destination_lon"));
        }
        followGps = mapOption("follow");
        centered = state != null && state.getBoolean("map_centered");
        waypointGroup = state == null ? 0 : state.getLong("waypoint_group");
        waypointSession = state == null ? getIntent().getLongExtra(WaypointSessions.EXTRA_SESSION, 0)
            : state.getLong(WaypointSessions.EXTRA_SESSION);
        if (state == null && waypointSession != 0) {
            pendingFocus = new LatLng(getIntent().getDoubleExtra(CollectionsActivity.LATITUDE, 0),
                getIntent().getDoubleExtra(CollectionsActivity.LONGITUDE, 0));
        }

        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setBackgroundColor(0xFF101B1B);
        ViewCompat.setOnApplyWindowInsetsListener(content, (target, insets) -> {
            var bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
            target.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return insets;
        });

        view = new MapView(this);
        view.setId(View.generateViewId());
        FrameLayout canvas = new FrameLayout(this);
        content.addView(canvas, new LinearLayout.LayoutParams(-1, 0, 1));
        canvas.addView(view, new FrameLayout.LayoutParams(-1, -1));

        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        var headerPosition = new FrameLayout.LayoutParams(-1, -2, Gravity.TOP);
        headerPosition.setMargins(dp(12), dp(12), dp(12), 0);
        canvas.addView(header, headerPosition);
        header.addView(mapButton("‹", "Back to GPS tools", this::finish), new LinearLayout.LayoutParams(dp(48), dp(48)));
        LinearLayout badge = new LinearLayout(this);
        badge.setOrientation(LinearLayout.VERTICAL);
        badge.setGravity(Gravity.CENTER);
        badge.setBackground(floatingBackground(17));
        badge.setPadding(dp(9), dp(4), dp(9), dp(4));
        badge.setOnClickListener(button -> showLibrary());
        var badgeSize = new LinearLayout.LayoutParams(0, -2, 1);
        badgeSize.setMargins(dp(8), 0, dp(8), 0);
        header.addView(badge, badgeSize);
        mapPosition = label("Offline Maps", 13);
        mapPosition.setGravity(Gravity.CENTER);
        mapPosition.setTextColor(0xFFB8F6AC);
        mapPosition.setPadding(0, 0, 0, 0);
        badge.addView(mapPosition, new LinearLayout.LayoutParams(-1, -2));
        mapStatus = label("Import a PMTiles map", 12);
        mapStatus.setGravity(Gravity.CENTER);
        mapStatus.setPadding(0, 0, 0, 0);
        mapStatus.setMaxLines(2);
        mapStatus.setEllipsize(android.text.TextUtils.TruncateAt.END);
        badge.addView(mapStatus, new LinearLayout.LayoutParams(-1, -2));
        libraryButton = mapButton("Data", "Data", this::showDataMenu);
        header.addView(libraryButton, new LinearLayout.LayoutParams(dp(58), dp(48)));

        var searchPosition = new FrameLayout.LayoutParams(dp(124), dp(44), Gravity.TOP | Gravity.END);
        searchPosition.topMargin = dp(66);
        searchPosition.setMarginEnd(dp(70));
        searchControl = mapButton("Search", "Search", this::openSearch);
        searchControl.setBackground(floatingBackground(23, 0x80172A38));
        canvas.addView(searchControl, searchPosition);
        var destinationPlacement = new FrameLayout.LayoutParams(dp(48), dp(44), Gravity.TOP | Gravity.END);
        destinationPlacement.topMargin = dp(66);
        destinationPlacement.setMarginEnd(dp(12));
        destinationControl = mapButton("◇", "Destination", this::showDestinationMenu);
        destinationControl.setBackground(floatingBackground(23, 0x80172A38));
        canvas.addView(destinationControl, destinationPlacement);

        LinearLayout cameraActions = new LinearLayout(this);
        cameraActions.setOrientation(LinearLayout.VERTICAL);
        cameraActions.setGravity(Gravity.CENTER_HORIZONTAL);
        var cameraPlacement = new FrameLayout.LayoutParams(-2, -2, Gravity.END | Gravity.CENTER_VERTICAL);
        cameraPlacement.setMarginEnd(dp(12));
        canvas.addView(cameraActions, cameraPlacement);
        Button layersControl = mapButton("", "Layers", this::chooseLayers);
        var layersIcon = getDrawable(app.cortex.android.R.drawable.ic_map_layers);
        layersIcon.setBounds(0, 0, dp(26), dp(26));
        layersControl.setCompoundDrawables(null, layersIcon, null, null);
        layersControl.setPadding(0, dp(11), 0, 0);
        cameraActions.addView(layersControl, new LinearLayout.LayoutParams(dp(48), dp(48)));

        LinearLayout zoomPanel = new LinearLayout(this);
        zoomPanel.setOrientation(LinearLayout.VERTICAL);
        zoomControls = zoomPanel;
        cameraActions.addView(zoomPanel);
        cameraButton(zoomPanel, "+", "Zoom in", () -> zoom(1));
        FrameLayout zoomRail = new FrameLayout(this);
        zoomPanel.addView(zoomRail, new LinearLayout.LayoutParams(dp(48), dp(174)));
        zoomSlider = new SeekBar(this);
        zoomSlider.setMax(220);
        zoomSlider.setRotation(-90);
        zoomSlider.setContentDescription("Map zoom");
        zoomSlider.setProgressTintList(ColorStateList.valueOf(0xFF65D5EF));
        zoomSlider.setThumbTintList(ColorStateList.valueOf(0xFF65D5EF));
        zoomSlider.setProgressBackgroundTintList(ColorStateList.valueOf(0xA02F434F));
        zoomRail.addView(zoomSlider, new FrameLayout.LayoutParams(dp(174), dp(44), Gravity.CENTER));
        zoomSlider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onStartTrackingTouch(SeekBar bar) {}
            @Override public void onStopTrackingTouch(SeekBar bar) {}
            @Override public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                if (fromUser && map != null) {
                    map.moveCamera(CameraUpdateFactory.zoomTo(progress / 10.0));
                }
            }
        });
        cameraButton(zoomPanel, "−", "Zoom out", () -> zoom(-1));
        cameraButton(cameraActions, "N", "Reset map to north", this::northUp);

        playButton = mapButton("Play layers", "Play layers", this::togglePlayback);
        placeMapButton(canvas, playButton, Gravity.START | Gravity.BOTTOM, 12);
        recenterControl = mapButton("◎", "Center on current GPS", this::locate);
        placeMapButton(canvas, recenterControl,
            Gravity.CENTER_HORIZONTAL | Gravity.BOTTOM, 0);
        importButton = mapButton("☰", "Menu", this::showMapMenu);
        placeMapButton(canvas, importButton, Gravity.END | Gravity.BOTTOM, 12);
        view.onCreate(state == null ? null : state.getBundle("map"));
        view.addOnDidFailLoadingMapListener(error -> {
            if (archive != null) {
                mapStatus.setText("Could not display this offline map. Try another PMTiles archive.");
            }
        });
        view.getMapAsync(ready -> {
            map = ready;
            map.getUiSettings().setCompassEnabled(false);
            map.getUiSettings().setAttributionMargins(dp(12), 0, 0, dp(67));
            map.addOnCameraIdleListener(() -> {
                refreshMapPosition();
                scheduleVectorLabels();
            });
            map.addOnMapClickListener(point -> {
                if (mapPicker != null) {
                    var pick = mapPicker;
                    mapPicker = null;
                    pick.accept(point);
                    return true;
                }
                return showPersonalMapPin(point);
            });
            applyMapOptions();
            map.addOnMapLongClickListener(point -> {
                showLocationMenu(point);
                return true;
            });
            loadStyle(state == null);
        });

        LinearLayout gpsTools = row(content);
        recordingControls = gpsTools;
        recordButton = button(gpsTools, "Stop GPS", () -> {
            if (TrackRecorder.activeTrack() != 0) {
                TrackRecorder.stop(this);
            }
        });
        pauseRecordingButton = button(gpsTools, "Pause GPS", () -> TrackRecorder.togglePause(this));
        pauseRecordingButton.setVisibility(View.GONE);
        guideTrackButton = button(gpsTools, "Guide track", this::chooseRouteDirection);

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
        trackStatus = label("", 13);
        content.addView(trackStatus);

        LinearLayout playback = row(content);
        playbackControls = playback;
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
                if (fromUser && !currentSamples().isEmpty()) {
                    seek(duration() * progress / SEEK_STEPS, true);
                }
            }
        });
        playback.addView(timeline, new LinearLayout.LayoutParams(0, -2, 1));
        button(playback, "Stop", this::stopPlayback);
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
            watchLocation();
            updateView();
            runEntryAction();
        }
        refreshSavedLayer();
        readArchive(pendingArchive);
        pendingArchive = null;
    }

    private void cameraButton(LinearLayout parent, String text, String description, Runnable action) {
        Button control = mapButton(text, description, action);
        control.setTextSize(19);
        parent.addView(control, new LinearLayout.LayoutParams(dp(48), dp(48)));
    }

    private Button mapButton(String text, String description, Runnable action) {
        Button button = new Button(this);
        button.setText(text);
        button.setAllCaps(false);
        button.setContentDescription(description);
        button.setTextColor(0xFFF1F8FA);
        button.setTextSize(15);
        button.setMinWidth(dp(48));
        button.setMinimumWidth(dp(48));
        button.setPadding(dp(9), 0, dp(9), 0);
        button.setBackground(floatingBackground(24));
        button.setStateListAnimator(null);
        button.setOnClickListener(v -> action.run());
        return button;
    }

    private RippleDrawable floatingBackground(int radius) {
        return floatingBackground(radius, 0xCC172A38);
    }

    private RippleDrawable floatingBackground(int radius, int color) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(dp(radius));
        shape.setStroke(dp(1), 0x4479ADC5);
        return new RippleDrawable(ColorStateList.valueOf(0x4479D9F0), shape, null);
    }

    private void placeMapButton(FrameLayout canvas, Button button, int gravity, int margin) {
        var position = new FrameLayout.LayoutParams(-2, dp(48), gravity);
        position.setMargins(dp(margin), 0, dp(margin), dp(12));
        canvas.addView(button, position);
    }

    private void refreshMapPosition() {
        if (map == null || map.getCameraPosition().target == null) {
            return;
        }
        CameraPosition camera = map.getCameraPosition();
        LatLng point = camera.target;
        boolean coords = mapOption("coords");
        boolean level = mapOption("level");
        mapPosition.setVisibility(coords || level ? View.VISIBLE : View.GONE);
        String position = coords ? String.format(Locale.US, "%.5f, %.5f", point.getLatitude(), point.getLongitude()) : "";
        mapPosition.setText(position + (coords && level ? " · " : "")
            + (level ? String.format(Locale.US, "z%.0f", camera.zoom) : ""));
        zoomSlider.setProgress((int) Math.round(camera.zoom * 10));
    }

    private boolean showPersonalMapPin(LatLng point) {
        var touch = map.getProjection().toScreenLocation(point);
        int hit = dp(16);
        var features = map.queryRenderedFeatures(new android.graphics.RectF(
            touch.x - hit, touch.y - hit, touch.x + hit, touch.y + hit), "waypoints", "live-waypoints", "places");
        for (var feature : features) {
            if (feature.geometry() instanceof org.maplibre.geojson.Point pin && feature.hasProperty("name")) {
                String name = feature.getStringProperty("name");
                new AlertDialog.Builder(this).setTitle(name).setMessage(String.format(Locale.US, "%.6f, %.6f",
                    pin.latitude(), pin.longitude())).setPositiveButton("Guide directly", (dialog, which) ->
                        startGuidance(name, new GuidanceGeometry.Position(pin.latitude(), pin.longitude()), 0, false, null, true))
                    .setNegativeButton("Close", null).show();
                return true;
            }
        }
        return false;
    }

    private void zoom(int steps) {
        if (map != null) {
            map.moveCamera(CameraUpdateFactory.zoomBy(steps));
        }
    }

    private void northUp() {
        if (map != null) {
            map.animateCamera(CameraUpdateFactory.newCameraPosition(
                new CameraPosition.Builder(map.getCameraPosition()).bearing(0).tilt(0).build()));
        }
    }

    private void showMapMenu() {
        showMapChoices("Maps menu", new String[]{"Search", "Destination", "Route", "Layers", "Map Manager", "Map Settings"},
            item -> {
                switch (item) {
                    case 0 -> openSearch();
                    case 1 -> showDestinationMenu();
                    case 2 -> routeToDestination();
                    case 3 -> chooseLayers();
                    case 4 -> showDataMenu();
                    case 5 -> showMapSettings();
                    default -> { }
                }
            });
    }

    private void openSearch() {
        startActivityForResult(new Intent(this, OfflineSearchActivity.class), OFFLINE_SEARCH);
    }

    private void showDestinationMenu() {
        List<String> names = new ArrayList<>();
        List<Runnable> commands = new ArrayList<>();
        if (destinationPin != null) {
            names.addAll(List.of("Direct navigation", "Calculate route", "Save destination", "Clear destination"));
            commands.addAll(List.of(
                () -> startGuidance("Destination", destinationPosition(), 0, false, null, true),
                this::routeToDestination,
                () -> startActivityForResult(CollectionsActivity.newPlace(this, destinationPin.getLatitude(),
                    destinationPin.getLongitude(), null), COLLECTIONS),
                this::stopGuidance));
        }
        names.addAll(List.of("Search location", "Saved Places", "Personal search", "Pin map center",
            "Pick on map", "Enter coordinates"));
        commands.addAll(List.of(() -> searchDestination(false), () -> openCollections(true),
            () -> searchDestination(true),
            () -> { if (map != null) setDestination(map.getCameraPosition().target); },
            () -> pickMapPoint(this::setDestination), this::enterDestinationCoordinates));
        showMapChoices("Destination", names.toArray(new String[0]), item -> commands.get(item).run(), this::showMapMenu);
    }

    private void searchDestination(boolean personal) {
        startActivityForResult(new Intent(this, OfflineSearchActivity.class)
            .putExtra(OfflineSearchActivity.DESTINATION, true)
            .putExtra(OfflineSearchActivity.PERSONAL, personal), OFFLINE_SEARCH);
    }

    private void pickMapPoint(java.util.function.Consumer<LatLng> action) {
        mapPicker = action;
        message("Tap a location on the map.");
    }

    private void enterDestinationCoordinates() {
        var input = new android.widget.EditText(this);
        input.setSingleLine(true);
        input.setHint("35.0, -80.0");
        var dialog = new AlertDialog.Builder(this).setTitle("Enter latitude, longitude").setView(input)
            .setNegativeButton("Back", (window, which) -> showDestinationMenu())
            .setPositiveButton("Set destination", null).show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(button -> {
            try {
                String[] pieces = input.getText().toString().split(",", -1);
                if (pieces.length != 2) throw new NumberFormatException();
                double lat = Double.parseDouble(pieces[0]);
                double lon = Double.parseDouble(pieces[1]);
                if (!Double.isFinite(lat) || !Double.isFinite(lon) || Math.abs(lat) > 85.05 || Math.abs(lon) > 180) {
                    throw new NumberFormatException();
                }
                setDestination(new LatLng(lat, lon));
                center(destinationPin, map == null ? 14 : Math.max(14, map.getCameraPosition().zoom));
                dialog.dismiss();
            } catch (NumberFormatException invalid) {
                input.setError("Enter map coordinates as latitude, longitude.");
            }
        });
    }

    private GuidanceGeometry.Position destinationPosition() {
        return new GuidanceGeometry.Position(destinationPin.getLatitude(), destinationPin.getLongitude());
    }

    private void setDestination(LatLng pin) {
        if (pin == null) return;
        stopGuidance();
        destinationPin = pin;
        refreshDestination();
    }

    private void refreshDestination() {
        if (map != null) map.getStyle(this::renderGuidancePosition);
    }

    private void routeToDestination() {
        if (destinationPin == null) {
            showDestinationMenu();
            return;
        }
        startActivityForResult(new Intent(this, OfflineRoutingActivity.class)
            .putExtra(OfflineRoutingActivity.TARGET_NAME, "Destination")
            .putExtra(CollectionsActivity.LATITUDE, destinationPin.getLatitude())
            .putExtra(CollectionsActivity.LONGITUDE, destinationPin.getLongitude()), OFFLINE_ROUTE);
    }

    private boolean mapOption(String key) {
        return getSharedPreferences("map_controls", MODE_PRIVATE).getBoolean(key, !key.equals("follow") && !key.equals("smooth"));
    }

    private void showMapSettings() {
        String[] labels = {"Smooth GPS movement", "Zoom slider", "Coordinates", "Zoom level", "Search bar", "Destination icon",
            "GPS recenter", "Double tap zoom", "Follow GPS on open"};
        String[] keys = {"smooth", "zoom", "coords", "level", "search", "destination", "recenter", "doubletap", "follow"};
        boolean[] selected = new boolean[keys.length];
        for (int i = 0; i < keys.length; i++) selected[i] = mapOption(keys[i]);
        new AlertDialog.Builder(this).setTitle("Map Settings")
            .setMultiChoiceItems(labels, selected, (dialog, which, enabled) -> selected[which] = enabled)
            .setNeutralButton("Go to map region", (dialog, which) -> {
                if (archive != null) center(archive.center(), archive.zoom());
            })
            .setNegativeButton("Back", (dialog, which) -> showMapMenu())
            .setPositiveButton("Apply", (dialog, which) -> {
                var settings = getSharedPreferences("map_controls", MODE_PRIVATE).edit();
                for (int i = 0; i < keys.length; i++) settings.putBoolean(keys[i], selected[i]);
                settings.apply();
                applyMapOptions();
                refreshDestination();
            }).show();
    }

    private void applyMapOptions() {
        zoomControls.setVisibility(mapOption("zoom") ? View.VISIBLE : View.GONE);
        searchControl.setVisibility(mapOption("search") ? View.VISIBLE : View.GONE);
        recenterControl.setVisibility(mapOption("recenter") ? View.VISIBLE : View.GONE);
        destinationControl.setVisibility(mapOption("destination") ? View.VISIBLE : View.GONE);
        map.getUiSettings().setDoubleTapGesturesEnabled(mapOption("doubletap"));
        refreshMapPosition();
    }

    private void chooseLayers() {
        boolean[] selected = layers.visibility();
        LinearLayout panel = mapPanel();
        addLayerControls(panel, "Live", selected, LIVE_WAYPOINTS, CAR, LIVE_TRACK, GPS);
        addLayerControls(panel, "Saved", selected, WAYPOINTS, CAR_HISTORY, SAVED_TRACKS, PLACES, LAST_GPS);
        panel.addView(label("Other layers", 14));
        var vector = MapLayers.Vector.values();
        boolean[] vectorSelected = new boolean[vector.length];
        for (MapLayers.Vector group : vector) {
            vectorSelected[group.ordinal()] = layers.vector(group);
            addLayerToggle(panel, group.label, vectorSelected, group.ordinal());
        }
        new AlertDialog.Builder(this).setTitle("Layers").setView(scrollPanel(panel)).setNegativeButton("Cancel", null)
            .setNeutralButton("Back", (dialog, which) -> showMapMenu())
            .setPositiveButton("Apply layers", (dialog, which) -> {
                layers.visibility(selected);
                layers.vector(vectorSelected);
                refreshLayerPreferences();
                loadStyle(false);
            }).show();
    }

    private void addLayerControls(LinearLayout panel, String title, boolean[] selected, MapLayers.Layer... group) {
        TextView heading = label(title, 14);
        heading.setTextColor(0xFFABC7D9);
        panel.addView(heading);
        for (MapLayers.Layer layer : group) {
            addLayerToggle(panel, layer.label, selected, layer.ordinal());
        }
    }

    private void addLayerToggle(LinearLayout panel, String title, boolean[] selection, int index) {
        CheckBox toggle = new CheckBox(this);
        toggle.setText(title);
        toggle.setTextColor(0xFFF2F8FC);
        toggle.setButtonTintList(ColorStateList.valueOf(0xFF90EAB8));
        toggle.setChecked(selection[index]);
        toggle.setOnCheckedChangeListener((button, checked) -> selection[index] = checked);
        toggle.setPadding(dp(10), 0, dp(10), 0);
        addPanelRow(panel, toggle);
    }

    private void showMapChoices(String title, String[] choices, java.util.function.IntConsumer pick) {
        showMapChoices(title, choices, pick, null);
    }

    private void showMapChoices(String title, String[] choices, java.util.function.IntConsumer pick, Runnable back) {
        LinearLayout panel = mapPanel();
        var builder = new AlertDialog.Builder(this).setTitle(title).setView(scrollPanel(panel))
            .setNegativeButton("Cancel", null);
        if (back != null) builder.setNeutralButton("Back", (window, which) -> back.run());
        AlertDialog dialog = builder.create();
        for (int i = 0; i < choices.length; i++) {
            int index = i;
            Button choice = new Button(this);
            choice.setAllCaps(false);
            choice.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
            choice.setText(choices[i]);
            choice.setTextColor(0xFFF2F8FC);
            choice.setPadding(dp(16), 0, dp(12), 0);
            choice.setOnClickListener(button -> {
                dialog.dismiss();
                pick.accept(index);
            });
            addPanelRow(panel, choice);
        }
        dialog.show();
    }

    private ScrollView scrollPanel(LinearLayout panel) {
        ScrollView scroll = new ScrollView(this);
        scroll.addView(panel);
        return scroll;
    }

    private LinearLayout mapPanel() {
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(16), dp(3), dp(16), dp(10));
        return panel;
    }

    private void addPanelRow(LinearLayout panel, View row) {
        GradientDrawable surface = new GradientDrawable();
        surface.setCornerRadius(dp(10));
        surface.setColor(0xFF214863);
        row.setBackground(new RippleDrawable(ColorStateList.valueOf(0x557BC8E8), surface, null));
        row.setMinimumHeight(dp(48));
        var size = new LinearLayout.LayoutParams(-1, -2);
        size.bottomMargin = dp(6);
        panel.addView(row, size);
    }

    private void showDataMenu() {
        showMapChoices("Map Manager", new String[]{"Basemap", "Map Collections", "Map Library",
            "Import PMTiles", "Track & waypoint files"}, item -> {
                switch (item) {
                    case 0 -> showMapChoices("Basemap", new String[]{"Vector PMTiles", "Satellite / raster PMTiles"},
                        mode -> updateArchive(() -> OfflineMap.selectType(this, mode == 0), false, "Opening offline map…"),
                        this::showDataMenu);
                    case 1 -> showMapCollections();
                    case 2 -> showLibrary();
                    case 3 -> chooseArchive();
                    case 4 -> startActivity(new Intent(this, GpxExchangeActivity.class));
                    default -> { }
                }
            }, this::showMapMenu);
    }

    private void showMapCollections() {
        List<String> items = new ArrayList<>(List.of("Saved tracks", "Saved waypoint groups", "Car location history",
            "Live waypoints", "Track history"));
        if (canPlayLayers()) items.add("Play visible layers");
        showMapChoices("Map Collections", items.toArray(new String[0]), item -> {
                switch (item) {
                    case 0 -> {
                        List<MapStore.Track> tracks = store.tracks();
                        tracks.removeIf(track -> track.id() == TrackRecorder.activeTrack());
                        selectMapItems("Saved tracks", "tracks", tracks.stream().map(MapStore.Track::id).collect(Collectors.toList()),
                            tracks.stream().map(MapStore.Track::title).collect(Collectors.toList()));
                    }
                    case 1 -> {
                        List<MapStore.Group> groups = store.groups();
                        selectMapItems("Saved waypoint groups", "groups", groups.stream().map(MapStore.Group::id).collect(Collectors.toList()),
                            groups.stream().map(MapStore.Group::name).collect(Collectors.toList()));
                    }
                    case 2 -> showCarHistory();
                    case 3 -> WaypointSessions.manage(this, store, waypointGroup, this::refreshCollections);
                    case 4 -> showTracks();
                    case 5 -> startLayerPlayback();
                    default -> { }
                }
            }, this::showDataMenu);
    }

    private void selectMapItems(String title, String key, List<Long> ids, List<String> names) {
        if (ids.isEmpty()) {
            message("No items are available for this layer.");
            return;
        }
        boolean[] selected = new boolean[ids.size()];
        for (int i = 0; i < ids.size(); i++) {
            selected[i] = layers.includes(key, ids.get(i));
        }
        new AlertDialog.Builder(this).setTitle(title).setMultiChoiceItems(names.toArray(new String[0]), selected,
            (dialog, index, checked) -> selected[index] = checked).setNegativeButton("Cancel", null)
            .setPositiveButton("Apply", (dialog, which) -> {
                layers.selection(key, ids, selected);
                if (key.equals("groups")) {
                    waypointGroup = 0;
                }
                refreshLayerPreferences();
            }).show();
    }

    private void refreshLayerPreferences() {
        stopPlayback();
        refreshSavedLayer();
        refreshLiveLayer();
        watchLocation();
        if (map != null) {
            map.getStyle(style -> {
                displayCollections(style);
                renderRoute(style);
            });
        }
    }

    private void showCarHistory() {
        List<MapStore.Parking> cars = store.parkingHistory();
        if (cars.isEmpty()) {
            message("No previous car pins.");
            return;
        }
        var dates = java.text.DateFormat.getDateTimeInstance();
        String[] names = cars.stream().map(car -> dates.format(new java.util.Date(car.time()))).toArray(String[]::new);
        new AlertDialog.Builder(this).setTitle("Car pin history").setItems(names, (dialog, item) -> {
            MapStore.Parking car = cars.get(item);
            new AlertDialog.Builder(this).setTitle(names[item])
                .setItems(new String[]{"Show on map", "Use as current car pin"}, (action, selected) -> {
                    if (selected == 1) {
                        store.saveParking(new MapStore.Parking(car.latitude(), car.longitude(),
                            System.currentTimeMillis(), car.accuracy()));
                        if (map != null) {
                            map.getStyle(this::displayCollections);
                        }
                    }
                    pendingFocus = new LatLng(car.latitude(), car.longitude());
                    focusPendingLocation();
                }).setNegativeButton("Close", null).show();
        }).setNegativeButton("Close", null).show();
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
            showCollectionPosition(data);
        }
    }

    private void showCollectionPosition(Intent data) {
        if (data.hasExtra(CollectionsActivity.MAP_GROUP)) {
            waypointGroup = data.getLongExtra(CollectionsActivity.MAP_GROUP, 0);
        }
        if (data.hasExtra(CollectionsActivity.LATITUDE) && data.hasExtra(CollectionsActivity.LONGITUDE)) {
            double latitude = data.getDoubleExtra(CollectionsActivity.LATITUDE, 0);
            double longitude = data.getDoubleExtra(CollectionsActivity.LONGITUDE, 0);
            pendingFocus = new LatLng(latitude, longitude);
            focusPendingLocation();
            if (data.hasExtra(CollectionsActivity.GUIDE_PLACE) && guidance != null) {
                startGuidance(data.getStringExtra(CollectionsActivity.GUIDE_PLACE),
                    new GuidanceGeometry.Position(latitude, longitude), 0, false, null, true);
            }
        }
    }

    private void handleSearchResult(Intent data) {
        double lat = data.getDoubleExtra(CollectionsActivity.LATITUDE, 0);
        double lon = data.getDoubleExtra(CollectionsActivity.LONGITUDE, 0);
        waypointGroup = data.getLongExtra(CollectionsActivity.MAP_GROUP, waypointGroup);
        pendingFocus = new LatLng(lat, lon);
        if (data.getBooleanExtra(OfflineSearchActivity.DESTINATION, false)) setDestination(pendingFocus);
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
            : OfflineMap.importArchive(getApplicationContext(), uri), false, uri != null ? "Importing offline map…" : null);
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
                List<OfflineMap> included = OfflineMap.library(getApplicationContext());
                included.removeIf(item -> loaded == null || item.vector() != loaded.vector()
                    || !OfflineMap.included(getApplicationContext(), item));
                OfflineTileSet tiles = OfflineTileSet.create(included);
                handler.post(() -> {
                    if (isDestroyed()) {
                        return;
                    }
                    importing = false;
                    importButton.setEnabled(true);
                    libraryButton.setEnabled(true);
                    archive = loaded;
                    if (offlineTiles != null) {
                        offlineTiles.close();
                    }
                    offlineTiles = tiles;
                    offlineTiles.attach();
                    loadStyle(focusArchive || !centered);
                    if (!tiles.unsupported().isEmpty()) {
                        message("Some archives could not join the basemap. Check the map library.");
                    }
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
            boolean included = OfflineMap.included(this, item);
            String state = included ? item.vector() ? "Vector" : "Raster" : "Hidden";
            names[i] = item.title() + " · " + state + " · z" + item.minZoom() + "–" + item.maxZoom();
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
        boolean included = OfflineMap.included(this, item);
        new AlertDialog.Builder(this).setTitle(item.title()).setItems(
            new String[]{"Center on archive", included ? "Hide from basemap" : "Include in basemap",
                "Archive details", "Remove offline copy"}, (dialog, which) -> {
                switch (which) {
                    case 0 -> updateArchive(() -> OfflineMap.select(getApplicationContext(), item), true, "Opening offline map…");
                    case 1 -> updateArchive(() -> OfflineMap.include(getApplicationContext(), item, !included), false, "Updating basemap…");
                    case 2 -> showArchiveDetails(item, included);
                    case 3 -> new AlertDialog.Builder(this).setTitle("Remove offline map?").setMessage(item.title())
                        .setNegativeButton("Cancel", null).setPositiveButton("Remove", (confirm, choice) -> updateArchive(
                            () -> OfflineMap.remove(getApplicationContext(), item), false, "Removing offline map…")).show();
                    default -> { }
                }
            }).setNegativeButton("Close", null).show();
    }

    private void showArchiveDetails(OfflineMap item, boolean included) {
        String credit = Html.fromHtml(item.attribution(), Html.FROM_HTML_MODE_LEGACY).toString().trim();
        String details = String.format(Locale.getDefault(), "%s · Zoom %d–%d\n%s\nCenter %.4f, %.4f\n%s",
            item.vector() ? "Vector" : "Raster", item.minZoom(), item.maxZoom(),
            Formatter.formatFileSize(this, item.file().length()), item.center().getLatitude(), item.center().getLongitude(),
            included ? "Included in basemap" : "Hidden from basemap");
        if (offlineTiles != null && offlineTiles.unsupported().contains(item.title())) {
            details += "\nTile encoding could not be read in the combined basemap.";
        }
        new AlertDialog.Builder(this).setTitle(item.title()).setMessage(credit.isEmpty() ? details : details + "\n" + credit)
            .setPositiveButton("Close", null).show();
    }

    private CharSequence mapStatusText() {
        if (archive == null) {
            return "Import a PMTiles map to see offline coverage.";
        }
        if (offlineTiles == null || offlineTiles.size() == 0) {
            return archive.vector() ? "No vector archives included" : "No raster archives included";
        }
        if (offlineTiles.size() > 1) {
            return (archive.vector() ? "Vector" : "Satellite / raster") + " · " + offlineTiles.size() + " offline archives";
        }
        return offlineTiles.title();
    }

    private void loadStyle(boolean focusArchive) {
        if (map == null || importing) {
            return;
        }
        try {
            map.setStyle(MapStyle.build(offlineTiles, layers), style -> {
                mapStatus.setText(mapStatusText());
                displayCollections(style);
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
                scheduleVectorLabels();
            });
        } catch (JSONException unsupported) {
            mapStatus.setText("Cortex could not style this PMTiles archive.");
        }
    }

    private void scheduleVectorLabels() {
        handler.removeCallbacks(refreshVectorLabels);
        if (offlineTiles != null && offlineTiles.vector() && resumed) {
            handler.postDelayed(refreshVectorLabels, 300);
        }
    }

    private void updateVectorLabels() {
        if (map != null && resumed) {
            map.getStyle(style -> vectorLabels.update(style, map, offlineTiles, layers, view.getWidth(), view.getHeight()));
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
        CollectionsActivity.saveWaypointDialog(this, store, position.getLatitude(), position.getLongitude(),
            System.currentTimeMillis(), null, waypointGroup, group -> {
                if (waypointGroup != 0) {
                    waypointGroup = group;
                }
                if (map != null) {
                    map.getStyle(this::displayCollections);
                }
            });
    }

    private void showLocationMenu(LatLng position) {
        List<String> names = new ArrayList<>(List.of("Set destination", "Save place", "Save waypoint"));
        List<Runnable> actions = new ArrayList<>(List.of(() -> setDestination(position),
            () -> startActivityForResult(CollectionsActivity.newPlace(this, position.getLatitude(),
                position.getLongitude(), null), COLLECTIONS), () -> nameWaypoint(position)));
        var session = store.liveWaypointSession();
        if (session != null) {
            names.add("Mark live waypoint");
            actions.add(() -> WaypointSessions.addPoint(this, store, session.id(), position.getLatitude(),
                position.getLongitude(), System.currentTimeMillis(), null, this::refreshCollections));
            names.add("End live waypoints");
            actions.add(() -> WaypointSessions.finish(this, store, session, this::refreshCollections));
        }
        if (store.parking() == null) {
            names.add("Save as car location");
            actions.add(() -> showMapChoices("Save car location",
                new String[]{"Current location", "Map center", "Pick on map", "This map location"}, item -> {
                    switch (item) {
                        case 0 -> startActivity(new Intent(this, GpsToolsActivity.class)
                            .putExtra(GpsToolsActivity.SHORTCUT, GpsToolsActivity.Session.SAVE.name()));
                        case 1 -> saveMappedCar(map.getCameraPosition().target);
                        case 2 -> pickMapPoint(this::saveMappedCar);
                        case 3 -> saveMappedCar(position);
                        default -> { }
                    }
                }));
        } else {
            names.add("Remove car location");
            actions.add(() -> new AlertDialog.Builder(this).setTitle("Remove car location?")
                .setNegativeButton("Cancel", null).setPositiveButton("Remove", (dialog, which) -> {
                    store.clearParking();
                    refreshCollections();
                }).show());
        }
        boolean recording = TrackRecorder.activeTrack() != 0;
        names.add(recording ? "Stop live tracker" : "Start live tracker");
        actions.add(recording ? () -> TrackRecorder.stop(this) : () ->
            startActivity(new Intent(this, TrackLoggerActivity.class).setAction(TrackLoggerActivity.START)));
        showMapChoices(String.format(Locale.US, "Map location · %.5f, %.5f", position.getLatitude(),
            position.getLongitude()), names.toArray(new String[0]), item -> actions.get(item).run());
    }

    private void saveMappedCar(LatLng position) {
        if (position == null) return;
        store.saveParking(new MapStore.Parking(position.getLatitude(), position.getLongitude(),
            System.currentTimeMillis(), 0));
        refreshCollections();
        message("Car location saved.");
    }

    private List<MapStore.Waypoint> visibleWaypoints() {
        if (waypointSession != 0) {
            return store.sessionWaypoints(waypointSession);
        }
        if (!layers.visible(WAYPOINTS)) {
            return List.of();
        }
        List<MapStore.Waypoint> points = store.savedMapWaypoints(waypointGroup);
        points.removeIf(point -> !layers.includes("groups", point.group()));
        return points;
    }

    private List<MapStore.Waypoint> visibleLiveWaypoints() {
        return waypointSession == 0 && layers.visible(LIVE_WAYPOINTS) ? store.liveWaypoints() : List.of();
    }

    private void refreshCollections() {
        if (map != null) {
            map.getStyle(this::displayCollections);
        }
    }

    private void displayCollections(Style style) {
        if (waypointGroup != 0 && store.groups().stream().noneMatch(group -> group.id() == waypointGroup)) {
            waypointGroup = 0;
        }
        List<MapStore.Waypoint> waypoints = visibleWaypoints();
        List<MapStore.Waypoint> liveWaypoints = visibleLiveWaypoints();
        List<MapStore.Parking> history = layers.visible(CAR_HISTORY) ? store.parkingHistory() : List.of();
        MapStyle.waypoints(style, "waypoints", waypoints);
        MapStyle.waypoints(style, "live-waypoints", liveWaypoints);
        MapStyle.places(style, layers.visible(PLACES) ? store.places(false, "") : List.of());
        MapStyle.positions(style, "parking", marker(layers.visible(CAR) ? store.parking() : null));
        MapStyle.positions(style, "parking-history", history);
        renderLocation(style);
        layerMarkerCount = history.size() + liveWaypoints.size()
            + (int) waypoints.stream().filter(point -> point.time() != MapStore.UNKNOWN_TIME).count();
        refreshPlaybackControls();
    }

    private static List<MapStore.Parking> marker(MapStore.Parking position) {
        return position == null ? List.of() : List.of(position);
    }

    private void renderLocation(Style style) {
        MapStyle.positions(style, "live-gps", marker(layers.visible(GPS) ? currentPosition() : null));
        MapStyle.positions(style, "last-gps", marker(layers.visible(LAST_GPS) ? lastPosition : null));
    }

    private MapStore.Parking currentPosition() {
        return latestMapFix != null && SystemClock.elapsedRealtimeNanos() - latestMapFix.getElapsedRealtimeNanos()
            < 15_000_000_000L ? livePosition : null;
    }

    private void locate() {
        if (!TrackRecorder.hasPreciseLocation(this)) {
            requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION},
                MAP_LOCATION_PERMISSION);
            return;
        }
        MapStore.Parking current = currentPosition();
        if (current != null && map != null) {
            center(new LatLng(current.latitude(), current.longitude()), Math.max(15, map.getCameraPosition().zoom));
            return;
        }
        if (lastPosition != null && map != null) {
            center(new LatLng(lastPosition.latitude(), lastPosition.longitude()), Math.max(15, map.getCameraPosition().zoom));
        }
        centerNextFix = true;
        watchLocation();
        message(lastPosition == null ? "Waiting for a GPS fix…" : "Showing last known GPS while waiting for a fresh fix.");
    }

    @android.annotation.SuppressLint("MissingPermission")
    private void watchLocation() {
        LocationManager locations = getSystemService(LocationManager.class);
        boolean needed = resumed && TrackRecorder.hasPreciseLocation(this)
            && (layers.visible(GPS) || layers.visible(LAST_GPS) || centerNextFix || followGps);
        if (needed && !watchingLocation) {
            try {
                long interval = switch (app.cortex.android.PowerProfile.load(this)) {
                    case PERFORMANCE -> 1_000;
                    case NORMAL -> 3_000;
                    case POWER_SAVING -> 10_000;
                };
                locations.requestLocationUpdates(LocationManager.GPS_PROVIDER, interval, 0, mapLocationListener, Looper.getMainLooper());
                watchingLocation = true;
            } catch (SecurityException | IllegalArgumentException error) {
                centerNextFix = false;
            }
        } else if (!needed && watchingLocation) {
            locations.removeUpdates(mapLocationListener);
            watchingLocation = false;
        }
    }

    private void onMapFix(Location fix) {
        if (!resumed || !fix.hasAccuracy() || fix.getAccuracy() > 50
            || SystemClock.elapsedRealtimeNanos() - fix.getElapsedRealtimeNanos() >= 15_000_000_000L) {
            return;
        }
        latestMapFix = fix;
        livePosition = new MapStore.Parking(fix.getLatitude(), fix.getLongitude(), fix.getTime(), fix.getAccuracy());
        if (lastPosition == null || fix.getTime() - lastPosition.time() >= 60_000
            || GuidanceGeometry.distance(new GuidanceGeometry.Position(lastPosition.latitude(), lastPosition.longitude()),
                new GuidanceGeometry.Position(fix.getLatitude(), fix.getLongitude())) >= 25) {
            lastPosition = livePosition;
            store.saveLastPosition(lastPosition);
        }
        if (map != null) {
            map.getStyle(this::renderLocation);
            if (!playheadVisible && (centerNextFix || followGps)) {
                LatLng position = new LatLng(fix.getLatitude(), fix.getLongitude());
                double zoom = Math.max(15, map.getCameraPosition().zoom);
                if (mapOption("smooth") && !centerNextFix) {
                    map.easeCamera(CameraUpdateFactory.newLatLngZoom(position, zoom), 350);
                } else {
                    center(position, zoom);
                }
                centerNextFix = false;
                watchLocation();
            }
        }
    }

    private void runEntryAction() {
        String action = entryAction;
        entryAction = null;
        if (SHOW_POSITION.equals(action)) {
            showCollectionPosition(getIntent());
        }
    }

    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(request, permissions, results);
        if (request == GUIDANCE_PERMISSION && guidance != null) {
            guidance.attemptLocation();
        } else if (request == MAP_LOCATION_PERMISSION && TrackRecorder.hasPreciseLocation(this)) {
            locate();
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
        destinationPin = null;
        guidance.stop();
        refreshDestination();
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
        refreshPlaybackControls();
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
            GuidanceGeometry.Position target = guidance.target();
            if (target == null && destinationPin != null && mapOption("destination")) target = destinationPosition();
            MapStyle.guidancePosition(style, target, guidance.current(), guidance.aim());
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

    private void showTracks() {
        TrackTools.history(this, store, id -> {
            selectedTrack = id;
            setRoute(store.fixes(selectedTrack));
            if (!route.isEmpty()) {
                center(fixPosition(route.get(0)), Math.max(13, map == null ? 0 : map.getCameraPosition().zoom));
            }
        });
    }

    private void updateView() {
        handler.removeCallbacks(tick);
        long recording = TrackRecorder.activeTrack();
        int count = TrackRecorder.pointCount();
        if (recording != activeTrack || count != activeFixes) {
            boolean stopped = activeTrack != 0 && recording == 0;
            boolean firstFix = recording != 0 && count > 0 && (recording != activeTrack || activeFixes == 0);
            if (stopped && selectedTrack == 0 && activeFixes > 0) {
                selectedTrack = activeTrack;
                setRoute(store.fixes(selectedTrack));
            }
            activeTrack = recording;
            activeFixes = count;
            refreshLiveLayer();
            if (firstFix && selectedTrack == 0 && map != null && layers.visible(LIVE_TRACK)) {
                MapStore.Fix first = store.firstFix(recording);
                if (first != null) {
                    center(fixPosition(first), Math.max(14, map.getCameraPosition().zoom));
                }
            }
            if (stopped) {
                refreshSavedLayer();
            }
            refreshPlaybackControls();
        }
        recordButton.setVisibility(recording == 0 ? View.GONE : View.VISIBLE);
        pauseRecordingButton.setVisibility(recording == 0 ? View.GONE : View.VISIBLE);
        pauseRecordingButton.setText(TrackRecorder.paused() ? "Resume GPS" : "Pause GPS");
        recordingControls.setVisibility(recording != 0 || guideTrackButton.getVisibility() == View.VISIBLE
            ? View.VISIBLE : View.GONE);
        if (playbackStarted >= 0) {
            long position = currentPlaybackPosition();
            seek(position, !playingLayers);
            if (position == duration()) {
                pausePlayback();
            }
        }
        if (latestMapFix != null && currentPosition() == null) {
            latestMapFix = null;
            if (map != null) {
                map.getStyle(this::renderLocation);
            }
        }
        showStationaryPrompt();
        if (!liveSampling && layers.visible(LIVE_TRACK) && (renderedLiveTrack != activeTrack || renderedLiveCount != activeFixes)) {
            refreshLiveLayer();
        }
        String status = TrackRecorder.status();
        if (playingLayers && !layerPlayback.isEmpty()) {
            MapSampling.Sample event = layerPlayback.get(playheadIndex);
            var format = java.text.DateFormat.getDateTimeInstance();
            format.setTimeZone(java.util.TimeZone.getTimeZone("UTC"));
            String date = format.format(new java.util.Date(event.fix().time()));
            trackStatus.setText(event.label() + " · " + date + " UTC · " + (playheadIndex + 1) + "/" + layerPlayback.size());
        } else if (recording != 0) {
            trackStatus.setText(status.isEmpty() ? "Recording · " + count + " fixes" : status);
        } else if (status.startsWith("Track saved after")) {
            trackStatus.setText(status);
        } else if (selectedTrack != 0 && !route.isEmpty()) {
            trackStatus.setText(trackSummary());
        } else {
            trackStatus.setText("");
        }
        trackStatus.setVisibility(trackStatus.length() == 0 ? View.GONE : View.VISIBLE);
        handler.postDelayed(tick, playbackStarted >= 0 ? 100 : 750);
    }

    private void setRoute(List<MapStore.Fix> points) {
        stopPlayback();
        route = points;
        trackTimeline = new TrackTimeline(points, selectedTrack != 0 && store.isImportedTrack(selectedTrack));
        updatePlaybackSamples();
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
        MapStyle.tracks(style, "saved-tracks", layers.visible(SAVED_TRACKS) ? savedLayer : List.of());
        MapStyle.tracks(style, "live-track", layers.visible(LIVE_TRACK) ? liveLayer : List.of());
        MapStyle.dimSavedTracks(style, playheadVisible && displayedPlaybackPosition < duration());
        List<MapSampling.Sample> samples = currentSamples();
        MapStyle.playhead(style, playheadVisible && !samples.isEmpty() ? samples.get(playheadIndex).fix() : null);
    }

    private void refreshSavedLayer() {
        int revision = ++layerRevision;
        if (!layers.visible(SAVED_TRACKS)) {
            savedLayer = List.of();
            updatePlaybackSamples();
            return;
        }
        long recording = TrackRecorder.activeTrack();
        TRACK_LAYER_IO.execute(() -> {
            List<MapStore.Track> tracks = store.tracks();
            tracks.removeIf(item -> item.id() == recording || !layers.includes("tracks", item.id()));
            long remainingPoints = tracks.stream().mapToLong(MapStore.Track::points).sum();
            int remaining = MapSampling.TRACK_LAYER_POINTS;
            List<MapSampling.Slice> sampled = new ArrayList<>();
            for (MapStore.Track item : tracks) {
                if (remaining == 0) {
                    break;
                }
                int quota = Math.min(remaining, Math.max(2, (int) Math.round(remaining * (item.points() / (double) remainingPoints))));
                List<MapStore.Fix> fixes = store.fixes(item.id());
                List<MapSampling.Slice> slices = MapSampling.layer(
                    List.of(new MapSampling.Track(item.id(), fixes, new TrackTimeline(fixes, item.imported()))), quota);
                sampled.addAll(slices);
                remaining -= slices.stream().mapToInt(slice -> slice.samples().size()).sum();
                remainingPoints -= item.points();
            }
            runOnUiThread(() -> {
                if (revision == layerRevision && !isDestroyed()) {
                    savedLayer = sampled;
                    updatePlaybackSamples();
                    if (map != null) {
                        map.getStyle(style -> {
                            renderRoute(style);
                            displayCollections(style);
                        });
                    }
                    refreshPlaybackControls();
                }
            });
        });
    }

    private void refreshLiveLayer() {
        if (activeTrack == 0 || !layers.visible(LIVE_TRACK)) {
            liveLayer = List.of();
            renderedLiveTrack = 0;
            renderedLiveCount = 0;
            publishLiveLayer();
        } else if (!liveSampling) {
            long track = activeTrack;
            int count = activeFixes;
            liveSampling = true;
            TRACK_LAYER_IO.execute(() -> {
                List<MapStore.Fix> fixes = store.fixes(track);
                List<MapSampling.Slice> sampled = MapSampling.layer(List.of(
                    new MapSampling.Track(track, fixes, new TrackTimeline(fixes))));
                runOnUiThread(() -> {
                    liveSampling = false;
                    if (!isDestroyed() && track == activeTrack && layers.visible(LIVE_TRACK)) {
                        liveLayer = sampled;
                        renderedLiveTrack = track;
                        renderedLiveCount = count;
                        publishLiveLayer();
                    }
                });
            });
        }
    }

    private void publishLiveLayer() {
        if (map != null) {
            map.getStyle(style -> MapStyle.tracks(style, "live-track", liveLayer));
        }
    }

    private void updatePlaybackSamples() {
        playbackSamples = MapSampling.playback(savedLayer, selectedTrack);
        if (!playingLayers) {
            playheadIndex = Math.min(playheadIndex, Math.max(0, playbackSamples.size() - 1));
        }
    }

    private void startLayerPlayback() {
        List<MapSampling.Sample> markers = new ArrayList<>();
        List<MapStore.Waypoint> waypoints = new ArrayList<>(visibleWaypoints());
        waypoints.addAll(visibleLiveWaypoints());
        for (MapStore.Waypoint point : waypoints) {
            if (point.time() != MapStore.UNKNOWN_TIME) {
                markers.add(markerSample(point.latitude(), point.longitude(), point.time(), point.name()));
            }
        }
        if (layers.visible(CAR_HISTORY)) {
            for (MapStore.Parking car : store.parkingHistory()) {
                markers.add(markerSample(car.latitude(), car.longitude(), car.time(), "Previous car pin"));
            }
        }
        List<MapSampling.Sample> samples = MapSampling.chronological(savedLayer, markers);
        if (samples.size() < 2) {
            message("Select layers with at least two dated fixes or markers.");
            return;
        }
        stopPlayback();
        layerPlayback = samples;
        playingLayers = true;
        seek(0, false);
        fitPlayback(samples);
        togglePlayback();
    }

    private void fitPlayback(List<MapSampling.Sample> samples) {
        if (map == null || samples.isEmpty()) {
            return;
        }
        LatLng first = fixPosition(samples.get(0).fix());
        double minLat = first.getLatitude();
        double maxLat = minLat;
        double minLon = first.getLongitude();
        double maxLon = minLon;
        for (MapSampling.Sample sample : samples) {
            minLat = Math.min(minLat, sample.fix().latitude());
            maxLat = Math.max(maxLat, sample.fix().latitude());
            minLon = Math.min(minLon, sample.fix().longitude());
            maxLon = Math.max(maxLon, sample.fix().longitude());
        }
        if (maxLon - minLon > 180 || maxLat - minLat + maxLon - minLon < 0.00005) {
            center(first, Math.max(13, map.getCameraPosition().zoom));
        } else {
            map.animateCamera(CameraUpdateFactory.newLatLngBounds(new LatLngBounds.Builder()
                .include(new LatLng(minLat, minLon)).include(new LatLng(maxLat, maxLon)).build(), dp(32)));
        }
    }

    private static MapSampling.Sample markerSample(double latitude, double longitude, long time, String label) {
        return new MapSampling.Sample(new MapStore.Fix(latitude, longitude, time, null, true, null, null, null), 0, label);
    }

    private List<MapSampling.Sample> currentSamples() {
        return playingLayers ? layerPlayback : playbackSamples;
    }

    private long duration() {
        List<MapSampling.Sample> samples = currentSamples();
        return samples.isEmpty() ? 0 : samples.get(samples.size() - 1).offset();
    }

    private void showStationaryPrompt() {
        if (TrackRecorder.reminding() && resumed && stationaryPrompt == null) {
            stationaryPrompt = TrackTools.stationaryPrompt(this);
            stationaryPrompt.setOnDismissListener(dialog -> stationaryPrompt = null);
        } else if (!TrackRecorder.reminding() && stationaryPrompt != null) {
            stationaryPrompt.dismiss();
        }
    }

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
        MapStore.Fix fix = playbackSamples.isEmpty() ? route.get(0) : playbackSamples.get(playheadIndex).fix();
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
        List<MapSampling.Sample> samples = currentSamples();
        if (samples.isEmpty()) {
            return;
        }
        int next = MapSampling.pointAt(samples, position);
        boolean first = !playheadVisible;
        playheadVisible = true;
        displayedPlaybackPosition = position;
        if (playbackStarted < 0) {
            playbackOffset = position;
        }
        timeline.setProgress(duration() == 0 ? 0 : (int) (position * SEEK_STEPS / duration()));
        if (map != null && (first || next != playheadIndex || follow && playbackStarted < 0)) {
            MapStore.Fix fix = samples.get(next).fix();
            map.getStyle(style -> {
                MapStyle.playhead(style, fix);
                MapStyle.dimSavedTracks(style, true);
            });
            if (follow) {
                center(fixPosition(fix), Math.max(13, map.getCameraPosition().zoom));
            }
        }
        playheadIndex = next;
    }

    private void togglePlayback() {
        if (playbackStarted >= 0) {
            pausePlayback();
        } else if (!playingLayers && duration() == 0) {
            startLayerPlayback();
        } else if (duration() > 0) {
            if (playbackOffset >= duration()) {
                seek(0, !playingLayers);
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
            if (map != null && playbackOffset >= duration()) {
                map.getStyle(style -> MapStyle.dimSavedTracks(style, false));
            }
        }
        if (playButton != null) {
            refreshPlaybackControls();
        }
    }

    private void stopPlayback() {
        pausePlayback();
        playingLayers = false;
        layerPlayback = List.of();
        playheadVisible = false;
        playheadIndex = 0;
        playbackOffset = 0;
        displayedPlaybackPosition = 0;
        if (timeline != null) {
            timeline.setProgress(0);
            refreshPlaybackControls();
        }
        if (map != null) {
            map.getStyle(style -> {
                MapStyle.playhead(style, null);
                MapStyle.dimSavedTracks(style, false);
            });
        }
    }

    private long currentPlaybackPosition() {
        return Math.min(duration(), playbackOffset + (SystemClock.elapsedRealtime() - playbackStarted) * playbackSpeed / 10);
    }

    private void choosePlaybackSpeed() {
        String[] options = new String[PLAYBACK_SPEEDS.length];
        int selected = 0;
        for (int index = 0; index < options.length; index++) {
            options[index] = speedLabel(PLAYBACK_SPEEDS[index]);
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

    private static String speedLabel(int speed) {
        return (speed == 5 ? "0.5" : Integer.toString(speed / 10)) + "×";
    }

    private boolean canPlayLayers() {
        return layerMarkerCount + savedLayer.stream().flatMap(slice -> slice.samples().stream())
            .filter(sample -> sample.fix().time() != MapStore.UNKNOWN_TIME)
            .limit(Math.max(0, 2 - layerMarkerCount)).count() >= 2;
    }

    private void refreshPlaybackControls() {
        boolean canPlay = (playingLayers || selectedTrack != 0) && duration() > 0;
        boolean canShow = (guidance == null || !guidance.active()) && calculatedPreview == null;
        guideTrackButton.setVisibility(selectedTrack != 0 && route.size() >= 2 ? View.VISIBLE : View.GONE);
        boolean canStart = canPlay || canPlayLayers();
        playButton.setVisibility(canShow && canStart ? View.VISIBLE : View.GONE);
        playbackControls.setVisibility(canShow && canPlay ? View.VISIBLE : View.GONE);
        playButton.setEnabled(canStart);
        String action = playbackStarted >= 0 ? "Pause" : playbackOffset >= duration() && canPlay
            ? "Replay" : canPlay ? "Play" : "Play layers";
        playButton.setText(action);
        playButton.setContentDescription(action);
        playbackRateButton.setText(speedLabel(playbackSpeed));
        playbackRateButton.setContentDescription("Playback speed " + speedLabel(playbackSpeed));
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
                map.getStyle(this::displayCollections);
            }
            refreshSavedLayer();
            watchLocation();
            scheduleVectorLabels();
            updateView();
            runEntryAction();
        }
    }

    @Override protected void onPause() {
        resumed = false;
        handler.removeCallbacks(refreshVectorLabels);
        if (layers != null) {
            watchLocation();
        }
        if (stationaryPrompt != null) {
            stationaryPrompt.dismiss();
        }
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
        if (offlineTiles != null) {
            offlineTiles.close();
        }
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
        state.putString("entry_action", entryAction);
        Bundle mapState = new Bundle();
        if (view != null) {
            view.onSaveInstanceState(mapState);
        }
        state.putBundle("map", mapState);
        state.putLong(SELECTED_TRACK, selectedTrack);
        if (destinationPin != null) {
            state.putDouble("destination_lat", destinationPin.getLatitude());
            state.putDouble("destination_lon", destinationPin.getLongitude());
        }
        state.putInt("playback_speed_tenths", playbackSpeed);
        state.putBoolean("map_centered", centered);
        state.putLong("waypoint_group", waypointGroup);
        state.putLong(WaypointSessions.EXTRA_SESSION, waypointSession);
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
