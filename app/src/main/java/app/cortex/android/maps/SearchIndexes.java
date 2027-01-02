package app.cortex.android.maps;

import android.content.Context;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

final class SearchIndexes {
    record Results(List<MapStore.SearchResult> hits, boolean incomplete, boolean damaged) {}

    private static final int MAX_INDEXES = 16;

    static RegionalMapFiles files(Context context) {
        return new RegionalMapFiles(context, "Search", ".gsi2", "search_indexes", Gsi2Index::new);
    }

    static Results search(Context context, String query) throws IOException {
        List<RegionalMapFiles.Pack> indexes = files(context).list();
        Gsi2Index.Budget budget = new Gsi2Index.Budget();
        List<Gsi2Index.Hit> matches = new ArrayList<>();
        boolean damaged = false;
        for (int i = 0; i < Math.min(MAX_INDEXES, indexes.size()) && budget.remaining > 0; i++) {
            try (Gsi2Index index = new Gsi2Index(indexes.get(i).file())) {
                matches.addAll(index.search(query, budget));
            } catch (InterruptedIOException cancelled) {
                throw cancelled;
            } catch (IOException invalid) {
                damaged = true;
            }
        }
        matches.sort(Gsi2Index.ORDER);
        LinkedHashSet<MapStore.SearchResult> unique = new LinkedHashSet<>();
        for (Gsi2Index.Hit hit : matches) {
            String detail = "Map data · " + hit.kind() + (hit.address().isEmpty() ? "" : " · " + hit.address())
                + (hit.category().isEmpty() ? "" : " · " + hit.category());
            unique.add(new MapStore.SearchResult(hit.name(), hit.latitude(), hit.longitude(), detail, 0));
            if (unique.size() >= Gsi2Index.RESULT_LIMIT) {
                break;
            }
        }
        return new Results(new ArrayList<>(unique), budget.limited || budget.remaining == 0 || indexes.size() > MAX_INDEXES, damaged);
    }

    private SearchIndexes() {}
}
