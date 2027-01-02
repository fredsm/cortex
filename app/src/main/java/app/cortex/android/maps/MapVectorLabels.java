package app.cortex.android.maps;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;

import org.maplibre.android.maps.MapLibreMap;
import org.maplibre.android.maps.Style;
import org.maplibre.android.style.sources.GeoJsonSource;
import org.maplibre.geojson.Feature;
import org.maplibre.geojson.FeatureCollection;
import org.maplibre.geojson.Geometry;
import org.maplibre.geojson.LineString;
import org.maplibre.geojson.MultiLineString;
import org.maplibre.geojson.Point;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Renders labels with the phone's fonts, including when the PMTiles is used offline. */
final class MapVectorLabels {
    private static final int MAX_LABELS = 36;
    private static final int MAX_NAME = 48;
    private Style lastStyle;
    private final Map<String, String> images = new HashMap<>();
    private int imageSequence;

    void update(Style style, MapLibreMap map, OfflineMap archive, MapLayers settings, int width, int height) {
        if (style != lastStyle) {
            lastStyle = style;
            images.clear();
            imageSequence = 0;
        }
        if (archive == null || !archive.vector() || width == 0 || height == 0) {
            return;
        }
        List<Feature> labels = new ArrayList<>();
        Set<String> visible = new HashSet<>();
        RectF box = new RectF(0, 0, width, height);
        List<String> placeLayers = new ArrayList<>();
        List<String> roadLayers = new ArrayList<>();
        for (int index = 0; index < archive.layers().length(); index++) {
            var metadata = archive.layers().optJSONObject(index);
            if (metadata == null) {
                continue;
            }
            switch (MapStyle.vectorGroup(metadata.optString("id"))) {
                case PLACES -> {
                    if (settings.vector(MapLayers.Vector.PLACES)) {
                        placeLayers.add("offline-Point-" + index);
                    }
                }
                case ROADS -> {
                    if (settings.vector(MapLayers.Vector.STREET_NAMES) && map.getCameraPosition().zoom >= 12) {
                        roadLayers.add("offline-LineString-" + index);
                    }
                }
                default -> { }
            }
        }
        collect(style, map, box, placeLayers, labels, visible);
        collect(style, map, box, roadLayers, labels, visible);
        GeoJsonSource source = style.getSourceAs("offline-labels");
        source.setGeoJson(FeatureCollection.fromFeatures(labels));
        images.entrySet().removeIf(entry -> {
            if (visible.contains(entry.getKey())) {
                return false;
            }
            style.removeImage(entry.getValue());
            return true;
        });
    }

    private void collect(Style style, MapLibreMap map, RectF box, List<String> layers, List<Feature> labels, Set<String> visible) {
        if (layers.isEmpty()) {
            return;
        }
        for (Feature source : map.queryRenderedFeatures(box, layers.toArray(new String[0]))) {
            if (labels.size() == MAX_LABELS) {
                return;
            }
            String name = name(source);
            Point position = anchor(source.geometry());
            if (name.isEmpty() || position == null || !visible.add(name)) {
                continue;
            }
            String image = images.get(name);
            if (image == null) {
                image = "cortex-local-label-" + imageSequence++;
                style.addImage(image, bitmap(name));
                images.put(name, image);
            }
            Feature label = Feature.fromGeometry(position);
            label.addStringProperty("image", image);
            labels.add(label);
        }
    }

    private static String name(Feature feature) {
        for (String key : new String[]{"name:en", "name_en", "name"}) {
            if (feature.hasProperty(key) && feature.getProperty(key).isJsonPrimitive()) {
                String value = feature.getStringProperty(key).trim();
                if (!value.isEmpty()) {
                    return value.length() <= MAX_NAME ? value : value.substring(0, MAX_NAME - 1) + "…";
                }
            }
        }
        return "";
    }

    private static Point anchor(Geometry geometry) {
        if (geometry instanceof Point point) {
            return point;
        }
        List<Point> line;
        if (geometry instanceof LineString single) {
            line = single.coordinates();
        } else if (geometry instanceof MultiLineString multi && !multi.coordinates().isEmpty()) {
            line = multi.coordinates().get(0);
        } else {
            return null;
        }
        return line.isEmpty() ? null : line.get(line.size() / 2);
    }

    private static Bitmap bitmap(String name) {
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        paint.setTextSize(25);
        Paint.FontMetrics metrics = paint.getFontMetrics();
        int width = (int) Math.ceil(paint.measureText(name)) + 8;
        int height = (int) Math.ceil(metrics.bottom - metrics.top) + 6;
        Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        bitmap.setDensity(320);
        Canvas canvas = new Canvas(bitmap);
        paint.setColor(0xFF142123);
        paint.setStrokeWidth(5);
        paint.setStrokeJoin(Paint.Join.ROUND);
        paint.setStyle(Paint.Style.STROKE);
        canvas.drawText(name, 4, 3 - metrics.top, paint);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(Color.WHITE);
        canvas.drawText(name, 4, 3 - metrics.top, paint);
        return bitmap;
    }
}
