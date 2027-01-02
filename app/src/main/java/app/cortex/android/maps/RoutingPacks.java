package app.cortex.android.maps;

import android.content.Context;
import android.net.Uri;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.List;

final class RoutingPacks {
    record Route(String pack, Rg2Graph.Result result) {}
    private final RegionalMapFiles files;

    RoutingPacks(Context context) {
        files = new RegionalMapFiles(context, "Routing", ".rg2", "routing_packs", Rg2Graph::new);
    }

    List<RegionalMapFiles.Pack> list() throws IOException { return files.list(); }
    String importPack(Uri uri) throws IOException { return files.importPack(uri); }
    void remove(RegionalMapFiles.Pack pack) throws IOException { files.remove(pack); }

    Route route(GuidanceGeometry.Position start, GuidanceGeometry.Position finish, Rg2Graph.Profile profile,
                boolean avoidHighways) throws IOException {
        List<RegionalMapFiles.Pack> packs = list();
        if (packs.isEmpty()) {
            throw new IOException("Import a regional Callisto RG2 routing pack first.");
        }
        IOException damaged = null;
        Rg2Graph.NoRoute noRoute = null;
        for (RegionalMapFiles.Pack pack : packs) {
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
}
