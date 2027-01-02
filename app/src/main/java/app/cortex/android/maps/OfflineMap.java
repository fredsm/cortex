package app.cortex.android.maps;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.maplibre.android.geometry.LatLng;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.zip.GZIPInputStream;

record OfflineMap(File file, boolean vector, JSONArray layers, String attribution, LatLng center, int zoom) {
    private static final int HEADER_BYTES = 127;
    private static final int MAX_METADATA = 4 * 1024 * 1024;

    static OfflineMap load(Context context) throws IOException, JSONException {
        String name = preferences(context).getString("archive", "");
        return name.isEmpty() ? null : read(new File(context.getFilesDir(), name));
    }

    static OfflineMap importArchive(Context context, Uri uri) throws IOException, JSONException {
        File candidate = File.createTempFile("map-", ".pmtiles", context.getFilesDir());
        boolean committed = false;
        try {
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
            OfflineMap archive = read(candidate);
            SharedPreferences settings = preferences(context);
            String previous = settings.getString("archive", "");
            if (!settings.edit().putString("archive", candidate.getName()).commit()) {
                throw new IOException("Cortex could not save the imported map.");
            }
            committed = true;
            if (!previous.isEmpty()) {
                new File(context.getFilesDir(), previous).delete();
            }
            return archive;
        } finally {
            if (!committed) {
                candidate.delete();
            }
        }
    }

    private static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences("offline_maps", Context.MODE_PRIVATE);
    }

    private static OfflineMap read(File file) throws IOException, JSONException {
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
            return new OfflineMap(file, type == 1, layers, metadata.optString("attribution"),
                new LatLng(lat, lon), Math.min(Byte.toUnsignedInt(bytes[118]), 22));
        }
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
