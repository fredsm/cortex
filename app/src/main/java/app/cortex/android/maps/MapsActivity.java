package app.cortex.android.maps;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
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

import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

import org.json.JSONException;
import org.maplibre.android.MapLibre;
import org.maplibre.android.camera.CameraPosition;
import org.maplibre.android.camera.CameraUpdateFactory;
import org.maplibre.android.geometry.LatLng;
import org.maplibre.android.maps.MapLibreMap;
import org.maplibre.android.maps.MapView;
import org.maplibre.android.maps.Style;

import java.io.IOException;
import java.text.DateFormat;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MapsActivity extends Activity {
    private static final int PICK_ARCHIVE = 1;
    private static final int LOCATION_PERMISSION = 2;
    private static final int NOTIFICATION_PERMISSION = 3;
    private static final int PLAYBACK_SPEED = 10;
    private static final int SEEK_STEPS = 1_000;
    private static final ExecutorService ARCHIVE_IO = Executors.newSingleThreadExecutor();

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable tick = this::updateView;
    private MapStore store;
    private MapView view;
    private MapLibreMap map;
    private OfflineMap archive;
    private Button importButton;
    private Button recordButton;
    private Button playButton;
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
    private long[] offsets = new long[0];
    private long playbackOffset;
    private long playbackStarted = -1;
    private int playheadIndex;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        MapLibre.getInstance(this);
        store = MapStore.get(this);
        selectedTrack = state == null ? 0 : state.getLong("selected_track");
        centered = state != null && state.getBoolean("map_centered");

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
        button(tools, "Waypoints", this::showWaypoints);
        recordButton = button(tools, "Record GPS", this::toggleRecording);
        button(tools, "Tracks", this::showTracks);
        trackStatus = label("Long-press the map to save a waypoint.", 13);
        content.addView(trackStatus);

        LinearLayout playback = row(content);
        playButton = new Button(this);
        playButton.setText("Play 10×");
        playButton.setOnClickListener(button -> togglePlayback());
        playback.addView(playButton);
        timeline = new SeekBar(this);
        timeline.setContentDescription("Track position");
        timeline.setMax(SEEK_STEPS);
        timeline.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onStartTrackingTouch(SeekBar bar) { pausePlayback(); }
            @Override public void onStopTrackingTouch(SeekBar bar) {}
            @Override public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                if (fromUser && offsets.length > 0) {
                    seek(duration() * progress / SEEK_STEPS, true);
                }
            }
        });
        playback.addView(timeline, new LinearLayout.LayoutParams(0, -2, 1));
        setContentView(content);
        refreshPlaybackControls();
        readArchive(null);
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
            readArchive(data.getData());
        }
    }

    private void readArchive(android.net.Uri uri) {
        importing = true;
        importButton.setEnabled(false);
        if (uri != null) {
            mapStatus.setText("Importing offline map…");
        }
        var context = getApplicationContext();
        ARCHIVE_IO.execute(() -> {
            try {
                OfflineMap loaded = uri == null ? OfflineMap.load(context) : OfflineMap.importArchive(context, uri);
                handler.post(() -> {
                    if (isDestroyed()) {
                        return;
                    }
                    importing = false;
                    importButton.setEnabled(true);
                    archive = loaded;
                    loadStyle(uri != null || !centered);
                });
            } catch (IOException | JSONException | SecurityException failure) {
                handler.post(() -> {
                    if (!isDestroyed()) {
                        importing = false;
                        importButton.setEnabled(true);
                        mapStatus.setText(uri == null ? "Import a PMTiles map to restore offline coverage." : mapStatusText());
                        message(failure instanceof IOException && failure.getMessage() != null
                            ? failure.getMessage() : "Cortex could not read the PMTiles archive.");
                    }
                });
            }
        });
    }

    private CharSequence mapStatusText() {
        if (archive == null) {
            return "Import a PMTiles map to see offline coverage.";
        }
        String credit = Html.fromHtml(archive.attribution(), Html.FROM_HTML_MODE_LEGACY).toString().trim();
        return credit.isEmpty() ? "Offline PMTiles" : "Offline PMTiles · " + credit;
    }

    private void loadStyle(boolean focusArchive) {
        if (map == null || importing) {
            return;
        }
        try {
            map.setStyle(MapStyle.build(archive), style -> {
                mapStatus.setText(mapStatusText());
                MapStyle.waypoints(style, store.waypoints());
                renderRoute(style);
                if (focusArchive && archive != null) {
                    center(archive.center(), archive.zoom());
                    centered = true;
                }
            });
        } catch (JSONException unsupported) {
            mapStatus.setText("Cortex could not style this PMTiles archive.");
        }
    }

    private void nameWaypoint(LatLng position) {
        EditText name = new EditText(this);
        name.setSingleLine(true);
        name.setHint("Waypoint name");
        new AlertDialog.Builder(this).setTitle("Save waypoint").setView(name).setNegativeButton("Cancel", null)
            .setPositiveButton("Save", (dialog, which) -> {
                String value = name.getText().toString().trim();
                store.saveWaypoint(value.isEmpty() ? "Waypoint" : value, position.getLatitude(), position.getLongitude());
                updateWaypoints();
            }).show();
    }

    private void showWaypoints() {
        List<MapStore.Waypoint> waypoints = store.waypoints();
        if (waypoints.isEmpty()) {
            message("Long-press the map or tap Save pin to create a waypoint.");
            return;
        }
        String[] names = new String[waypoints.size()];
        for (int index = 0; index < names.length; index++) {
            names[index] = waypoints.get(index).name();
        }
        new AlertDialog.Builder(this).setTitle("Saved waypoints").setItems(names, (dialog, index) -> {
            MapStore.Waypoint waypoint = waypoints.get(index);
            String position = String.format(Locale.US, "%.5f, %.5f", waypoint.latitude(), waypoint.longitude());
            new AlertDialog.Builder(this).setTitle(waypoint.name()).setMessage(position)
                .setPositiveButton("Show on map", (confirm, action) ->
                    center(new LatLng(waypoint.latitude(), waypoint.longitude()), 15))
                .setNeutralButton("Delete", (confirm, action) -> {
                    new AlertDialog.Builder(this).setMessage("Delete this waypoint?")
                        .setNegativeButton("Cancel", null).setPositiveButton("Delete", (remove, choice) -> {
                            store.deleteWaypoint(waypoint.id());
                            updateWaypoints();
                        }).show();
                }).setNegativeButton("Close", null).show();
        }).setNegativeButton("Close", null).show();
    }

    private void updateWaypoints() {
        if (map != null) {
            map.getStyle(style -> MapStyle.waypoints(style, store.waypoints()));
        }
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
        }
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
        if (tracks.isEmpty()) {
            message("No tracks saved yet.");
            return;
        }
        DateFormat formatter = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT);
        String[] options = new String[tracks.size()];
        for (int index = 0; index < options.length; index++) {
            MapStore.Track track = tracks.get(index);
            options[index] = formatter.format(new Date(track.started())) + " · " + track.points() + " fixes";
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
        if (playbackStarted >= 0) {
            long position = Math.min(duration(), playbackOffset + (SystemClock.elapsedRealtime() - playbackStarted) * PLAYBACK_SPEED);
            seek(position, true);
            if (position == duration()) {
                pausePlayback();
            }
        }
        String status = TrackRecorder.status();
        if (recording != 0) {
            trackStatus.setText(status.isEmpty() ? "Recording · " + count + " fixes" : status);
        } else if (selectedTrack != 0 && !route.isEmpty()) {
            trackStatus.setText(route.size() + " fixes · " + (duration() / 1_000) + " s");
        } else {
            trackStatus.setText(status.isEmpty() ? "Long-press the map to save a waypoint." : status);
        }
        handler.postDelayed(tick, playbackStarted >= 0 ? 100 : 750);
    }

    private void setRoute(List<MapStore.Fix> points) {
        pausePlayback();
        route = points;
        offsets = new long[points.size()];
        for (int index = 1; index < offsets.length; index++) {
            long elapsed = points.get(index).time() - points.get(index - 1).time();
            offsets[index] = offsets[index - 1] + Math.max(1, elapsed);
        }
        playheadIndex = 0;
        playbackOffset = 0;
        timeline.setProgress(0);
        if (map != null) {
            map.getStyle(this::renderRoute);
        }
        refreshPlaybackControls();
    }

    private void renderRoute(Style style) {
        MapStyle.track(style, route);
        MapStyle.playhead(style, route.isEmpty() ? null
            : route.get(selectedTrack == 0 ? route.size() - 1 : playheadIndex));
    }

    private long duration() { return offsets.length == 0 ? 0 : offsets[offsets.length - 1]; }

    private void seek(long position, boolean follow) {
        if (offsets.length == 0) {
            return;
        }
        int index = java.util.Arrays.binarySearch(offsets, position);
        int next = index >= 0 ? index : Math.max(0, -index - 2);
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
            playbackOffset = Math.min(duration(), playbackOffset + (SystemClock.elapsedRealtime() - playbackStarted) * PLAYBACK_SPEED);
            playbackStarted = -1;
        }
        if (playButton != null) {
            refreshPlaybackControls();
        }
    }

    private void refreshPlaybackControls() {
        boolean canPlay = selectedTrack != 0 && duration() > 0;
        playButton.setEnabled(canPlay);
        playButton.setText(playbackStarted < 0 ? "Play 10×" : "Pause");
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
        view.onStart();
        if (selectedTrack != 0 && route.isEmpty()) {
            setRoute(store.fixes(selectedTrack));
        }
    }

    @Override protected void onResume() {
        super.onResume();
        view.onResume();
        updateView();
    }

    @Override protected void onPause() {
        handler.removeCallbacks(tick);
        pausePlayback();
        view.onPause();
        super.onPause();
    }

    @Override protected void onStop() {
        view.onStop();
        super.onStop();
    }

    @Override protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        view.onDestroy();
        super.onDestroy();
    }

    @Override public void onLowMemory() {
        super.onLowMemory();
        view.onLowMemory();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        Bundle mapState = new Bundle();
        view.onSaveInstanceState(mapState);
        state.putBundle("map", mapState);
        state.putLong("selected_track", selectedTrack);
        state.putBoolean("map_centered", centered);
    }
}
