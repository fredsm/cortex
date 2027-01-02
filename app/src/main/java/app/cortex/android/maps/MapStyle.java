package app.cortex.android.maps;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.maplibre.android.maps.Style;
import org.maplibre.android.style.sources.GeoJsonSource;
import org.maplibre.geojson.Feature;
import org.maplibre.geojson.FeatureCollection;
import org.maplibre.geojson.LineString;
import org.maplibre.geojson.MultiLineString;
import org.maplibre.geojson.Point;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

final class MapStyle {
    private MapStyle() {}

    static Style.Builder build(OfflineTileSet archive, MapLayers settings) throws JSONException {
        JSONObject sources = new JSONObject();
        JSONArray layers = new JSONArray().put(layer("background", "background", null)
            .put("paint", new JSONObject().put("background-color",
                archive == null || archive.vector() ? "#E8E5DA" : "#1D2830")));
        if (archive != null && archive.size() > 0) {
            JSONObject source = new JSONObject()
                .put("type", archive.vector() ? "vector" : "raster")
                .put("attribution", archive.attribution());
            if (archive.directUrl() != null) {
                source.put("url", archive.directUrl());
            } else {
                source.put("tiles", new JSONArray().put(archive.tileUrl()))
                    .put("minzoom", archive.minZoom()).put("maxzoom", archive.maxZoom());
            }
            if (archive.vector()) {
                for (String geometry : new String[]{"Polygon", "LineString", "Point"}) {
                    for (int index = 0; index < archive.layers().length(); index++) {
                        String sourceLayer = archive.layers().getJSONObject(index).getString("id");
                        MapLayers.Vector group = vectorGroup(sourceLayer);
                        boolean labelsOnly = streetNameLayer(sourceLayer);
                        if (labelsOnly && (!settings.vector(MapLayers.Vector.STREET_NAMES) || "Polygon".equals(geometry))
                            || !labelsOnly && !matchesGeometry(group, geometry)) {
                            continue;
                        }
                        JSONObject feature = vectorLayer(geometry, sourceLayer, index, group);
                        if (labelsOnly) {
                            feature.put("minzoom", 12);
                            feature.getJSONObject("paint").put("LineString".equals(geometry) ? "line-opacity" : "circle-opacity", 0);
                        } else if ("LineString".equals(geometry) && group == MapLayers.Vector.ROADS) {
                            JSONArray trail = new JSONArray().put("match").put(roadClass())
                                .put(new JSONArray().put("path").put("track").put("footway").put("cycleway")
                                    .put("bridleway").put("steps").put("trail")).put(true).put(false);
                            JSONObject paths = vectorLayer(geometry, sourceLayer, index, MapLayers.Vector.TRAILS)
                                .put("id", "offline-trail-" + index)
                                .put("filter", new JSONArray().put("all").put(feature.getJSONArray("filter")).put(trail));
                            JSONArray roads = new JSONArray().put("!").put(trail);
                            feature.put("filter", new JSONArray().put("all").put(feature.getJSONArray("filter")).put(roads));
                            if (settings.vector(MapLayers.Vector.TRAILS)) {
                                layers.put(paths);
                            }
                        }
                        // The line can supply labels at street zoom when its paint is hidden.
                        if (labelsOnly || settings.vector(group) || "LineString".equals(geometry) && group == MapLayers.Vector.ROADS
                            && settings.vector(MapLayers.Vector.STREET_NAMES)) {
                            if (!labelsOnly && !settings.vector(group)) {
                                feature.getJSONObject("paint").put("line-opacity", 0);
                            }
                            layers.put(feature);
                        }
                    }
                }
            } else {
                source.put("tileSize", 256);
                layers.put(layer("offline-imagery", "raster", "offline"));
            }
            sources.put("offline", source);
        }
        sources.put("offline-labels", new JSONObject().put("type", "geojson").put("data", new JSONObject()
            .put("type", "FeatureCollection").put("features", new JSONArray())));
        layers.put(layer("offline-labels", "symbol", "offline-labels").put("layout", new JSONObject()
            .put("icon-image", new JSONArray().put("get").put("image")).put("icon-padding", 4)));
        trackLayer(sources, layers, "saved-tracks", "#497DFF", 3);
        trackLayer(sources, layers, "live-track", "#00E4F1", 4);
        overlay(sources, layers, "guidance-route", "line", new JSONObject().put("line-color", "#F5C661").put("line-width", 5));
        overlay(sources, layers, "guidance-line", "line", new JSONObject().put("line-color", "#F5C661")
            .put("line-width", 3).put("line-dasharray", new JSONArray().put(2).put(2)));
        overlay(sources, layers, "waypoints", "circle", pointPaint("#CEF57A", 7));
        overlay(sources, layers, "live-waypoints", "circle", pointPaint("#FFCF45", 8));
        overlay(sources, layers, "places", "circle", pointPaint("#FF97BF", 8));
        overlay(sources, layers, "parking", "circle", pointPaint("#9FEA43", 9));
        overlay(sources, layers, "parking-history", "circle", pointPaint("#FF766A", 6));
        overlay(sources, layers, "last-gps", "circle", pointPaint("#B2BFC6", 6));
        overlay(sources, layers, "live-gps", "circle", pointPaint("#F54A4E", 8));
        overlay(sources, layers, "playhead", "circle", pointPaint("#FFB66C", 8));
        overlay(sources, layers, "guidance-target", "circle", pointPaint("#F5C661", 9));
        overlay(sources, layers, "guidance-fix", "circle", pointPaint("#5BD8FF", 7));
        return new Style.Builder().fromJson(new JSONObject().put("version", 8).put("sources", sources)
            .put("layers", layers).toString());
    }

    static boolean streetNameLayer(String sourceLayer) {
        String name = sourceLayer.toLowerCase(Locale.ROOT);
        return name.equals("transportation_name") || name.equals("road_label") || name.equals("street_name");
    }

    private static boolean matchesGeometry(MapLayers.Vector group, String geometry) {
        return switch (group) {
            case WATER -> !"Point".equals(geometry);
            case LAND, BUILDINGS -> "Polygon".equals(geometry);
            case BOUNDARIES, ROADS, TRAILS -> "LineString".equals(geometry);
            case PLACES, POI -> "Point".equals(geometry);
            case STREET_NAMES -> false;
        };
    }

    private static JSONArray roadClass() {
        return new JSONArray().put("coalesce").put(new JSONArray().put("get").put("class"))
            .put(new JSONArray().put("get").put("highway")).put("");
    }

    static MapLayers.Vector vectorGroup(String sourceLayer) {
        String name = sourceLayer.toLowerCase(Locale.ROOT);
        if (name.contains("water") || name.contains("ocean")) return MapLayers.Vector.WATER;
        if (name.contains("building")) return MapLayers.Vector.BUILDINGS;
        if (name.contains("boundary") || name.contains("admin")) return MapLayers.Vector.BOUNDARIES;
        if (name.contains("trail") || name.contains("path")) return MapLayers.Vector.TRAILS;
        if (name.contains("road") || name.contains("transport") || name.contains("rail") || name.contains("street")) {
            return MapLayers.Vector.ROADS;
        }
        if (name.contains("place") || name.contains("settlement") || name.contains("city")) return MapLayers.Vector.PLACES;
        if (name.contains("poi") || name.contains("interest") || name.contains("peak")) return MapLayers.Vector.POI;
        return MapLayers.Vector.LAND;
    }

    private static JSONObject vectorLayer(String geometry, String sourceLayer, int index, MapLayers.Vector group) throws JSONException {
        boolean water = group == MapLayers.Vector.WATER;
        String type;
        JSONObject paint = new JSONObject();
        switch (geometry) {
            case "Polygon" -> {
                type = "fill";
                paint.put("fill-color", water ? "#91BEDE"
                    : group == MapLayers.Vector.BUILDINGS ? "#C1B3A6" : "#BED7AB");
            }
            case "LineString" -> {
                type = "line";
                String name = sourceLayer.toLowerCase(Locale.ROOT);
                Object color = switch (group) {
                    case WATER -> "#73A5CF";
                    case TRAILS -> "#9D6439";
                    case BOUNDARIES -> "#9B96A4";
                    case ROADS -> name.contains("rail") ? "#8D8684" : new JSONArray().put("match").put(roadClass())
                        .put(new JSONArray().put("motorway").put("trunk").put("primary")).put("#EEBA74")
                        .put(new JSONArray().put("rail").put("transit").put("railway")).put("#8D8684").put("#FEFCF0");
                    default -> "#7E8E78";
                };
                paint.put("line-color", color);
                paint.put("line-width", new JSONArray().put("interpolate").put(new JSONArray().put("linear"))
                    .put(new JSONArray().put("zoom")).put(7).put(0.7).put(12).put(1.5)
                    .put(17).put(group == MapLayers.Vector.ROADS ? 5 : 2.6));
                if (group == MapLayers.Vector.TRAILS || group == MapLayers.Vector.BOUNDARIES) {
                    paint.put("line-dasharray", new JSONArray().put(3).put(2));
                }
            }
            default -> {
                type = "circle";
                paint.put("circle-color", "#5B5182").put("circle-radius", 2);
            }
        }
        return layer("offline-" + geometry + "-" + index, type, "offline")
            .put("source-layer", sourceLayer)
            .put("filter", new JSONArray().put("==").put(new JSONArray().put("geometry-type")).put(geometry))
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

    private static void trackLayer(JSONObject sources, JSONArray layers, String id, String color, int width)
        throws JSONException {
        overlay(sources, layers, id, "line", new JSONObject().put("line-color", color).put("line-width", width));
        layers.getJSONObject(layers.length() - 1).put("filter", new JSONArray().put("==").put("$type").put("LineString"));
        layers.put(layer(id + "-points", "circle", id).put("paint", pointPaint(color, 4))
            .put("filter", new JSONArray().put("==").put("$type").put("Point")));
    }

    static void waypoints(Style style, String layer, List<MapStore.Waypoint> waypoints) {
        GeoJsonSource source = style.getSourceAs(layer);
        List<Feature> features = new ArrayList<>();
        for (MapStore.Waypoint waypoint : waypoints) {
            features.add(namedPoint(waypoint.latitude(), waypoint.longitude(), waypoint.name()));
        }
        source.setGeoJson(FeatureCollection.fromFeatures(features));
    }

    static void positions(Style style, String layer, List<MapStore.Parking> positions) {
        GeoJsonSource source = style.getSourceAs(layer);
        List<Feature> features = new ArrayList<>();
        for (MapStore.Parking position : positions) {
            features.add(Feature.fromGeometry(Point.fromLngLat(position.longitude(), position.latitude())));
        }
        source.setGeoJson(FeatureCollection.fromFeatures(features));
    }

    static void places(Style style, List<MapStore.Place> places) {
        GeoJsonSource source = style.getSourceAs("places");
        List<Feature> features = new ArrayList<>();
        for (MapStore.Place place : places) {
            features.add(namedPoint(place.latitude(), place.longitude(), place.name()));
        }
        source.setGeoJson(FeatureCollection.fromFeatures(features));
    }

    private static Feature namedPoint(double latitude, double longitude, String name) {
        Feature point = Feature.fromGeometry(Point.fromLngLat(longitude, latitude));
        point.addStringProperty("name", name);
        return point;
    }

    static void tracks(Style style, String layer, List<MapSampling.Slice> slices) {
        GeoJsonSource source = style.getSourceAs(layer);
        List<Feature> features = new ArrayList<>();
        for (MapSampling.Slice slice : slices) {
            List<Point> points = new ArrayList<>();
            for (MapSampling.Sample sample : slice.samples()) {
                points.add(point(sample.fix()));
            }
            features.add(Feature.fromGeometry(points.size() == 1 ? points.get(0) : LineString.fromLngLats(points)));
        }
        source.setGeoJson(FeatureCollection.fromFeatures(features));
    }

    static void dimSavedTracks(Style style, boolean dim) {
        var line = style.getLayerAs("saved-tracks");
        var points = style.getLayerAs("saved-tracks-points");
        line.setProperties(org.maplibre.android.style.layers.PropertyFactory.lineOpacity(dim ? 0.38f : 1f));
        points.setProperties(org.maplibre.android.style.layers.PropertyFactory.circleOpacity(dim ? 0.38f : 1f));
    }

    static void playhead(Style style, MapStore.Fix fix) {
        GeoJsonSource source = style.getSourceAs("playhead");
        if (fix == null) {
            source.setGeoJson(FeatureCollection.fromFeatures(Collections.emptyList()));
        } else {
            source.setGeoJson(Feature.fromGeometry(point(fix)));
        }
    }

    static void guidanceRoute(Style style, GuidanceGeometry.Route route) {
        List<List<Point>> lines = new ArrayList<>();
        if (route != null) {
            int total = route.paths().stream().mapToInt(List::size).sum();
            int stride = Math.max(1, total / 5_000);
            for (List<GuidanceGeometry.Position> path : route.paths()) {
                List<GuidanceGeometry.Position> display = new ArrayList<>();
                for (int index = 0; index < path.size() - 1; index += stride) {
                    display.add(path.get(index));
                }
                display.add(path.get(path.size() - 1));
                addGuidanceLines(lines, display);
            }
        }
        setGuidanceLines(style, "guidance-route", lines);
    }

    static void guidancePosition(Style style, GuidanceGeometry.Position target,
                                 GuidanceGeometry.Position fix, GuidanceGeometry.Position aim) {
        setGuidancePoint(style, "guidance-target", target);
        setGuidancePoint(style, "guidance-fix", fix);
        List<List<Point>> lines = new ArrayList<>();
        if (fix != null && aim != null) {
            addGuidanceLines(lines, Arrays.asList(fix, aim));
        }
        setGuidanceLines(style, "guidance-line", lines);
    }

    private static void addGuidanceLines(List<List<Point>> lines, List<GuidanceGeometry.Position> path) {
        for (List<GuidanceGeometry.Position> section : GuidanceGeometry.splitAtDateline(path)) {
            List<Point> points = new ArrayList<>();
            for (GuidanceGeometry.Position position : section) {
                points.add(Point.fromLngLat(position.longitude(), position.latitude()));
            }
            lines.add(points);
        }
    }

    private static void setGuidanceLines(Style style, String id, List<List<Point>> lines) {
        GeoJsonSource source = style.getSourceAs(id);
        if (lines.isEmpty()) {
            source.setGeoJson(FeatureCollection.fromFeatures(Collections.emptyList()));
        } else {
            source.setGeoJson(Feature.fromGeometry(MultiLineString.fromLngLats(lines)));
        }
    }

    private static void setGuidancePoint(Style style, String id, GuidanceGeometry.Position position) {
        GeoJsonSource source = style.getSourceAs(id);
        if (position == null) {
            source.setGeoJson(FeatureCollection.fromFeatures(Collections.emptyList()));
        } else {
            source.setGeoJson(Feature.fromGeometry(Point.fromLngLat(position.longitude(), position.latitude())));
        }
    }

    private static Point point(MapStore.Fix fix) {
        return Point.fromLngLat(fix.longitude(), fix.latitude());
    }
}
