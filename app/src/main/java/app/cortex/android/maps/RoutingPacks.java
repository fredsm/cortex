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
import java.io.InterruptedIOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

final class RoutingPacks {
    record Pack(File file, String name) {}
    record Route(String pack, Rg2Graph.Result result) {}

    private static final long MAX_PACK_BYTES = 0xffffffffL;
    private final Context context;

    RoutingPacks(Context context) {
        this.context = context.getApplicationContext();
    }

    List<Pack> list() throws IOException {
        File[] inventory = directory().listFiles((parent, name) -> name.endsWith(".rg2"));
        if (inventory == null) {
            throw new IOException("Cortex could not list routing packs.");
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
        File temp = File.createTempFile("routing-", ".partial", parent);
        File pack = new File(parent, temp.getName().replace(".partial", ".rg2"));
        boolean committed = false;
        try {
            try (InputStream stream = context.getContentResolver().openInputStream(uri);
                 FileOutputStream output = new FileOutputStream(temp)) {
                if (stream == null) {
                    throw new IOException("Android could not open this routing pack.");
                }
                byte[] bytes = new byte[128 * 1024];
                long size = 0;
                for (int n; (n = stream.read(bytes)) != -1;) {
                    Rg2Graph.checkCancelled();
                    size += n;
                    if (size > MAX_PACK_BYTES) {
                        throw new IOException("RG2 packs must be smaller than 4 GiB.");
                    }
                    output.write(bytes, 0, n);
                }
                output.getFD().sync();
            }
            Rg2Graph.checkCancelled();
            try (Rg2Graph validated = new Rg2Graph(temp)) {
                // The constructor validates the pack header and root directory page.
            }
            Rg2Graph.checkCancelled();
            if (!temp.renameTo(pack)) {
                throw new IOException("Cortex could not install the routing pack.");
            }
            if (!names().edit().putString(pack.getName(), title).commit()) {
                throw new IOException("Cortex could not save the routing pack name.");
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
            throw new IOException("Cortex could not remove the routing pack.");
        }
        names().edit().remove(pack.file().getName()).apply();
    }

    Route route(GuidanceGeometry.Position start, GuidanceGeometry.Position finish, Rg2Graph.Profile profile,
                boolean avoidHighways) throws IOException {
        List<Pack> packs = list();
        if (packs.isEmpty()) {
            throw new IOException("Import a regional Callisto RG2 routing pack first.");
        }
        IOException damaged = null;
        Rg2Graph.NoRoute noRoute = null;
        for (Pack pack : packs) {
            Rg2Graph.checkCancelled();
            try (Rg2Graph graph = new Rg2Graph(pack.file())) {
                if (graph.covers(start, finish)) {
                    return new Route(pack.name(), graph.route(start, finish, profile, avoidHighways));
                }
            } catch (InterruptedIOException cancelled) {
                throw cancelled;
            } catch (Rg2Graph.NoRoute unreachable) {
                noRoute = unreachable;
            } catch (IOException invalid) {
                damaged = new IOException("Could not read routing pack " + pack.name() + ".", invalid);
            }
        }
        if (noRoute != null) {
            throw noRoute;
        }
        if (damaged != null) {
            throw damaged;
        }
        throw new Rg2Graph.NoRoute("No installed routing pack covers both locations.");
    }

    private File directory() throws IOException {
        return CortexStorage.ensureDirectory(new File(CortexStorage.maps(context), "Routing"));
    }

    private SharedPreferences names() {
        return context.getSharedPreferences("routing_packs", Context.MODE_PRIVATE);
    }

    private String displayName(Uri uri) {
        try (Cursor rows = context.getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (rows != null && rows.moveToFirst() && !rows.isNull(0)) {
                String name = rows.getString(0).replaceFirst("(?i)\\.rg2$", "").trim();
                if (!name.isEmpty()) {
                    return name.length() <= 120 ? name : name.substring(0, 120);
                }
            }
        } catch (IllegalArgumentException | UnsupportedOperationException ignored) {
            // Some providers can open a document without reporting its name.
        }
        return "Routing region";
    }
}
