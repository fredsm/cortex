package app.cortex.android.maps;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputFilter;
import android.text.TextWatcher;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.Spinner;
import android.widget.TextView;

import java.io.IOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

public final class OfflineSearchActivity extends Activity {
    static final String NAME = "destination_name";
    static final String DESTINATION = "select_destination";
    static final String PERSONAL = "personal_search";
    static final String GUIDE = "start_guidance";
    static final String ROUTE = "calculate_offline_route";
    private static final ExecutorService SEARCH_IO = Executors.newFixedThreadPool(2);
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable update = this::search;
    private EditText input;
    private Spinner scope;
    private ListView results;
    private TextView empty;
    private Button remote;
    private Future<?> running;
    private long revision;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout content = CollectionsActivity.page(this, "Map search");
        input = new EditText(this);
        input.setSingleLine(true);
        input.setHint("Name, group, address, or lat, lon");
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(240)});
        input.setText(state == null ? "" : state.getString("query", ""));
        content.addView(input);
        scope = new Spinner(this);
        scope.setContentDescription("Search scope");
        ArrayAdapter<String> scopes = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item,
            new String[]{"All local sources", "Saved places", "Waypoints", "Map data", "Personal locations"});
        scopes.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        scope.setAdapter(scopes);
        scope.setSelection(state == null ? getIntent().getBooleanExtra(PERSONAL, false) ? 4 : 0 : state.getInt("scope"));
        content.addView(scope);
        LinearLayout actions = new LinearLayout(this);
        content.addView(actions);
        CollectionsActivity.button(actions, "Data sources", () -> startActivity(new Intent(this, MapSourcesActivity.class)));
        remote = CollectionsActivity.button(actions, "Search remote", this::searchRemote);
        empty = CollectionsActivity.label(this, "", 15);
        content.addView(empty);
        results = new ListView(this);
        content.addView(results, new LinearLayout.LayoutParams(-1, 0, 1));
        input.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence text, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence text, int start, int before, int count) { schedule(); }
            @Override public void afterTextChanged(Editable text) {}
        });
        scope.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> parent, View view, int position, long id) { schedule(); }
            @Override public void onNothingSelected(AdapterView<?> parent) {}
        });
    }

    private void schedule() {
        invalidate();
        handler.removeCallbacks(update);
        handler.postDelayed(update, 150);
    }

    private void search() {
        doSearch(null);
    }

    private void searchRemote() {
        String address = new MapProviders(this).search();
        if (address.isEmpty()) {
            showStatus("Set a Callisto search endpoint in Data sources.");
            return;
        }
        try {
            doSearch(RemoteMaps.endpoint(address));
        } catch (IllegalArgumentException invalid) {
            showStatus(invalid.getMessage());
        }
    }

    private void doSearch(URI endpoint) {
        invalidate();
        handler.removeCallbacks(update);
        long generation = revision;
        String query = input.getText().toString().trim();
        int filter = scope.getSelectedItemPosition();
        MapStore.SearchResult coordinate = coordinates(query);
        List<MapStore.SearchResult> saved = filter == 3 ? new ArrayList<>() : MapStore.get(this).search(query, filter);
        if (coordinate != null && filter == 0) {
            saved.add(0, coordinate);
        }
        boolean geographic = (filter == 0 || filter == 3) && !query.isEmpty() && coordinate == null;
        remote.setEnabled(geographic && endpoint == null);
        publish(saved, geographic ? endpoint == null ? "Searching local indexesâ€¦" : "Searching remote providerâ€¦" : "");
        if (!geographic) {
            return;
        }
        var context = getApplicationContext();
        running = SEARCH_IO.submit(() -> {
            LinkedHashSet<MapStore.SearchResult> matches = new LinkedHashSet<>(saved);
            String notice = "";
            try {
                SearchIndexes.Results indexes = SearchIndexes.search(context, query);
                matches.addAll(indexes.hits());
                if (indexes.damaged()) {
                    notice = "A GSI2 index could not be read.";
                } else if (indexes.incomplete()) {
                    notice = "Search limit reached. Refine the query or remove unused indexes.";
                }
            } catch (IOException failure) {
                notice = "Cortex could not read the local search indexes.";
            }
            if (endpoint != null && !Thread.currentThread().isInterrupted()) {
                try {
                    for (RemoteMaps.Hit hit : RemoteMaps.search(endpoint, query)) {
                        String detail = hit.detail().isEmpty() ? "Remote result" : "Remote Â· " + hit.detail();
                        matches.add(new MapStore.SearchResult(hit.name(), hit.latitude(), hit.longitude(), detail, 0));
                    }
                } catch (IOException failure) {
                    notice = failure.getMessage() == null ? "The remote search failed." : failure.getMessage();
                }
            }
            String status = notice;
            handler.post(() -> {
                if (generation == revision && !isDestroyed()) {
                    running = null;
                    remote.setEnabled(true);
                    publish(new ArrayList<>(matches), status);
                }
            });
        });
    }

    private void invalidate() {
        revision++;
        if (running != null) {
            running.cancel(true);
            running = null;
        }
    }

    private void publish(List<MapStore.SearchResult> items, String status) {
        List<String> labels = new ArrayList<>();
        for (MapStore.SearchResult item : items) {
            labels.add(item.name() + "\n" + item.detail());
        }
        results.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_list_item_1, labels));
        results.setOnItemClickListener((parent, view, position, id) -> choose(items.get(position)));
        showStatus(status.isEmpty() && items.isEmpty() ? "No matches." : status);
    }

    private void showStatus(String status) {
        empty.setText(status);
        empty.setVisibility(status.isEmpty() ? View.GONE : View.VISIBLE);
    }

    private static MapStore.SearchResult coordinates(String query) {
        String[] parts = query.split(",", -1);
        if (parts.length != 2) {
            return null;
        }
        try {
            double lat = Double.parseDouble(parts[0].trim());
            double lon = Double.parseDouble(parts[1].trim());
            if (Double.isFinite(lat) && Double.isFinite(lon) && Math.abs(lat) <= 90 && Math.abs(lon) <= 180) {
                return new MapStore.SearchResult(String.format(Locale.US, "%.6f, %.6f", lat, lon),
                    lat, lon, "Entered coordinates", 0);
            }
        } catch (NumberFormatException ignored) {
            // A text query containing a comma can still match saved locations.
        }
        return null;
    }

    private void choose(MapStore.SearchResult item) {
        String coordinates = String.format(Locale.US, "%.6f, %.6f", item.latitude(), item.longitude());
        new AlertDialog.Builder(this).setTitle(item.name()).setMessage(item.detail() + "\n" + coordinates)
            .setPositiveButton("Plan route", (dialog, button) -> returnResult(item, false, true))
            .setNeutralButton(getIntent().getBooleanExtra(DESTINATION, false) ? "Set destination" : "Show on map",
                (dialog, button) -> returnResult(item, false, false))
            .setNegativeButton("Guide directly", (dialog, button) -> returnResult(item, true, false)).show();
    }

    private void returnResult(MapStore.SearchResult item, boolean guide, boolean route) {
        Intent result = new Intent().putExtra(CollectionsActivity.LATITUDE, item.latitude())
            .putExtra(CollectionsActivity.LONGITUDE, item.longitude()).putExtra(NAME, item.name()).putExtra(GUIDE, guide)
            .putExtra(ROUTE, route).putExtra(DESTINATION, getIntent().getBooleanExtra(DESTINATION, false));
        if (item.group() != 0) {
            result.putExtra(CollectionsActivity.MAP_GROUP, item.group());
        }
        setResult(RESULT_OK, result);
        finish();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putString("query", input.getText().toString());
        state.putInt("scope", scope.getSelectedItemPosition());
    }

    @Override protected void onResume() {
        super.onResume();
        search();
    }

    @Override protected void onPause() {
        handler.removeCallbacks(update);
        invalidate();
        super.onPause();
    }
}
