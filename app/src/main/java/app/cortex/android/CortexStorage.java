package app.cortex.android;

import android.content.Context;

import java.io.File;
import java.io.IOException;

public final class CortexStorage {
    public static final String UPDATE_PATH = "Cortex/Updates";

    private CortexStorage() {}

    public static File maps(Context context) {
        return new File(context.getFilesDir(), "Cortex/Maps");
    }

    public static synchronized File updates(Context context) {
        File directory = new File(context.getFilesDir(), UPDATE_PATH);
        File legacy = new File(context.getFilesDir(), "app-updates");
        File root = new File(context.getFilesDir(), "Cortex");
        if (legacy.isDirectory() && !directory.exists() && (root.isDirectory() || root.mkdirs())) {
            legacy.renameTo(directory);
        }
        return directory;
    }

    public static File ensureDirectory(File directory) throws IOException {
        if (!directory.isDirectory() && !directory.mkdirs() && !directory.isDirectory()) {
            throw new IOException("Cortex could not create " + directory.getName() + " storage.");
        }
        return directory;
    }
}
