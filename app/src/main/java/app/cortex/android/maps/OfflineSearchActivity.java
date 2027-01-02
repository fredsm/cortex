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
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.Spinner;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public final class OfflineSearchActivity extends Activity {
    static final String NAME = "destination_name";
    static final String GUIDE = "start_guidance";
    static final String ROUTE = "calculate_offline_route";
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable update = this::search;
    private EditText input;
    private Spinner scope;
    private ListView results;
    private TextView empty;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout content = CollectionsActivity.page(this, "Offline search");
        input = new EditText(this);
        input.setSingleLine(true);
        input.setHint("Name, group, address, or lat, lon");
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(240)});
        input.setText(state == null ? "" : state.getString("query", ""));
        content.addView(input);
        scope = new Spinner(this);
        scope.setContentDescription("Search scope");
        ArrayAdapter<String> scopes = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item,
            new String[]{"All saved locations", "Saved places", "Waypoints"});
        scopes.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        scope.setAdapter(scopes);
        scope.setSelection(state == null ? 0 : state.getInt("scope"));
        content.addView(scope);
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
        search();
    }

    private void schedule() {
        handler.removeCallbacks(update);
        handler.postDelayed(update, 150);
    }

    private void search() {
        String query = input.getText().toString().trim();
        int filter = scope.getSelectedItemPosition();
        List<MapStore.SearchResult> items = MapStore.get(this).search(query, filter);
        MapStore.SearchResult coordinates = filter == 0 ? coordinates(query) : null;
        if (coordinates != null) {
            items.add(0, coordinates);
        }
        List<String> labels = new ArrayList<>();
        for (MapStore.SearchResult item : items) {
            labels.add(item.name() + "\n" + item.detail());
        }
        results.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_list_item_1, labels));
        results.setOnItemClickListener((parent, view, position, id) -> choose(items.get(position)));
        empty.setText("No local matches.");
        empty.setVisibility(items.isEmpty() ? View.VISIBLE : View.GONE);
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
            .setPositiveButton("Route offline", (dialog, button) -> returnResult(item, false, true))
            .setNeutralButton("Show on map", (dialog, button) -> returnResult(item, false, false))
            .setNegativeButton("Guide directly", (dialog, button) -> returnResult(item, true, false)).show();
    }

    private void returnResult(MapStore.SearchResult item, boolean guide, boolean route) {
        Intent result = new Intent().putExtra(CollectionsActivity.LATITUDE, item.latitude())
            .putExtra(CollectionsActivity.LONGITUDE, item.longitude()).putExtra(NAME, item.name()).putExtra(GUIDE, guide)
            .putExtra(ROUTE, route);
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

    @Override protected void onDestroy() {
        handler.removeCallbacks(update);
        super.onDestroy();
    }
}
