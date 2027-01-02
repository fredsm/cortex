package app.cortex.android;

import java.util.List;
import java.util.Arrays;
import java.util.Collections;
import java.util.Optional;

final class FeatureCatalog {
    record Tool(String title, String description) {}

    record Feature(String id, String title, String description, GlyphView.Glyph glyph,
                   int accent, List<Tool> tools) {}

    private final List<Feature> features = immutableList(
        new Feature("maps", "Maps & GPS", "Explore and record", GlyphView.Glyph.MAP, 0xFFB7D6FF, immutableList(
            new Tool("Map & offline maps", "Vector basemaps and satellite coverage"),
            new Tool("Track logger", "Record and save GPS tracks"),
            new Tool("Track playback", "Review routes on a timeline"),
            new Tool("Saved places & waypoints", "Mark locations on the map"),
            new Tool("Find my car", "Save a parking position and find it again")
        )),
        new Feature("actions", "Actions", "Open your chosen shortcuts", GlyphView.Glyph.BOLT, 0xFFCEF57A, List.of()),
        new Feature("gateway", "Gateway", "Receive and route data", GlyphView.Glyph.GATEWAY, 0xFFFBCDB1, immutableList(
            new Tool("Inputs", "Manage file and network sources"),
            new Tool("Parsers & routes", "Transform incoming data and choose where it goes"),
            new Tool("TLS & payload security", "Configure endpoint and encryption settings"),
            new Tool("Delivery queue", "Review packages waiting to be sent")
        )),
        new Feature("automation", "Automation", "Connect events to actions", GlyphView.Glyph.BOLT, 0xFFE1CFFF, immutableList(
            new Tool("Rules", "Set triggers, conditions, and actions"),
            new Tool("Actions", "Manage phone and connected-service actions"),
            new Tool("Run history", "Review rule outcomes")
        )),
        new Feature("devices", "Devices", "Connect over Bluetooth", GlyphView.Glyph.BLUETOOTH, 0xFFBDF0D8, immutableList(
            new Tool("Callisto", "Pair and exchange supported data"),
            new Tool("Other BLE devices", "Manage nearby devices"),
            new Tool("Transfers", "Review transfer progress and results")
        ))
    );

    List<Feature> all() {
        return features;
    }

    Optional<Feature> find(String id) {
        return features.stream().filter(feature -> feature.id().equals(id)).findFirst();
    }

    @SafeVarargs
    private static <T> List<T> immutableList(T... items) {
        return Collections.unmodifiableList(Arrays.asList(items));
    }
}
