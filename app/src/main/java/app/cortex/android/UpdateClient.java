package app.cortex.android;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.os.Build;
import android.os.SystemClock;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ProtocolException;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

import javax.net.ssl.HttpsURLConnection;

final class UpdateClient {
    private static final int MAX_MANIFEST_BYTES = 64 * 1024;
    private static final long MAX_APK_BYTES = 512L * 1024 * 1024;
    private static final String UPDATE_DIRECTORY = "app-updates";
    private static final String HEX = "0123456789abcdef";

    private final Context context;

    record Release(String versionName, long versionCode, int minSdk, long size, String checksum,
                   URI apkUrl, String notes) {}

    private static final class RetryableTransfer extends IOException {
        RetryableTransfer(String message) {
            super(message);
        }
    }

    UpdateClient(Context context) {
        this.context = context.getApplicationContext();
    }

    static URI parseSource(String value) {
        return requireHttps(URI.create(value.trim()));
    }

    Release check(URI source) throws IOException {
        return retry(() -> readManifest(source));
    }

    private Release readManifest(URI source) throws IOException {
        JSONObject manifest;
        HttpsURLConnection connection = connect(source, "application/json");
        URI manifestUrl = parseSource(connection.getURL().toString());
        try (InputStream stream = connection.getInputStream();
             ByteArrayOutputStream buffer = new ByteArrayOutputStream()) {
            copy(stream, buffer, MAX_MANIFEST_BYTES, null, 30_000);
            manifest = new JSONObject(new String(buffer.toByteArray(), StandardCharsets.UTF_8));
        } catch (JSONException error) {
            throw new IOException("The update manifest is invalid.", error);
        } finally {
            connection.disconnect();
        }

        return parseRelease(manifest, manifestUrl);
    }

    private Release parseRelease(JSONObject manifest, URI manifestUrl) throws IOException {
        try {
            if (manifest.getInt("schemaVersion") != 1) {
                throw new IOException("This version of Cortex cannot read the update manifest.");
            }
            if (!context.getPackageName().equals(manifest.getString("applicationId"))) {
                throw new IOException("This release is for a different application ID.");
            }
            long versionCode = manifest.getLong("versionCode");
            int minSdk = manifest.getInt("minSdk");
            if (versionCode < 1 || minSdk < 1) {
                throw new IOException("The release metadata is invalid.");
            }
            if (versionCode <= installedPackage().getLongVersionCode()) {
                return null;
            }
            if (minSdk > Build.VERSION.SDK_INT) {
                throw new IOException("This release requires a newer version of Android.");
            }
            long size = manifest.getLong("sizeBytes");
            String versionName = manifest.getString("versionName").trim();
            String checksum = manifest.getString("sha256");
            String notes = manifest.optString("notes", "");
            if (size < 1 || size > MAX_APK_BYTES || !checksum.matches("[a-fA-F0-9]{64}")
                || versionName.isEmpty() || versionName.length() > 64 || notes.length() > 8_000) {
                throw new IOException("The release metadata is invalid.");
            }
            URI apk = URI.create(manifest.getString("apkUrl"));
            if (manifestUrl != null) {
                apk = manifestUrl.resolve(apk);
            }
            return new Release(versionName, versionCode, minSdk, size,
                checksum.toLowerCase(java.util.Locale.ROOT), requireHttps(apk), notes);
        } catch (JSONException | IllegalArgumentException error) {
            throw new IOException("The update manifest is invalid.", error);
        }
    }

    Release restoreRelease(String saved) {
        if (saved == null) {
            return null;
        }
        try {
            return parseRelease(new JSONObject(saved), null);
        } catch (IOException | JSONException error) {
            return null;
        }
    }

    String saveRelease(Release release) {
        if (release == null) {
            return null;
        }
        try {
            return new JSONObject()
                .put("schemaVersion", 1)
                .put("applicationId", context.getPackageName())
                .put("versionCode", release.versionCode())
                .put("versionName", release.versionName())
                .put("minSdk", release.minSdk())
                .put("sizeBytes", release.size())
                .put("sha256", release.checksum())
                .put("apkUrl", release.apkUrl().toString())
                .put("notes", release.notes())
                .toString();
        } catch (JSONException error) {
            throw new IllegalStateException("Could not save validated release metadata", error);
        }
    }

    File readyFile(Release release) {
        return new File(new File(context.getFilesDir(), UPDATE_DIRECTORY),
            release.versionCode() + "-" + release.checksum() + ".apk");
    }

    boolean isReady(Release release) {
        if (release == null) {
            return false;
        }
        File file = readyFile(release);
        return file.isFile() && file.length() == release.size();
    }

    void cleanStaging(Release keep) {
        File folder = new File(context.getFilesDir(), UPDATE_DIRECTORY);
        File retained = keep == null ? null : readyFile(keep);
        File[] files = folder.listFiles((dir, name) -> name.matches("[0-9]+-[a-f0-9]{64}(?:\\.part)?\\.apk"));
        if (files != null) {
            for (File file : files) {
                if (!file.equals(retained)) {
                    file.delete();
                }
            }
        }
    }

    File download(Release release) throws IOException {
        cleanStaging(release);
        return retry(() -> downloadOnce(release));
    }

    private File downloadOnce(Release release) throws IOException {
        File ready = readyFile(release);
        File folder = ready.getParentFile();
        if (!folder.isDirectory() && !folder.mkdirs()) {
            throw new IOException("Cortex could not prepare storage for the update.");
        }
        if (folder.getUsableSpace() < release.size()) {
            throw new IOException("Free some storage before downloading the update.");
        }
        File apk = new File(folder, release.versionCode() + "-" + release.checksum() + ".part.apk");
        boolean verified = false;
        try {
            MessageDigest sha256 = sha256();
            HttpsURLConnection connection = connect(release.apkUrl(), "application/octet-stream");
            try (InputStream stream = connection.getInputStream();
                 FileOutputStream file = new FileOutputStream(apk)) {
                long received = copy(stream, file, release.size(), sha256, 300_000);
                if (received != release.size()) {
                    throw new RetryableTransfer("The APK download ended early. Try downloading the update again.");
                }
                checkChecksum(sha256, release);
                file.getFD().sync();
            } finally {
                connection.disconnect();
            }
            verifyPackage(apk, release);
            if (!apk.renameTo(ready)) {
                throw new IOException("Cortex could not save the verified update.");
            }
            verified = true;
            return ready;
        } finally {
            if (!verified) {
                apk.delete();
            }
        }
    }

    File verifyReady(Release release) throws IOException {
        File apk = readyFile(release);
        if (!isReady(release)) {
            throw new IOException("Download the update again to install it.");
        }
        MessageDigest digest = sha256();
        try (InputStream stream = new FileInputStream(apk)) {
            if (copy(stream, null, release.size(), digest, 60_000) != release.size()) {
                throw new IOException("The saved APK is incomplete. Download the update again.");
            }
        }
        checkChecksum(digest, release);
        verifyPackage(apk, release);
        return apk;
    }

    private static void checkChecksum(MessageDigest digest, Release release) throws IOException {
        if (!release.checksum().equals(hex(digest.digest()))) {
            throw new IOException("The downloaded APK did not match the release checksum.");
        }
    }

    private void verifyPackage(File apk, Release release) throws IOException {
        PackageInfo installed = installedPackage();
        PackageInfo candidate = context.getPackageManager().getPackageArchiveInfo(
            apk.getAbsolutePath(), PackageManager.GET_SIGNING_CERTIFICATES);
        if (candidate == null || candidate.applicationInfo == null
            || !installed.packageName.equals(candidate.packageName)
            || candidate.getLongVersionCode() != release.versionCode()
            || candidate.getLongVersionCode() <= installed.getLongVersionCode()
            || !release.versionName().equals(candidate.versionName)
            || candidate.applicationInfo.minSdkVersion != release.minSdk()) {
            throw new IOException("The APK does not match the requested Cortex release.");
        }
        Set<Signature> installedSigners = signers(installed);
        if (installedSigners.isEmpty() || !installedSigners.equals(signers(candidate))) {
            throw new IOException("The APK signing certificate does not match this installation.");
        }
    }

    long installedVersionCode() {
        try {
            return installedPackage().getLongVersionCode();
        } catch (IOException error) {
            return 0;
        }
    }

    private PackageInfo installedPackage() throws IOException {
        try {
            return context.getPackageManager().getPackageInfo(
                context.getPackageName(), PackageManager.GET_SIGNING_CERTIFICATES);
        } catch (PackageManager.NameNotFoundException error) {
            throw new IOException("Cortex could not read its installed version.", error);
        }
    }

    private static Set<Signature> signers(PackageInfo info) {
        Signature[] signers = info.signingInfo == null ? null : info.signingInfo.getApkContentsSigners();
        return signers == null ? new HashSet<>() : new HashSet<>(Arrays.asList(signers));
    }

    private static URI requireHttps(URI uri) {
        if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null
            || uri.getUserInfo() != null || uri.getFragment() != null) {
            throw new IllegalArgumentException("Enter a valid HTTPS manifest URL.");
        }
        return uri;
    }

    private static HttpsURLConnection connect(URI start, String accept) throws IOException {
        URI url = start;
        for (int redirects = 0; redirects <= 5; redirects++) {
            HttpsURLConnection connection = (HttpsURLConnection) url.toURL().openConnection();
            connection.setInstanceFollowRedirects(false);
            connection.setUseCaches(false);
            connection.setConnectTimeout(12_000);
            connection.setReadTimeout(15_000);
            connection.setRequestProperty("Accept", accept);
            boolean keepOpen = false;
            try {
                int status = connection.getResponseCode();
                if (status == 200) {
                    keepOpen = true;
                    return connection;
                }
                if (status == 408 || status == 500 || status == 502 || status == 503 || status == 504) {
                    throw new RetryableTransfer("The update source returned HTTP " + status + ". Try again shortly.");
                }
                String location = connection.getHeaderField("Location");
                if (status < 300 || status > 399 || location == null) {
                    throw new IOException("The update source returned HTTP " + status + ".");
                }
                try {
                    url = requireHttps(url.resolve(location));
                } catch (IllegalArgumentException error) {
                    throw new IOException("The update source redirected to an invalid or non-HTTPS URL.", error);
                }
            } finally {
                if (!keepOpen) {
                    connection.disconnect();
                }
            }
        }
        throw new IOException("The update source returned too many redirects.");
    }

    private static long copy(InputStream stream, OutputStream output, long limit,
                             MessageDigest digest, long timeout) throws IOException {
        long start = SystemClock.elapsedRealtime();
        byte[] chunk = new byte[16 * 1024];
        long bytes = 0;
        int length;
        while ((length = stream.read(chunk)) != -1) {
            bytes += length;
            if (bytes > limit) {
                throw new IOException("The update source returned more data than expected.");
            }
            if (Thread.currentThread().isInterrupted() || SystemClock.elapsedRealtime() - start > timeout) {
                throw new IOException("The update transfer was interrupted or timed out.");
            }
            if (output != null) {
                output.write(chunk, 0, length);
            }
            if (digest != null) {
                digest.update(chunk, 0, length);
            }
        }
        return bytes;
    }

    private interface Transfer<T> {
        T run() throws IOException;
    }

    private static <T> T retry(Transfer<T> transfer) throws IOException {
        for (int attempt = 1; ; attempt++) {
            try {
                return transfer.run();
            } catch (RetryableTransfer | UnknownHostException | SocketTimeoutException | SocketException
                     | EOFException | ProtocolException error) {
                if (attempt >= 3 || Thread.currentThread().isInterrupted()) {
                    throw error;
                }
                try {
                    Thread.sleep(attempt * 600L);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IOException("The update transfer was interrupted.", interrupted);
                }
            }
        }
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static String hex(byte[] bytes) {
        StringBuilder text = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) {
            text.append(HEX.charAt((value & 0xFF) >>> 4));
            text.append(HEX.charAt(value & 0x0F));
        }
        return text.toString();
    }
}
