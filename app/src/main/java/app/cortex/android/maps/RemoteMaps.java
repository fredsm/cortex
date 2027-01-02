package app.cortex.android.maps;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.json.JSONTokener;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import javax.net.ssl.HttpsURLConnection;

final class RemoteMaps {
    enum Protocol { CALLISTO, VALHALLA }
    record Hit(String name, double latitude, double longitude, String detail) {}
    record Route(int[] coordinates, double distance, long seconds, int[] indices, String[] instructions,
                 double originSnap, double destinationSnap) {}

    private static final int MAX_POINTS = 4096;
    private static final int MAX_MANEUVERS = 256;
    private static final int ROUTE_BYTES = 256 * 1024;
    private static final int TIMEOUT = 12_000;
    private static final AtomicInteger IDS = new AtomicInteger();
    private static final double E7 = 1e7;

    private RemoteMaps() {}

    static URI endpoint(String url) {
        try {
            URI uri = new URI(url.trim());
            if ("https".equalsIgnoreCase(uri.getScheme()) && uri.getHost() != null
                && uri.getUserInfo() == null && uri.getRawQuery() == null && uri.getRawFragment() == null
                && uri.getPort() != 0 && uri.getPort() <= 65535) {
                return uri;
            }
        } catch (URISyntaxException ignored) {
            // Keep one validation rule and present it next to the endpoint field.
        }
        throw new IllegalArgumentException("Enter a full HTTPS endpoint without credentials, query parameters, or a fragment.");
    }

    static List<Hit> search(URI endpoint, String query) throws IOException {
        try {
            JSONObject data = new JSONObject().put("version", 1).put("query", query).put("limit", 32);
            return parseSearch(post(endpoint, data, 32 * 1024, false));
        } catch (JSONException malformed) {
            throw invalid(malformed);
        }
    }

    static List<Hit> parseSearch(JSONObject response) throws JSONException, IOException {
        version(response);
        JSONArray items = response.getJSONArray("results");
        if (items.length() > 32) {
            throw invalid(null);
        }
        List<Hit> results = new ArrayList<>();
        for (int i = 0; i < items.length(); i++) {
            JSONObject item = items.getJSONObject(i);
            String name = text(item, "name", 63);
            if (name.trim().isEmpty()) {
                throw invalid(null);
            }
            GuidanceGeometry.Position point = position(number(item.get("lat")), number(item.get("lon")));
            String parts = String.join(" · ", compact(text(item, "address", 127), text(item, "category", 31), text(item, "kind", 31)));
            results.add(new Hit(name, point.latitude(), point.longitude(), parts));
        }
        return results;
    }

    static Route route(URI endpoint, Protocol protocol, GuidanceGeometry.Position start, GuidanceGeometry.Position finish,
                       Rg2Graph.Profile profile, boolean avoid) throws IOException {
        try {
            if (protocol == Protocol.CALLISTO) {
                int id = IDS.updateAndGet(last -> last == Integer.MAX_VALUE ? 1 : last + 1);
                JSONObject request = new JSONObject().put("version", 1).put("request_id", id)
                    .put("profile", switch (profile) {
                        case WALK -> "walking";
                        case HIKE -> "hiking";
                        case CYCLE -> "cycling";
                        case DRIVE -> "driving";
                    })
                    .put("origin", location(start)).put("destination", location(finish)).put("via", new JSONArray())
                    .put("options", new JSONObject().put("avoid_highways", avoid).put("prefer_trails", profile.preferTrails)
                        .put("max_points", MAX_POINTS));
                return parseCallisto(post(endpoint, request, ROUTE_BYTES, false), id, start, finish);
            }
            String costing = switch (profile) {
                case DRIVE -> "auto";
                case CYCLE -> "bicycle";
                case WALK, HIKE -> "pedestrian";
            };
            JSONObject options = new JSONObject();
            if (avoid && profile == Rg2Graph.Profile.DRIVE) {
                options.put("use_highways", 0);
            }
            if (profile.preferTrails) {
                options.put("use_tracks", 1);
            }
            JSONObject data = new JSONObject().put("locations", new JSONArray().put(location(start)).put(location(finish)))
                .put("costing", costing).put("units", "kilometers").put("shape_format", "polyline6");
            if (options.length() > 0) {
                data.put("costing_options", new JSONObject().put(costing, options));
            }
            return parseValhalla(post(endpoint, data, ROUTE_BYTES, true), start, finish);
        } catch (JSONException malformed) {
            throw invalid(malformed);
        }
    }

    static Route parseCallisto(JSONObject response, int requestId, GuidanceGeometry.Position start, GuidanceGeometry.Position finish)
        throws IOException, JSONException {
        version(response);
        if (unsigned(response.get("request_id")) != requestId) {
            throw invalid(null);
        }
        String status = response.getString("status");
        if ("no_route".equals(status)) {
            throw new IOException("The remote provider found no route.");
        }
        if (!"ok".equals(status)) {
            throw invalid(null);
        }
        JSONObject geometry = response.getJSONObject("geometry");
        if (!"LineString".equals(geometry.getString("type"))) {
            throw invalid(null);
        }
        JSONArray coordinates = geometry.getJSONArray("coordinates");
        if (coordinates.length() < 2 || coordinates.length() > MAX_POINTS) {
            throw invalid(null);
        }
        int[] points = new int[coordinates.length() * 2];
        for (int i = 0; i < coordinates.length(); i++) {
            JSONArray pair = coordinates.getJSONArray(i);
            if (pair.length() < 2) {
                throw invalid(null);
            }
            put(points, i * 2, position(number(pair.get(1)), number(pair.get(0))));
        }
        Maneuvers instructions = new Maneuvers();
        if (response.has("maneuvers")) {
            instructions.read(response.getJSONArray("maneuvers"), 0, coordinates.length(), "point_index");
        }
        return result(points, unsigned(response.get("distance_m")), unsigned(response.get("duration_s")), instructions, start, finish);
    }

    static Route parseValhalla(JSONObject response, GuidanceGeometry.Position start, GuidanceGeometry.Position finish)
        throws IOException, JSONException {
        int code = response.optInt("error_code", 0);
        if (code == 442 || code == 443) {
            throw new IOException("Valhalla found no route.");
        }
        JSONObject trip = response.getJSONObject("trip");
        if (unsigned(trip.get("status")) != 0) {
            throw invalid(null);
        }
        double units = switch (trip.getString("units")) {
            case "kilometers" -> 1000;
            case "miles" -> 1609.344;
            default -> throw invalid(null);
        };
        JSONArray legs = trip.getJSONArray("legs");
        if (legs.length() == 0 || legs.length() > 9) {
            throw invalid(null);
        }
        List<Integer> all = new ArrayList<>();
        Maneuvers instructions = new Maneuvers();
        for (int i = 0; i < legs.length(); i++) {
            JSONObject leg = legs.getJSONObject(i);
            Shape shape = new Shape(leg.getString("shape"));
            List<Integer> points = shape.decode();
            int offset = all.size() / 2;
            if (!all.isEmpty()) {
                if (!all.get(all.size() - 2).equals(points.get(0)) || !all.get(all.size() - 1).equals(points.get(1))) {
                    throw invalid(null);
                }
                offset--;
            }
            if (offset + points.size() / 2 > MAX_POINTS) {
                throw invalid(null);
            }
            if (leg.has("maneuvers")) {
                instructions.read(leg.getJSONArray("maneuvers"), offset, points.size() / 2, "begin_shape_index");
            }
            all.addAll(points.subList(i == 0 ? 0 : 2, points.size()));
        }
        JSONObject summary = trip.getJSONObject("summary");
        double distance = number(summary.get("length")) * units;
        double time = number(summary.get("time"));
        if (time < 0 || time > 0xffffffffL) {
            throw invalid(null);
        }
        return result(all.stream().mapToInt(Integer::intValue).toArray(), distance, Math.round(time), instructions, start, finish);
    }

    private static final class Shape {
        private final String source;
        private int cursor;

        Shape(String source) { this.source = source; }

        List<Integer> decode() throws IOException {
            List<Integer> points = new ArrayList<>();
            long lat = 0;
            long lon = 0;
            while (cursor < source.length()) {
                lat += delta();
                lon += delta();
                if (Math.abs(lat) > 90_000_000 || Math.abs(lon) > 180_000_000 || points.size() == MAX_POINTS * 2) {
                    throw invalid(null);
                }
                points.add((int) (lat * 10));
                points.add((int) (lon * 10));
            }
            if (points.size() < 4) {
                throw invalid(null);
            }
            return points;
        }

        private long delta() throws IOException {
            long value = 0;
            for (int shift = 0; shift <= 30 && cursor < source.length(); shift += 5) {
                int digit = source.charAt(cursor++) - 63;
                if (digit < 0 || digit > 63) {
                    break;
                }
                value |= (long) (digit & 31) << shift;
                if (digit < 32) {
                    return (value & 1) == 0 ? value >>> 1 : ~(value >>> 1);
                }
            }
            throw invalid(null);
        }
    }

    private static final class Maneuvers {
        final List<Integer> indices = new ArrayList<>();
        final List<String> texts = new ArrayList<>();
        private int count;
        private int last = -1;

        void read(JSONArray items, int offset, int points, String field) throws IOException, JSONException {
            for (int i = 0; i < items.length(); i++) {
                JSONObject item = items.getJSONObject(i);
                long local = unsigned(item.get(field));
                if (++count > MAX_MANEUVERS || local >= points || offset + local < last) {
                    throw invalid(null);
                }
                last = offset + (int) local;
                String instruction = text(item, "instruction", 95);
                if (!instruction.isEmpty()) {
                    indices.add(last);
                    texts.add(instruction);
                }
            }
        }
    }

    private static Route result(int[] points, double distance, long seconds, Maneuvers instructions,
                                GuidanceGeometry.Position start, GuidanceGeometry.Position finish) throws IOException {
        double startSnap = GuidanceGeometry.distance(start, point(points, 0));
        double endSnap = GuidanceGeometry.distance(finish, point(points, points.length - 2));
        boolean distinct = false;
        for (int i = 2; i < points.length; i += 2) {
            distinct |= points[i] != points[0] || points[i + 1] != points[1];
        }
        if (!distinct || !Double.isFinite(distance) || distance <= 0 || startSnap > 1000 || endSnap > 1000) {
            throw invalid(null);
        }
        return new Route(points, distance, seconds, instructions.indices.stream().mapToInt(Integer::intValue).toArray(),
            instructions.texts.toArray(new String[0]), startSnap, endSnap);
    }

    private static JSONObject post(URI uri, JSONObject request, int limit, boolean valhalla) throws IOException, JSONException {
        HttpsURLConnection connection = (HttpsURLConnection) uri.toURL().openConnection();
        long started = System.nanoTime();
        try {
            byte[] payload = request.toString().getBytes(StandardCharsets.UTF_8);
            connection.setConnectTimeout(TIMEOUT);
            connection.setReadTimeout(TIMEOUT);
            connection.setInstanceFollowRedirects(false);
            connection.setRequestMethod("POST");
            connection.setRequestProperty("Content-Type", "application/json");
            connection.setRequestProperty("Accept", "application/json");
            connection.setRequestProperty("Accept-Encoding", "identity");
            connection.setDoOutput(true);
            connection.setFixedLengthStreamingMode(payload.length);
            try (OutputStream output = connection.getOutputStream()) {
                output.write(payload);
            }
            int status = connection.getResponseCode();
            if (status != 200 && !(valhalla && status >= 400 && status < 500)) {
                throw new IOException("Remote provider returned HTTP " + status + ".");
            }
            String encoding = connection.getContentEncoding();
            if (encoding != null && !"identity".equalsIgnoreCase(encoding)) {
                throw new IOException("The remote response must use identity encoding.");
            }
            int expected = connection.getContentLength();
            if (expected > limit) {
                throw new IOException("The remote response exceeded the size limit.");
            }
            try (InputStream input = status == 200 ? connection.getInputStream() : connection.getErrorStream()) {
                if (input == null) {
                    throw new IOException("Remote provider returned HTTP " + status + ".");
                }
                ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                byte[] buffer = new byte[8192];
                for (int count; (count = input.read(buffer)) != -1;) {
                    Rg2Graph.checkCancelled();
                    if (bytes.size() + count > limit) {
                        throw new IOException("The remote response exceeded the size limit.");
                    }
                    if (System.nanoTime() - started > 2L * TIMEOUT * 1_000_000) {
                        throw new IOException("The remote provider timed out.");
                    }
                    bytes.write(buffer, 0, count);
                }
                if (expected >= 0 && bytes.size() != expected) {
                    throw new IOException("The remote response was incomplete.");
                }
                String json = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes.toByteArray())).toString();
                JSONTokener parser = new JSONTokener(json);
                Object value = parser.nextValue();
                if (!(value instanceof JSONObject) || parser.nextClean() != 0) {
                    throw invalid(null);
                }
                JSONObject response = (JSONObject) value;
                if (status != 200 && response.optInt("error_code", 0) != 442 && response.optInt("error_code", 0) != 443) {
                    throw new IOException("Remote provider returned HTTP " + status + ".");
                }
                return response;
            }
        } finally {
            connection.disconnect();
        }
    }

    private static void version(JSONObject object) throws IOException, JSONException {
        if (unsigned(object.get("version")) != 1) {
            throw invalid(null);
        }
    }

    private static GuidanceGeometry.Position position(double lat, double lon) throws IOException {
        if (Math.abs(lat) > 90 || Math.abs(lon) > 180) {
            throw invalid(null);
        }
        return new GuidanceGeometry.Position(lat, lon);
    }

    private static JSONObject location(GuidanceGeometry.Position point) throws JSONException {
        return new JSONObject().put("lat", point.latitude()).put("lon", point.longitude());
    }

    private static void put(int[] points, int at, GuidanceGeometry.Position point) {
        points[at] = (int) Math.round(point.latitude() * E7);
        points[at + 1] = (int) Math.round(point.longitude() * E7);
    }

    private static GuidanceGeometry.Position point(int[] points, int at) {
        return new GuidanceGeometry.Position(points[at] / E7, points[at + 1] / E7);
    }

    private static long unsigned(Object value) throws IOException {
        double n = number(value);
        if (n < 0 || n > 0xffffffffL || n != Math.floor(n)) {
            throw invalid(null);
        }
        return (long) n;
    }

    private static double number(Object value) throws IOException {
        if (value instanceof Number && Double.isFinite(((Number) value).doubleValue())) {
            return ((Number) value).doubleValue();
        }
        throw invalid(null);
    }

    private static String text(JSONObject object, String key, int maxBytes) throws IOException {
        if (!object.has(key)) {
            return "";
        }
        Object value = object.opt(key);
        if (!(value instanceof String)) {
            throw invalid(null);
        }
        StringBuilder result = new StringBuilder();
        String source = (String) value;
        int bytes = 0;
        for (int offset = 0; offset < source.length();) {
            int code = source.codePointAt(offset);
            offset += Character.charCount(code);
            if (Character.isISOControl(code) || code >= 0xd800 && code <= 0xdfff) {
                continue;
            }
            bytes += code < 128 ? 1 : code < 2048 ? 2 : code < 65536 ? 3 : 4;
            if (bytes > maxBytes) {
                break;
            }
            result.appendCodePoint(code);
        }
        return result.toString();
    }

    private static List<String> compact(String... items) {
        List<String> result = new ArrayList<>();
        for (String item : items) {
            if (!item.isEmpty()) {
                result.add(item);
            }
        }
        return result;
    }

    private static IOException invalid(Throwable cause) {
        return new IOException("The remote provider returned invalid map data.", cause);
    }
}
