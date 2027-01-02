package app.cortex.android.maps;

import android.net.Uri;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.maplibre.android.maps.Style;
import org.maplibre.android.style.sources.GeoJsonSource;
import org.maplibre.geojson.Feature;
import org.maplibre.geojson.FeatureCollection;
import org.maplibre.geojson.MultiLineString;
import org.maplibre.geojson.Point;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

final class MapStyle {
    private MapStyle() {}

    static Style.Builder build(OfflineMap archive) throws JSONException {
        JSONObject sources = new JSONObject();
        JSONArray layers = new JSONArray().put(layer("background", "background", null)
            .put("paint", new JSONObject().put("background-color", "#182627")));
        if (archive != null) {
            JSONObject source = new JSONObject()
                .put("type", archive.vector() ? "vector" : "raster")
                .put("url", "pmtiles://" + Uri.fromFile(archive.file()))
                .put("attribution", archive.attribution());
            if (archive.vector()) {
                for (String geometry : new String[]{"Polygon", "LineString", "Point"}) {
                    for (int index = 0; index < archive.layers().length(); index++) {
                        String sourceLayer = archive.layers().getJSONObject(index).getString("id");
                        layers.put(vectorLayer(geometry, sourceLayer, index));
                    }
                }
            } else {
                source.put("tileSize", 256);
                layers.put(layer("offline-imagery", "raster", "offline"));
            }
            sources.put("offline", source);
        }
        overlay(sources, layers, "track", "line", new JSONObject().put("line-color", "#5BD8FF").put("line-width", 4));
        overlay(sources, layers, "waypoints", "circle", pointPaint("#CEF57A", 7));
        overlay(sources, layers, "places", "circle", pointPaint("#FF97BF", 8));
        overlay(sources, layers, "parking", "circle", pointPaint("#BD9CFF", 9));
        overlay(sources, layers, "playhead", "circle", pointPaint("#FFB66C", 8));
        return new Style.Builder().fromJson(new JSONObject().put("version", 8).put("sources", sources)
            .put("layers", layers).toString());
    }

    private static JSONObject vectorLayer(String geometry, String sourceLayer, int index) throws JSONException {
        String name = sourceLayer.toLowerCase(Locale.ROOT);
        boolean water = name.contains("water") || name.contains("ocean");
        boolean park = name.contains("park") || name.contains("landcover") || name.contains("landuse");
        String type;
        JSONObject paint = new JSONObject();
        switch (geometry) {
            case "Polygon" -> {
                type = "fill";
                paint.put("fill-color", water ? "#244E68" : park ? "#294539" : "#445352");
                paint.put("fill-opacity", water ? 1 : 0.78);
            }
            case "LineString" -> {
                type = "line";
                paint.put("line-color", water ? "#528AA5" : name.contains("road") || name.contains("transport") ? "#E5D2A6" : "#90A7A0");
                paint.put("line-width", 1.4);
            }
            default -> {
                type = "circle";
                paint.put("circle-color", "#C3B9A2").put("circle-radius", 2);
            }
        }
        return layer("offline-" + geometry + "-" + index, type, "offline")
            .put("source-layer", sourceLayer)
            .put("filter", new JSONArray().put("==").put("$type").put(geometry))
            .put("paint", paint);
    }

    private static JSONObject pointPaint(String color, int radius) throws JSONException {
        return new JSONObject().put("circle-color", color).put("circle-radius", radius)
            .put("circle-stroke-color", "#172526").put("circle-stroke-width", 2);
    }

    private static JSONObject layer(String id, String type, String source) throws JSONException {
        return new JSONObject().put("id", id).put("type", type).put("source", source);
    }

    private static void overlay(JSONObject sources, JSONArray layers, String id, String type, JSONObject paint)
        throws JSONException {
        sources.put(id, new JSONObject().put("type", "geojson").put("data", new JSONObject()
            .put("type", "FeatureCollection").put("features", new JSONArray())));
        layers.put(layer(id, type, id).put("paint", paint));
    }

    static void waypoints(Style style, List<MapStore.Waypoint> waypoints) {
        GeoJsonSource source = style.getSourceAs("waypoints");
        List<Feature> features = new ArrayList<>();
        for (MapStore.Waypoint waypoint : waypoints) {
            features.add(Feature.fromGeometry(Point.fromLngLat(waypoint.longitude(), waypoint.latitude())));
        }
        source.setGeoJson(FeatureCollection.fromFeatures(features));
    }

    static void parking(Style style, MapStore.Parking parking) {
        GeoJsonSource source = style.getSourceAs("parking");
        if (parking == null) {
            source.setGeoJson(FeatureCollection.fromFeatures(Collections.emptyList()));
        } else {
            source.setGeoJson(Feature.fromGeometry(Point.fromLngLat(parking.longitude(), parking.latitude())));
        }
    }

    static void places(Style style, List<MapStore.Place> places) {
        GeoJsonSource source = style.getSourceAs("places");
        List<Feature> features = new ArrayList<>();
        for (MapStore.Place place : places) {
            features.add(Feature.fromGeometry(Point.fromLngLat(place.longitude(), place.latitude())));
        }
        source.setGeoJson(FeatureCollection.fromFeatures(features));
    }

    static void track(Style style, List<MapStore.Fix> fixes, List<TrackTimeline.Segment> segments) {
        GeoJsonSource source = style.getSourceAs("track");
        List<List<Point>> lines = new ArrayList<>();
        // Keep the original fixes. Thin each displayed segment independently and retain both ends.
        int stride = Math.max(1, fixes.size() / 5_000);
        for (TrackTimeline.Segment segment : segments) {
            if (segment.end() - segment.start() < 2) {
                continue;
            }
            List<Point> points = new ArrayList<>();
            for (int index = segment.start(); index < segment.end() - 1; index += stride) {
                points.add(point(fixes.get(index)));
            }
            points.add(point(fixes.get(segment.end() - 1)));
            lines.add(points);
        }
        if (lines.isEmpty()) {
            source.setGeoJson(FeatureCollection.fromFeatures(Collections.emptyList()));
        } else {
            source.setGeoJson(Feature.fromGeometry(MultiLineString.fromLngLats(lines)));
        }
    }

    static void playhead(Style style, MapStore.Fix fix) {
        GeoJsonSource source = style.getSourceAs("playhead");
        if (fix == null) {
            source.setGeoJson(FeatureCollection.fromFeatures(Collections.emptyList()));
        } else {
            source.setGeoJson(Feature.fromGeometry(point(fix)));
        }
    }

    private static Point point(MapStore.Fix fix) {
        return Point.fromLngLat(fix.longitude(), fix.latitude());
    }
}
