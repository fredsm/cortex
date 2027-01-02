package app.cortex.android.maps;

import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;

import app.cortex.android.CortexStorage;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

final class RegionalMapFiles {
    record Pack(File file, String name) {}

    private static final long MAX_PACK_BYTES = 0xffffffffL;
    private final Context context;
    private final String folder;
    private final String suffix;
    private final String preferences;
    private final Validator validator;

    @FunctionalInterface interface Validator { java.io.Closeable open(File file) throws IOException; }

    RegionalMapFiles(Context context, String folder, String suffix, String preferences, Validator validator) {
        this.context = context.getApplicationContext();
        this.folder = folder;
        this.suffix = suffix;
        this.preferences = preferences;
        this.validator = validator;
    }

    List<Pack> list() throws IOException {
        File[] inventory = directory().listFiles((parent, name) -> name.endsWith(suffix));
        if (inventory == null) {
            throw new IOException("Cortex could not list regional files.");
        }
        List<Pack> packs = new ArrayList<>();
        for (File file : inventory) {
            if (file.isFile()) {
                packs.add(new Pack(file, names().getString(file.getName(), file.getName())));
            }
        }
        packs.sort(Comparator.comparing(Pack::name, String.CASE_INSENSITIVE_ORDER)
            .thenComparing(pack -> pack.file().getName()));
        return packs;
    }

    String importPack(Uri uri) throws IOException {
        String title = displayName(uri);
        File parent = directory();
        File temp = File.createTempFile("region-", ".partial", parent);
        File pack = new File(parent, temp.getName().replace(".partial", suffix));
        boolean committed = false;
        try {
            try (InputStream stream = context.getContentResolver().openInputStream(uri);
                 FileOutputStream output = new FileOutputStream(temp)) {
                if (stream == null) {
                    throw new IOException("Android could not open this regional file.");
                }
                byte[] bytes = new byte[128 * 1024];
                long size = 0;
                for (int n; (n = stream.read(bytes)) != -1;) {
                    Rg2Graph.checkCancelled();
                    size += n;
                    if (size > MAX_PACK_BYTES) {
                        throw new IOException("Regional files must be smaller than 4 GiB.");
                    }
                    output.write(bytes, 0, n);
                }
                output.getFD().sync();
            }
            Rg2Graph.checkCancelled();
            try (java.io.Closeable validated = validator.open(temp)) {
                // Opening the reader checks the file header and section layout.
            }
            Rg2Graph.checkCancelled();
            if (!temp.renameTo(pack)) {
                throw new IOException("Cortex could not install the regional file.");
            }
            if (!names().edit().putString(pack.getName(), title).commit()) {
                throw new IOException("Cortex could not save the regional file name.");
            }
            committed = true;
            return title;
        } finally {
            if (!committed) {
                temp.delete();
                pack.delete();
            }
        }
    }

    void remove(Pack pack) throws IOException {
        if (!pack.file().delete() && pack.file().exists()) {
            throw new IOException("Cortex could not remove the regional file.");
        }
        names().edit().remove(pack.file().getName()).apply();
    }

    private File directory() throws IOException {
        return CortexStorage.ensureDirectory(new File(CortexStorage.maps(context), folder));
    }

    private SharedPreferences names() {
        return context.getSharedPreferences(preferences, Context.MODE_PRIVATE);
    }

    private String displayName(Uri uri) {
        try (Cursor rows = context.getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (rows != null && rows.moveToFirst() && !rows.isNull(0)) {
                String name = rows.getString(0).trim();
                if (name.toLowerCase(java.util.Locale.ROOT).endsWith(suffix)) {
                    name = name.substring(0, name.length() - suffix.length()).trim();
                }
                if (!name.isEmpty()) {
                    return name.length() <= 120 ? name : name.substring(0, 120);
                }
            }
        } catch (IllegalArgumentException | UnsupportedOperationException ignored) {
            // Some providers can open a document without reporting its name.
        }
        return "Regional " + suffix.substring(1).toUpperCase(java.util.Locale.ROOT);
    }
}
