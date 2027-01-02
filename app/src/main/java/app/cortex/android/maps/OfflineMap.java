package app.cortex.android.maps;

import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.maplibre.android.geometry.LatLng;

import app.cortex.android.CortexStorage;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.zip.GZIPInputStream;

record OfflineMap(File file, String title, boolean vector, JSONArray layers, String attribution,
                  LatLng center, int zoom, int minZoom, int maxZoom, Bounds bounds) {
    private static final int HEADER_BYTES = 127;
    private static final int MAX_METADATA = 4 * 1024 * 1024;
    private static final Bounds WORLD = new Bounds(-180, -85.051129, 180, 85.051129);

    record Bounds(double west, double south, double east, double north) {
        double area() {
            double longitudeSpan = west <= east ? east - west : 360 + east - west;
            return longitudeSpan * (Math.sin(Math.toRadians(north)) - Math.sin(Math.toRadians(south)));
        }

        boolean intersects(double tileWest, double tileSouth, double tileEast, double tileNorth) {
            if (tileSouth > north || tileNorth < south) {
                return false;
            }
            return west <= east ? tileWest <= east && tileEast >= west : tileWest <= east || tileEast >= west;
        }
    }

    static OfflineMap load(Context context) throws IOException, JSONException {
        String name = preferences(context).getString("archive", "");
        if (!name.isEmpty()) {
            File file = new File(archiveDirectory(context), name);
            if (file.isFile()) {
                return read(context, file);
            }
        }
        return library(context).stream().findFirst().orElse(null);
    }

    static List<OfflineMap> library(Context context) throws IOException {
        File[] files = archiveDirectory(context).listFiles((dir, name) -> name.endsWith(".pmtiles"));
        if (files == null) {
            throw new IOException("Cortex could not list offline archives.");
        }
        List<OfflineMap> maps = new ArrayList<>();
        for (File file : files) {
            try {
                maps.add(read(context, file));
            } catch (IOException | JSONException invalid) {
                // Keep an unreadable archive in storage. A bad file must not hide the rest of the library.
            }
        }
        maps.sort(Comparator.comparing(OfflineMap::title, String.CASE_INSENSITIVE_ORDER)
            .thenComparing(map -> map.file().getName()));
        return maps;
    }

    static OfflineMap select(Context context, OfflineMap map) throws IOException, JSONException {
        OfflineMap verified = read(context, map.file());
        if (!preferences(context).edit().putString("archive", map.file().getName())
            .putBoolean("included." + map.file().getName(), true)
            .putString(preferenceKey(verified.vector()), map.file().getName()).commit()) {
            throw new IOException("Cortex could not save the active map.");
        }
        return verified;
    }

    static boolean included(Context context, OfflineMap map) {
        return preferences(context).getBoolean("included." + map.file().getName(), true);
    }

    static OfflineMap include(Context context, OfflineMap map, boolean included) throws IOException, JSONException {
        if (!preferences(context).edit().putBoolean("included." + map.file().getName(), included).commit()) {
            throw new IOException("Cortex could not save which maps are included.");
        }
        return load(context);
    }

    static OfflineMap selectType(Context context, boolean vector) throws IOException, JSONException {
        String name = preferences(context).getString(preferenceKey(vector), "");
        List<OfflineMap> matches = new ArrayList<>();
        for (OfflineMap map : library(context)) {
            if (map.vector() == vector && included(context, map)) {
                matches.add(map);
            }
        }
        OfflineMap preferred = matches.stream().filter(map -> map.file().getName().equals(name)).findFirst()
            .orElse(matches.isEmpty() ? null : matches.get(0));
        if (preferred == null) {
            throw new IOException(vector ? "Import a vector PMTiles archive first." : "Import a satellite or raster PMTiles archive first.");
        }
        return select(context, preferred);
    }

    private static String preferenceKey(boolean vector) {
        return vector ? "preferred_vector" : "preferred_raster";
    }

    static OfflineMap remove(Context context, OfflineMap map) throws IOException, JSONException {
        SharedPreferences settings = preferences(context);
        String name = map.file().getName();
        boolean active = name.equals(settings.getString("archive", ""));
        if (!map.file().delete() && map.file().exists()) {
            throw new IOException("Cortex could not remove the offline copy.");
        }
        SharedPreferences.Editor changes = settings.edit().remove("title." + name).remove("included." + name);
        if (active) {
            changes.remove("archive");
        }
        changes.apply();
        if (active) {
            List<OfflineMap> candidates = library(context);
            OfflineMap next = candidates.stream().filter(candidate -> candidate.vector() == map.vector())
                .findFirst().orElse(candidates.isEmpty() ? null : candidates.get(0));
            return next == null ? null : select(context, next);
        }
        return load(context);
    }

    static OfflineMap importArchive(Context context, Uri uri) throws IOException, JSONException {
        File parent = archiveDirectory(context);
        File candidate = File.createTempFile("map-", ".partial", parent);
        File archiveFile = new File(parent, candidate.getName().replace(".partial", ".pmtiles"));
        boolean committed = false;
        try {
            String title = displayName(context, uri);
            try (InputStream input = context.getContentResolver().openInputStream(uri);
                 FileOutputStream output = new FileOutputStream(candidate)) {
                if (input == null) {
                    throw new IOException("Android could not open this file.");
                }
                byte[] buffer = new byte[128 * 1024];
                int count;
                while ((count = input.read(buffer)) != -1) {
                    output.write(buffer, 0, count);
                }
                output.getFD().sync();
            }
            OfflineMap verified = read(context, candidate);
            if (!candidate.renameTo(archiveFile)) {
                throw new IOException("Cortex could not move the archive into its library.");
            }
            SharedPreferences settings = preferences(context);
            SharedPreferences.Editor changes = settings.edit().putString("title." + archiveFile.getName(), title);
            if (settings.getString("archive", "").isEmpty()) {
                changes.putString("archive", archiveFile.getName());
            }
            String type = preferenceKey(verified.vector());
            if (settings.getString(type, "").isEmpty()) {
                changes.putString(type, archiveFile.getName());
            }
            if (!changes.commit()) {
                throw new IOException("Cortex could not save the imported map.");
            }
            committed = true;
            return load(context);
        } finally {
            if (!committed) {
                candidate.delete();
                archiveFile.delete();
            }
        }
    }

    private static File archiveDirectory(Context context) throws IOException {
        File directory = CortexStorage.ensureDirectory(new File(CortexStorage.maps(context), "Archives"));
        String name = preferences(context).getString("archive", "");
        if (!name.isEmpty()) {
            File old = new File(context.getFilesDir(), name);
            File current = new File(directory, name);
            if (old.isFile() && !current.exists() && !old.renameTo(current)) {
                throw new IOException("Cortex could not move the existing offline map.");
            }
        }
        return directory;
    }

    private static String displayName(Context context, Uri uri) {
        try (Cursor cursor = context.getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME},
            null, null, null)) {
            if (cursor != null && cursor.moveToFirst() && !cursor.isNull(0)) {
                String name = cursor.getString(0).trim();
                if (!name.isEmpty()) {
                    return name.replaceFirst("(?i)\\.pmtiles$", "");
                }
            }
        } catch (IllegalArgumentException | UnsupportedOperationException unsupported) {
            // A provider may open the archive without offering a display-name query.
        }
        return "Offline map";
    }

    private static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences("offline_maps", Context.MODE_PRIVATE);
    }

    private static OfflineMap read(Context context, File file) throws IOException, JSONException {
        try (RandomAccessFile input = new RandomAccessFile(file, "r")) {
            byte[] bytes = new byte[HEADER_BYTES];
            input.readFully(bytes);
            if (!"PMTiles".equals(new String(bytes, 0, 7, StandardCharsets.US_ASCII)) || bytes[7] != 3) {
                throw new IOException("Choose a PMTiles v3 archive.");
            }
            ByteBuffer header = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
            for (int entry = 8; entry <= 56; entry += 16) {
                long start = header.getLong(entry);
                long length = header.getLong(entry + 8);
                if (length < 0 || (length > 0 &&
                    (start < HEADER_BYTES || start > input.length() || length > input.length() - start))) {
                    throw new IOException("The PMTiles archive is incomplete.");
                }
            }
            int type = Byte.toUnsignedInt(bytes[99]);
            if (type < 1 || type > 4) {
                throw new IOException("Choose a vector, PNG, JPEG, or WebP PMTiles archive.");
            }
            long metadataLength = header.getLong(32);
            if (metadataLength > MAX_METADATA) {
                throw new IOException("The archive metadata exceeds 4 MB.");
            }
            JSONObject metadata = new JSONObject();
            if (metadataLength > 0) {
                byte[] encoded = new byte[(int) metadataLength];
                input.seek(header.getLong(24));
                input.readFully(encoded);
                metadata = readMetadata(encoded, bytes[97]);
            }
            JSONArray layers = metadata.optJSONArray("vector_layers");
            if (type == 1 && (layers == null || layers.length() == 0)) {
                throw new IOException("The vector archive must declare its layers in vector_layers metadata.");
            }
            double lat = header.getInt(123) / 1e7;
            double lon = header.getInt(119) / 1e7;
            if (Math.abs(lat) > 85.051129 || Math.abs(lon) > 180) {
                throw new IOException("The archive has an invalid map center.");
            }
            String fallback = metadata.optString("name", metadata.optString("attribution", "Offline map"));
            String title = preferences(context).getString("title." + file.getName(), fallback.trim().isEmpty() ? "Offline map" : fallback);
            return new OfflineMap(file, title, type == 1, layers, metadata.optString("attribution"),
                new LatLng(lat, lon), Math.min(Byte.toUnsignedInt(bytes[118]), 22),
                Byte.toUnsignedInt(bytes[100]), Byte.toUnsignedInt(bytes[101]), bounds(header));
        }
    }

    private static Bounds bounds(ByteBuffer header) {
        double west = header.getInt(102) / 1e7;
        double south = header.getInt(106) / 1e7;
        double east = header.getInt(110) / 1e7;
        double north = header.getInt(114) / 1e7;
        if (Math.abs(west) > 180 || Math.abs(east) > 180 || Math.abs(south) > 90 || Math.abs(north) > 90 ||
            west == east || south >= north) {
            return WORLD;
        }
        return new Bounds(west, south, east, north);
    }

    private static JSONObject readMetadata(byte[] encoded, byte compression) throws IOException, JSONException {
        if (compression == 1) {
            return new JSONObject(new String(encoded, StandardCharsets.UTF_8));
        }
        if (compression != 2) {
            throw new IOException("Use an archive with uncompressed or gzip metadata.");
        }
        try (InputStream gzip = new GZIPInputStream(new java.io.ByteArrayInputStream(encoded))) {
            java.io.ByteArrayOutputStream decoded = new java.io.ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int count;
            while ((count = gzip.read(buffer)) != -1) {
                if (decoded.size() + count > MAX_METADATA) {
                    throw new IOException("The archive metadata exceeds 4 MB.");
                }
                decoded.write(buffer, 0, count);
            }
            return new JSONObject(decoded.toString(StandardCharsets.UTF_8.name()));
        }
    }
}
