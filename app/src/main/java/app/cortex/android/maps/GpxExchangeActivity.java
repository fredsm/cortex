package app.cortex.android.maps;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.database.sqlite.SQLiteException;
import android.net.Uri;
import android.os.Bundle;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class GpxExchangeActivity extends Activity {
    private static final int IMPORT = 1;
    private static final int EXPORT = 2;
    private static final int IMPORT_TRK = 3;
    private static final int EXPORT_TRK = 4;
    private static final ExecutorService DOCUMENT_IO = Executors.newSingleThreadExecutor();
    private static final String GPX_MIME = "application/gpx+xml";

    private MapStore store;
    private TextView status;
    private LinearLayout actions;
    private long group = MapStore.DEFAULT_GROUP;
    private long track;
    private boolean exportTracks;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        store = MapStore.get(this);
        if (state != null) {
            group = state.getLong("group", MapStore.DEFAULT_GROUP);
            track = state.getLong("track");
            exportTracks = state.getBoolean("tracks");
        }
        LinearLayout content = CollectionsActivity.page(this, "Track & waypoint files");
        actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.VERTICAL);
        content.addView(actions);
        CollectionsActivity.button(actions, "Import GPX", () -> pickGroup(true));
        CollectionsActivity.button(actions, "Export tracks as GPX", () -> pickTrack(false));
        CollectionsActivity.button(actions, "Export waypoints", () -> pickGroup(false));
        CollectionsActivity.button(actions, "Import Callisto TRK", () -> openNativeDocument(false, ""));
        CollectionsActivity.button(actions, "Export Callisto TRK", () -> pickTrack(true));
        status = CollectionsActivity.label(this, "", 15);
        status.setAccessibilityLiveRegion(TextView.ACCESSIBILITY_LIVE_REGION_POLITE);
        content.addView(status);
    }

    private void pickGroup(boolean importing) {
        List<MapStore.Group> groups = store.groups();
        List<String> options = new ArrayList<>();
        if (!importing) {
            options.add("All waypoints");
        }
        for (MapStore.Group item : groups) {
            options.add(item.name() + " · " + item.points());
        }
        new AlertDialog.Builder(this).setTitle(importing ? "Waypoint import group" : "Choose waypoints to export")
            .setItems(options.toArray(new String[0]), (dialog, index) -> {
                group = !importing && index == 0 ? 0 : groups.get(importing ? index : index - 1).id();
                exportTracks = false;
                if (importing) {
                    openDocument(false, "");
                } else if (store.waypoints(group).isEmpty()) {
                    status.setText("There are no waypoints to export.");
                } else {
                    openDocument(true, "Cortex-waypoints.gpx");
                }
            }).setNegativeButton("Cancel", null).show();
    }

    private void pickTrack(boolean nativeFormat) {
        List<MapStore.Track> tracks = savedTracks();
        if (tracks.isEmpty()) {
            status.setText("There are no saved tracks to export.");
            return;
        }
        List<String> options = new ArrayList<>();
        if (!nativeFormat) {
            options.add("All saved tracks");
        }
        tracks.forEach(item -> options.add(item.title() + " · " + item.points() + " fixes"));
        new AlertDialog.Builder(this).setTitle("Choose a track to export")
            .setItems(options.toArray(new String[0]), (dialog, index) -> {
                track = nativeFormat ? tracks.get(index).id() : index == 0 ? 0 : tracks.get(index - 1).id();
                exportTracks = true;
                if (nativeFormat) {
                    if (tracks.get(index).points() > NativeTrack.MAX_ENTRIES) {
                        status.setText("This track exceeds the Callisto file limit. Export as GPX.");
                    } else {
                        openNativeDocument(true, "Cortex-track-" + track + ".trk");
                    }
                    return;
                }
                openDocument(true, track == 0 ? "Cortex-tracks.gpx" : "Cortex-track-" + track + ".gpx");
            }).setNegativeButton("Cancel", null).show();
    }

    private List<MapStore.Track> savedTracks() {
        List<MapStore.Track> tracks = store.tracks();
        tracks.removeIf(item -> item.id() == TrackRecorder.activeTrack());
        return tracks;
    }

    private void openDocument(boolean exporting, String filename) {
        Intent intent = new Intent(exporting ? Intent.ACTION_CREATE_DOCUMENT : Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE).setType(exporting ? GPX_MIME : "*/*");
        if (exporting) {
            intent.putExtra(Intent.EXTRA_TITLE, filename);
        }
        try {
            startActivityForResult(intent, exporting ? EXPORT : IMPORT);
        } catch (ActivityNotFoundException missing) {
            status.setText("No Android document picker is available.");
        }
    }

    private void openNativeDocument(boolean exporting, String filename) {
        Intent intent = new Intent(exporting ? Intent.ACTION_CREATE_DOCUMENT : Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE).setType(exporting ? "application/octet-stream" : "*/*");
        if (exporting) {
            intent.putExtra(Intent.EXTRA_TITLE, filename);
        }
        try {
            startActivityForResult(intent, exporting ? EXPORT_TRK : IMPORT_TRK);
        } catch (ActivityNotFoundException missing) {
            status.setText("No Android document picker is available.");
        }
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request < IMPORT || request > EXPORT_TRK || result != RESULT_OK || data == null || data.getData() == null) {
            return;
        }
        Uri uri = data.getData();
        long chosenGroup = group;
        long chosenTrack = track;
        boolean tracks = exportTracks;
        setBusy(true);
        boolean importing = request == IMPORT || request == IMPORT_TRK;
        String format = request >= IMPORT_TRK ? "TRK" : "GPX";
        status.setText((importing ? "Importing " : "Exporting ") + format + "…");
        DOCUMENT_IO.execute(() -> {
            try {
                String message = switch (request) {
                    case IMPORT -> importDocument(uri, chosenGroup);
                    case IMPORT_TRK -> importNative(uri);
                    case EXPORT_TRK -> exportNative(uri, chosenTrack);
                    default -> exportDocument(uri, chosenGroup, chosenTrack, tracks);
                };
                finishTransfer(message);
            } catch (IOException | SQLiteException | SecurityException | IllegalArgumentException error) {
                finishTransfer(error instanceof IOException && error.getMessage() != null
                    ? error.getMessage() : "Cortex could not " + (importing ? "import" : "write") + " this " + format + " file.");
            }
        });
    }

    private String importNative(Uri uri) throws IOException {
        try (InputStream input = getContentResolver().openInputStream(uri)) {
            if (input == null) {
                throw new IOException("Android could not open this TRK file.");
            }
            NativeTrack.Data data = NativeTrack.read(input);
            long id = store.importNativeTrack(data, "");
            TrackArchive.save(this, id);
            return "Imported Callisto track · " + data.fixes().size() + " fixes.";
        }
    }

    private String exportNative(Uri uri, long track) throws IOException {
        NativeTrack.Data data = store.nativeTrack(track);
        if (data == null || data.fixes().size() + data.pauses().size() > NativeTrack.MAX_ENTRIES) {
            throw new IOException("This track is unavailable or exceeds the Callisto file limit. Try GPX.");
        }
        try (OutputStream output = getContentResolver().openOutputStream(uri, "wt")) {
            if (output == null) {
                throw new IOException("Android could not create the TRK file.");
            }
            NativeTrack.write(output, TrackArchive.withSegments(data, store.isImportedTrack(track)), 0);
            return "Exported Callisto track · " + data.fixes().size() + " fixes.";
        }
    }

    private String importDocument(Uri uri, long targetGroup) throws IOException {
        GpxFile.Data imported;
        try (InputStream input = getContentResolver().openInputStream(uri)) {
            if (input == null) {
                throw new IOException("Android could not open this GPX file.");
            }
            imported = GpxFile.read(input);
        }
        store.importGpx(imported, targetGroup);
        return counts("Imported", imported.tracks().size(), imported.waypoints().size());
    }

    private String exportDocument(Uri uri, long chosenGroup, long chosenTrack, boolean tracks) throws IOException {
        List<MapStore.Track> selected = tracks ? savedTracks() : Collections.emptyList();
        if (tracks && chosenTrack != 0) {
            selected.removeIf(item -> item.id() != chosenTrack);
        }
        List<MapStore.Waypoint> waypoints = tracks ? Collections.emptyList() : store.waypoints(chosenGroup);
        if (selected.isEmpty() && waypoints.isEmpty()) {
            throw new IOException("There is no selected data to export.");
        }
        try (OutputStream output = getContentResolver().openOutputStream(uri, "wt")) {
            if (output == null) {
                throw new IOException("Android could not create the GPX file.");
            }
            GpxFile.write(output, waypoints, () -> selected.stream()
                .map(item -> new GpxFile.Track(item.title(), store.fixes(item.id()), item.imported())).iterator());
        }
        return counts("Exported", selected.size(), waypoints.size());
    }

    private static String counts(String action, int tracks, int waypoints) {
        return action + " " + tracks + (tracks == 1 ? " track" : " tracks")
            + " and " + waypoints + (waypoints == 1 ? " waypoint." : " waypoints.");
    }

    private void finishTransfer(String message) {
        runOnUiThread(() -> {
            if (!isDestroyed()) {
                setBusy(false);
                status.setText(message);
            }
        });
    }

    private void setBusy(boolean busy) {
        for (int index = 0; index < actions.getChildCount(); index++) {
            actions.getChildAt(index).setEnabled(!busy);
        }
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putLong("group", group);
        state.putLong("track", track);
        state.putBoolean("tracks", exportTracks);
    }
}
