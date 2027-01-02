package app.cortex.android.maps;

import android.content.Context;
import android.database.sqlite.SQLiteException;
import android.util.AtomicFile;
import android.util.Log;

import app.cortex.android.CortexStorage;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

final class TrackArchive {
    private static final ExecutorService FILES = Executors.newSingleThreadExecutor();

    static void save(Context context, long track) {
        Context app = context.getApplicationContext();
        FILES.execute(() -> {
            try {
                writeIfNeeded(app, track);
            } catch (IOException | SQLiteException error) {
                Log.w("CortexTracks", "Native track file will be retried when Maps reopens", error);
            }
        });
    }

    static void recover(Context context) {
        Context app = context.getApplicationContext();
        FILES.execute(() -> {
            long recording = TrackRecorder.activeTrack();
            try {
                for (MapStore.Track track : MapStore.get(app).tracks()) {
                    if (track.id() != recording) {
                        writeIfNeeded(app, track.id());
                    }
                }
            } catch (IOException | SQLiteException error) {
                Log.w("CortexTracks", "Could not recover native track files", error);
            }
        });
    }

    private static void writeIfNeeded(Context context, long track) throws IOException {
        File folder = new File(CortexStorage.maps(context), "Tracks/track-" + track);
        if (new File(folder, ".complete").isFile()) {
            return;
        }
        MapStore store = MapStore.get(context);
        NativeTrack.Data data = store.nativeTrack(track);
        if (data == null || data.fixes().isEmpty()) {
            return;
        }
        data = withSegments(data, store.isImportedTrack(track));
        CortexStorage.ensureDirectory(folder);
        int part = 0;
        for (int from = 0; from < data.fixes().size(); from += NativeTrack.PART_POINTS) {
            int to = Math.min(from + NativeTrack.PART_POINTS, data.fixes().size());
            int sequence = ++part;
            AtomicFile file = new AtomicFile(new File(folder, "part-" + sequence + ".trk"));
            long started = from == 0 ? data.started() : data.fixes().get(from).time();
            List<NativeTrack.Pause> pauses = new ArrayList<>();
            for (NativeTrack.Pause pause : data.pauses()) {
                if ((pause.afterPoints() > from || from == 0) && pause.afterPoints() <= to) {
                    pauses.add(new NativeTrack.Pause(pause.afterPoints() - from, pause.start(), pause.end()));
                }
            }
            FileOutputStream output = file.startWrite();
            try {
                NativeTrack.write(output, new NativeTrack.Data(started, data.interval(), data.fixes().subList(from, to), pauses),
                    sequence % 1_000);
                file.finishWrite(output);
            } catch (IOException | RuntimeException error) {
                file.failWrite(output);
                throw error;
            }
        }
        if (!new File(folder, ".complete").createNewFile()) {
            throw new IOException("Could not mark track archive complete.");
        }
    }

    static NativeTrack.Data withSegments(NativeTrack.Data data, boolean imported) {
        List<MapStore.Fix> fixes = new ArrayList<>(data.fixes());
        for (TrackTimeline.Segment segment : new TrackTimeline(fixes, imported).segments) {
            int index = segment.start();
            MapStore.Fix fix = fixes.get(index);
            if (index != 0 && !fix.segmentStart()) {
                fixes.set(index, new MapStore.Fix(fix.latitude(), fix.longitude(), fix.time(), fix.elapsedMillis(),
                    true, fix.accuracy(), fix.altitude(), fix.speed(), fix.external()));
            }
        }
        return new NativeTrack.Data(data.started(), data.interval(), fixes, data.pauses());
    }
}
