package app.cortex.android.maps;

import android.net.Uri;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;
import org.maplibre.android.MapLibre;
import org.maplibre.android.module.http.HttpRequestUtil;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import okhttp3.Interceptor;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Response;
import okhttp3.ResponseBody;

/** A single basemap assembled from the matching offline archives. */
final class OfflineTileSet implements AutoCloseable {
    private static final String HOST = "cortex-maps.invalid";
    private static final ConcurrentHashMap<String, OfflineTileSet> ACTIVE = new ConcurrentHashMap<>();
    private static boolean installed;

    private record Archive(OfflineMap map, PmTileReader reader) {}
    private final String id = UUID.randomUUID().toString();
    private final List<OfflineMap> maps;
    private final List<Archive> archives;
    private final boolean vector;
    private final JSONArray layers;
    private final String attribution;
    private final List<String> unsupported;
    private final int minZoom;
    private final int maxZoom;

    static OfflineTileSet create(List<OfflineMap> maps) {
        return new OfflineTileSet(maps);
    }

    private OfflineTileSet(List<OfflineMap> candidates) {
        vector = !candidates.isEmpty() && candidates.get(0).vector();
        List<OfflineMap> available = new ArrayList<>();
        List<Archive> readers = new ArrayList<>();
        List<String> unreadable = new ArrayList<>();
        for (OfflineMap map : candidates) {
            if (candidates.size() > 1) {
                try {
                    readers.add(new Archive(map, new PmTileReader(map.file())));
                } catch (IOException error) {
                    Log.w("CortexMaps", "Could not add PMTiles to the combined basemap", error);
                    unreadable.add(map.title());
                    continue;
                }
            }
            available.add(map);
        }

        readers.sort(Comparator.comparingDouble((Archive archive) -> archive.map().bounds().area())
            .thenComparing(Comparator.comparingInt((Archive archive) -> archive.map().minZoom()).reversed())
            .thenComparing(archive -> archive.map().file().getName()));
        maps = available;
        archives = readers;
        unsupported = unreadable;
        minZoom = maps.stream().mapToInt(OfflineMap::minZoom).min().orElse(0);
        maxZoom = Math.min(PmTileReader.MAX_ZOOM, maps.stream().mapToInt(OfflineMap::maxZoom).max().orElse(0));
        var vectorLayers = new LinkedHashMap<String, JSONObject>();
        var credits = new LinkedHashSet<String>();
        for (OfflineMap map : maps) {
            if (!map.attribution().trim().isEmpty()) {
                credits.add(map.attribution());
            }
            if (map.vector()) {
                for (int i = 0; i < map.layers().length(); i++) {
                    JSONObject layer = map.layers().optJSONObject(i);
                    if (layer != null && !layer.optString("id").isEmpty()) {
                        vectorLayers.putIfAbsent(layer.optString("id"), layer);
                    }
                }
            }
        }
        layers = new JSONArray(vectorLayers.values());
        attribution = String.join(" · ", credits);
    }

    boolean vector() { return vector; }
    int size() { return maps.size(); }
    String title() { return maps.isEmpty() ? "" : maps.get(0).title(); }
    int minZoom() { return minZoom; }
    int maxZoom() { return maxZoom; }
    JSONArray layers() { return layers; }
    String attribution() { return attribution; }
    List<String> unsupported() { return unsupported; }

    String directUrl() {
        return maps.size() == 1 ? "pmtiles://" + Uri.fromFile(maps.get(0).file()) : null;
    }

    String tileUrl() {
        return "https://" + HOST + "/" + id + "/{z}/{x}/{y}";
    }

    void attach() {
        if (maps.size() <= 1) {
            return;
        }
        install();
        ACTIVE.put(id, this);
    }

    @Override public void close() {
        ACTIVE.remove(id, this);
        if (installed && ACTIVE.isEmpty()) {
            MapLibre.setConnected(null);
        }
    }

    private static synchronized void install() {
        if (!installed) {
            HttpRequestUtil.setOkHttpClient(new OkHttpClient.Builder().addInterceptor(OfflineTileSet::request).build());
            installed = true;
        }
        // MapLibre treats these URLs as network resources. They are served entirely in-process.
        MapLibre.setConnected(true);
    }

    private static Response request(Interceptor.Chain chain) throws IOException {
        var request = chain.request();
        if (!HOST.equals(request.url().host())) {
            return chain.proceed(request);
        }
        List<String> path = request.url().pathSegments();
        PmTileReader.Tile tile = null;
        if (path.size() == 4) {
            OfflineTileSet source = ACTIVE.get(path.get(0));
            if (source != null) {
                try {
                    tile = source.tile(Integer.parseInt(path.get(1)), Integer.parseInt(path.get(2)), Integer.parseInt(path.get(3)));
                } catch (NumberFormatException ignored) {
                    // An invalid tile URL receives the same response as an absent tile.
                }
            }
        }
        return new Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
            .code(tile == null ? 404 : 200).message(tile == null ? "Tile not found" : "OK")
            .header("Cache-Control", "max-age=86400")
            .body(tile == null ? ResponseBody.create(null, new byte[0])
                : ResponseBody.create(MediaType.parse(tile.type()), tile.bytes()))
            .build();
    }

    PmTileReader.Tile tile(int zoom, int x, int y) {
        if (zoom < 0 || zoom > PmTileReader.MAX_ZOOM || x < 0 || y < 0 || x >= (1 << zoom) || y >= (1 << zoom)) {
            return null;
        }
        double width = 1 << zoom;
        double west = 360 * x / width - 180;
        double east = 360 * (x + 1) / width - 180;
        double north = latitude(y, width);
        double south = latitude(y + 1, width);
        for (Archive archive : archives) {
            OfflineMap map = archive.map();
            if (zoom < map.minZoom() || zoom > map.maxZoom() || !map.bounds().intersects(west, south, east, north)) {
                continue;
            }
            try {
                PmTileReader.Tile tile = archive.reader().tile(zoom, x, y);
                if (tile != null) {
                    return tile;
                }
            } catch (IOException error) {
                Log.w("CortexMaps", "Could not read a tile from " + map.title(), error);
            }
        }
        return null;
    }

    private static double latitude(int tileY, double width) {
        return Math.toDegrees(Math.atan(Math.sinh(Math.PI * (1 - 2 * tileY / width))));
    }
}
