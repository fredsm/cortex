package app.cortex.android;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;

import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Process-wide update operations. Activities observe this state on the main thread. */
final class UpdateState {
    private static final long CHECK_INTERVAL = 12 * 60 * 60 * 1000L;
    private static final long RETRY_INTERVAL = 15 * 60 * 1000L;
    private static UpdateState instance;

    private final UpdateClient client;
    private final SharedPreferences store;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());

    private Runnable listener;
    private String source;
    private UpdateClient.Release release;
    private File installReady;
    private boolean busy;
    private String status;

    static UpdateState get(Context context) {
        if (instance == null) {
            instance = new UpdateState(context.getApplicationContext());
        }
        return instance;
    }

    private UpdateState(Context context) {
        client = new UpdateClient(context);
        store = context.getSharedPreferences("cortex_updates", Context.MODE_PRIVATE);
        source = store.getString("manifest_url", BuildConfig.DEFAULT_UPDATE_SOURCE);
        release = client.restoreRelease(store.getString("release", null));
        long expected = store.getLong("install_version", 0);
        if (expected > 0 && client.installedVersionCode() >= expected) {
            store.edit().remove("install_version").remove("next_check").apply();
            status = "Update installed.";
        } else if (client.isReady(release)) {
            status = "Verified download available. Install when you’re ready.";
        }
        client.cleanStaging(release);
    }

    void attach(Runnable observer) { listener = observer; }

    void detach(Runnable observer) {
        if (listener == observer) {
            listener = null;
        }
    }

    String source() { return source; }
    UpdateClient.Release release() { return release; }
    boolean busy() { return busy; }
    String status() { return status; }
    boolean hasDownload() { return client.isReady(release); }

    void changeSource(String value) {
        if (busy || source.equals(value)) {
            return;
        }
        source = value;
        release = null;
        installReady = null;
        status = null;
        store.edit().putString("manifest_url", source).remove("release").remove("next_check")
            .remove("install_version").apply();
        client.cleanStaging(null);
        notifyObserver();
    }

    boolean checkDue() {
        long now = System.currentTimeMillis();
        long next = store.getLong("next_check", 0);
        return !source.isEmpty() && (next <= now || next - now > CHECK_INTERVAL);
    }

    void check(boolean interactive) {
        if (busy || source.isEmpty()) {
            return;
        }
        URI url = UpdateClient.parseSource(source);
        start("Checking for updates…");
        worker.execute(() -> {
            try {
                UpdateClient.Release found = client.check(url);
                main.post(() -> saveCheck(found, interactive));
            } catch (IOException failure) {
                main.post(() -> {
                    scheduleNextCheck(RETRY_INTERVAL);
                    finish(interactive ? errorMessage(failure) : null);
                });
            }
        });
    }

    private void saveCheck(UpdateClient.Release found, boolean interactive) {
        release = found;
        store.edit().putString("release", client.saveRelease(release)).apply();
        client.cleanStaging(release);
        scheduleNextCheck(CHECK_INTERVAL);
        finish(release == null && interactive ? "Cortex is up to date." : null);
    }

    private void scheduleNextCheck(long delay) {
        store.edit().putLong("next_check", System.currentTimeMillis() + delay).apply();
    }

    void download() {
        if (busy || release == null) {
            return;
        }
        UpdateClient.Release selected = release;
        start("Downloading and verifying the update…");
        worker.execute(() -> {
            try {
                client.download(selected);
                main.post(() -> finish("Update verified and ready to install."));
            } catch (IOException failure) {
                main.post(() -> finish(errorMessage(failure)));
            }
        });
    }

    void prepareInstallation() {
        if (busy || release == null) {
            return;
        }
        UpdateClient.Release selected = release;
        start("Verifying the saved update…");
        worker.execute(() -> {
            try {
                File verified = client.verifyReady(selected);
                main.post(() -> {
                    installReady = verified;
                    finish(null);
                });
            } catch (IOException failure) {
                client.readyFile(selected).delete();
                main.post(() -> finish(errorMessage(failure)));
            }
        });
    }

    File takeInstall() {
        File verified = installReady;
        installReady = null;
        return verified;
    }

    boolean recordInstallAttempt() {
        return release != null && store.edit().putLong("install_version", release.versionCode()).commit();
    }

    void installerReturned() {
        long expected = store.getLong("install_version", 0);
        store.edit().remove("install_version").apply();
        if (expected > 0 && client.installedVersionCode() >= expected) {
            release = null;
            store.edit().remove("release").remove("next_check").apply();
            client.cleanStaging(null);
            finish("Update installed.");
        } else {
            finish("Installation did not complete. The verified download is available to try again.");
        }
    }

    void report(String message) { finish(message); }

    private void start(String message) {
        installReady = null;
        busy = true;
        status = message;
        notifyObserver();
    }

    private void finish(String message) {
        busy = false;
        status = message;
        notifyObserver();
    }

    private void notifyObserver() {
        if (listener != null) {
            listener.run();
        }
    }

    private static String errorMessage(IOException failure) {
        if (failure instanceof java.net.UnknownHostException || failure instanceof java.net.SocketException
            || failure instanceof java.net.SocketTimeoutException || failure instanceof javax.net.ssl.SSLException) {
            return "Cortex could not connect securely to the update source. Check the URL and network, then try again.";
        }
        return failure.getMessage() == null ? "The update could not be completed." : failure.getMessage();
    }
}
