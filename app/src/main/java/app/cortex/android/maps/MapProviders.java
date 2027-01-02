package app.cortex.android.maps;

import android.content.Context;
import android.content.SharedPreferences;

import java.net.URI;

final class MapProviders {
    enum Source {
        RG2("Offline RG2"), CALLISTO("Callisto JSON"), VALHALLA("Valhalla");

        final String label;
        Source(String label) { this.label = label; }

        RemoteMaps.Protocol protocol() {
            return this == VALHALLA ? RemoteMaps.Protocol.VALHALLA : RemoteMaps.Protocol.CALLISTO;
        }
    }

    private final SharedPreferences settings;

    MapProviders(Context context) {
        settings = context.getSharedPreferences("map_providers", Context.MODE_PRIVATE);
    }

    String search() { return settings.getString("search", ""); }
    String callisto() { return settings.getString("callisto", ""); }
    String valhalla() { return settings.getString("valhalla", ""); }

    URI routing(Source source) {
        String endpoint = source == Source.CALLISTO ? callisto() : valhalla();
        return endpoint.isEmpty() ? null : RemoteMaps.endpoint(endpoint);
    }

    boolean save(String search, String callisto, String valhalla) {
        return settings.edit().putString("search", validated(search)).putString("callisto", validated(callisto))
            .putString("valhalla", validated(valhalla)).commit();
    }

    private static String validated(String input) {
        return input.trim().isEmpty() ? "" : RemoteMaps.endpoint(input).toASCIIString();
    }
}
