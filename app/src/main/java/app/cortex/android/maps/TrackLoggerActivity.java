package app.cortex.android.maps;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.database.sqlite.SQLiteException;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import app.cortex.android.CortexStorage;

import java.io.File;
import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class TrackLoggerActivity extends Activity {
    static final String START = "app.cortex.android.maps.LOGGER_START";
    static final String HISTORY = "app.cortex.android.maps.LOGGER_HISTORY";
    private static final int LOCATION_PERMISSION = 1;
    private static final int NOTIFICATION_PERMISSION = 2;
    private static final ExecutorService HISTORY_IO = Executors.newSingleThreadExecutor();

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable tick = this::refresh;
    private MapStore store;
    private TextView status;
    private TextView metrics;
    private String savedMetrics = "";
    private Button record;
    private Button pause;
    private Button interval;
    private AlertDialog stationaryPrompt;
    private String entry;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        entry = state == null ? getIntent().getAction() : null;
        try {
            CortexStorage.ensureDirectory(new File(CortexStorage.maps(this), "Data"));
            store = MapStore.get(this);
        } catch (IOException failure) {
            notice("Cortex could not open track storage.");
            finish();
            return;
        }
        LinearLayout content = CollectionsActivity.page(this, "Track Logger");
        status = CollectionsActivity.label(this, "", 17);
        status.setGravity(android.view.Gravity.CENTER);
        content.addView(status);
        metrics = CollectionsActivity.label(this, "", 16);
        metrics.setGravity(android.view.Gravity.CENTER);
        content.addView(metrics);
        record = CollectionsActivity.button(content, "Start recording", () -> {
            if (TrackRecorder.activeTrack() == 0) {
                requestStart();
            } else {
                TrackRecorder.stop(this);
            }
        });
        record.setMinimumHeight((int) (64 * getResources().getDisplayMetrics().density));
        pause = CollectionsActivity.button(content, "Pause recording", () -> TrackRecorder.togglePause(this));
        interval = CollectionsActivity.button(content, TrackTools.intervalLabel(this),
            () -> TrackTools.chooseInterval(this, () -> interval.setText(TrackTools.intervalLabel(this))));
        CollectionsActivity.styleToolButton(interval, 0xFF236397);
        LinearLayout shortcuts = new LinearLayout(this);
        content.addView(shortcuts);
        CollectionsActivity.rowButton(shortcuts, "Open Maps", () -> startActivity(new Intent(this, MapsActivity.class)));
        CollectionsActivity.rowButton(shortcuts, "History", this::history);
        CollectionsActivity.button(content, "Track files", () -> startActivity(new Intent(this, GpxExchangeActivity.class)));
    }

    private void history() {
        TrackTools.history(this, store, track -> startActivity(new Intent(this, MapsActivity.class)
            .putExtra(MapsActivity.SELECTED_TRACK, track)));
    }

    private void requestStart() {
        if (TrackRecorder.activeTrack() == 0 && TrackTools.canStart(this, LOCATION_PERMISSION, NOTIFICATION_PERMISSION)) {
            startRecording();
        }
    }

    private void startRecording() {
        try {
            startForegroundService(new Intent(this, TrackRecorder.class));
        } catch (IllegalStateException | SecurityException failure) {
            notice("Cortex could not start the track logger.");
        }
    }

    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] grants) {
        super.onRequestPermissionsResult(request, permissions, grants);
        if (request == LOCATION_PERMISSION) {
            if (TrackRecorder.hasPreciseLocation(this)) {
                requestStart();
            } else {
                notice("Enable precise location to record a track.");
            }
        } else if (request == NOTIFICATION_PERMISSION) {
            startRecording();
        }
    }

    @Override protected void onResume() {
        super.onResume();
        if (store == null) {
            return;
        }
        String action = entry;
        entry = null;
        if (START.equals(action)) {
            requestStart();
        } else if (HISTORY.equals(action)) {
            history();
        }
        if (TrackRecorder.activeTrack() == 0) {
            HISTORY_IO.execute(() -> {
                try {
                    String summary = store.latestRecordingSummary();
                    handler.post(() -> savedMetrics = summary);
                } catch (SQLiteException failure) {
                    android.util.Log.w("CortexTrackLogger", "Could not read the last recording summary", failure);
                }
            });
        }
        refresh();
    }

    @Override protected void onPause() {
        handler.removeCallbacks(tick);
        if (stationaryPrompt != null) {
            stationaryPrompt.dismiss();
        }
        super.onPause();
    }

    private void refresh() {
        boolean recording = TrackRecorder.activeTrack() != 0;
        String message = TrackRecorder.status();
        if (message.isEmpty()) {
            message = recording ? "Recording" : "Ready to record";
        }
        if (recording) {
            message += " · " + TrackRecorder.pointCount() + " fixes";
        }
        updateText(status, message);
        String summary = TrackRecorder.metricsSummary();
        String visibleMetrics = recording || !summary.isEmpty() ? summary : savedMetrics;
        metrics.setVisibility(visibleMetrics.isEmpty() ? View.GONE : View.VISIBLE);
        updateText(metrics, visibleMetrics);
        updateText(record, recording ? "Stop recording" : "Start recording");
        var tint = android.content.res.ColorStateList.valueOf(recording ? 0xFFC46C5D : 0xFF397D68);
        if (!tint.equals(record.getBackgroundTintList())) {
            record.setBackgroundTintList(tint);
        }
        pause.setVisibility(recording ? View.VISIBLE : View.GONE);
        updateText(pause, TrackRecorder.paused() ? "Resume recording" : "Pause recording");
        if (TrackRecorder.reminding() && stationaryPrompt == null) {
            stationaryPrompt = TrackTools.stationaryPrompt(this);
            stationaryPrompt.setOnDismissListener(dialog -> stationaryPrompt = null);
        } else if (!TrackRecorder.reminding() && stationaryPrompt != null) {
            stationaryPrompt.dismiss();
        }
        handler.postDelayed(tick, 750);
    }

    private static void updateText(TextView view, String text) {
        if (!android.text.TextUtils.equals(view.getText(), text)) {
            view.setText(text);
        }
    }

    private void notice(String text) {
        Toast.makeText(this, text, Toast.LENGTH_SHORT).show();
    }
}
