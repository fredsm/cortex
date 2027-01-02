package app.cortex.android.maps;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.text.InputType;
import android.text.format.Formatter;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Consumer;

public final class MapSourcesActivity extends Activity {
    private static final int IMPORT = 1;
    private static final ExecutorService FILES = Executors.newSingleThreadExecutor();
    private RegionalMapFiles indexes;
    private MapProviders providers;
    private EditText search;
    private EditText callisto;
    private EditText valhalla;
    private TextView status;
    private TextView inventory;
    private Button importButton;
    private Button manage;
    private Future<?> task;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        indexes = SearchIndexes.files(this);
        providers = new MapProviders(this);
        LinearLayout page = CollectionsActivity.page(this, "Map data sources");
        ScrollView scroll = new ScrollView(this);
        page.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(content);

        inventory = CollectionsActivity.label(this, "GSI2 search indexes", 17);
        content.addView(inventory);
        importButton = CollectionsActivity.button(content, "Import GSI2 index", this::pick);
        manage = CollectionsActivity.button(content, "Manage search indexes", this::manage);

        content.addView(CollectionsActivity.label(this, "Remote providers", 19));
        content.addView(CollectionsActivity.label(this, "Remote requests are sent when you choose a provider. Leave an endpoint blank to disable it.", 14));
        search = endpoint(content, "Callisto search URL", state == null ? providers.search() : state.getString("search", ""));
        callisto = endpoint(content, "Callisto routing URL", state == null ? providers.callisto() : state.getString("callisto", ""));
        valhalla = endpoint(content, "Valhalla route URL", state == null ? providers.valhalla() : state.getString("valhalla", ""));
        CollectionsActivity.button(content, "Save endpoints", this::save);
        status = CollectionsActivity.label(this, "", 15);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        content.addView(status);
        runFiles("Checking search indexes…", indexes::list, list -> updateList(list, ""));
    }

    private EditText endpoint(LinearLayout content, String label, String value) {
        content.addView(CollectionsActivity.label(this, label, 14));
        EditText field = new EditText(this);
        field.setSingleLine(true);
        field.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        field.setHint("https://");
        field.setContentDescription(label);
        field.setText(value);
        content.addView(field);
        return field;
    }

    private void save() {
        try {
            boolean saved = providers.save(text(search), text(callisto), text(valhalla));
            status.setText(saved ? "Provider endpoints saved." : "Cortex could not save the endpoints.");
        } catch (IllegalArgumentException invalid) {
            status.setText(invalid.getMessage());
        }
    }

    private void pick() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
        try {
            startActivityForResult(intent, IMPORT);
        } catch (ActivityNotFoundException missing) {
            status.setText("No Android document picker is available.");
        }
    }

    private void manage() {
        runFiles("Opening search indexes…", indexes::list, list -> {
            updateList(list, "");
            String[] options = new String[list.size()];
            for (int index = 0; index < options.length; index++) {
                RegionalMapFiles.Pack pack = list.get(index);
                options[index] = pack.name() + " · " + Formatter.formatFileSize(this, pack.file().length());
            }
            new AlertDialog.Builder(this).setTitle("Installed search indexes").setItems(options, (dialog, which) -> {
                RegionalMapFiles.Pack pack = list.get(which);
                new AlertDialog.Builder(this).setTitle("Remove search index?").setMessage(pack.name())
                    .setNegativeButton("Cancel", null).setPositiveButton("Remove", (confirm, action) ->
                        runFiles("Removing search index…", () -> {
                            indexes.remove(pack);
                            return indexes.list();
                        }, remaining -> updateList(remaining, "Search index removed."))).show();
            }).setNegativeButton("Close", null).show();
        });
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == IMPORT && result == RESULT_OK && data != null && data.getData() != null) {
            Uri uri = data.getData();
            runFiles("Importing GSI2 index…", () -> indexes.importPack(uri), name ->
                runFiles("Checking search indexes…", indexes::list, list -> updateList(list, "Installed " + name + ".")));
        }
    }

    @FunctionalInterface private interface Operation<T> { T run() throws IOException; }

    private <T> void runFiles(String label, Operation<T> operation, Consumer<T> finished) {
        importButton.setEnabled(false);
        manage.setEnabled(false);
        status.setText(label);
        task = FILES.submit(() -> {
            try {
                T result = operation.run();
                runOnUiThread(() -> {
                    if (!isDestroyed()) {
                        importButton.setEnabled(true);
                        finished.accept(result);
                    }
                });
            } catch (IOException | SecurityException failure) {
                runOnUiThread(() -> {
                    if (!isDestroyed()) {
                        importButton.setEnabled(true);
                        manage.setEnabled(true);
                        status.setText(failure instanceof IOException ? failure.getMessage() : "Android could not access the index.");
                    }
                });
            }
        });
    }

    private void updateList(List<RegionalMapFiles.Pack> list, String message) {
        inventory.setText(list.size() + (list.size() == 1 ? " GSI2 search index installed" : " GSI2 search indexes installed"));
        manage.setEnabled(!list.isEmpty());
        status.setText(message);
    }

    private static String text(EditText field) { return field.getText().toString(); }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putString("search", text(search));
        state.putString("callisto", text(callisto));
        state.putString("valhalla", text(valhalla));
    }

    @Override protected void onDestroy() {
        if (task != null) {
            task.cancel(true);
        }
        super.onDestroy();
    }
}
