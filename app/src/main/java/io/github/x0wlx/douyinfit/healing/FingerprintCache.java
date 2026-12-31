package io.github.x0wlx.douyinfit.healing;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.Properties;
import java.util.concurrent.Executor;

/**
 * Persists discovered host structure fingerprints inside the app's {@code codeCacheDir}.
 * Automatically invalidates and triggers re-probing when host version fingerprint changes.
 */
public final class FingerprintCache {

    private static final String CACHE_FILE_NAME = "douyinfit_fingerprint.properties";
    private static final String KEY_HOST_FINGERPRINT = "host_fingerprint";
    private static final String KEY_PREFERRED_SOURCE = "preferred_source";
    private static final String KEY_L2_LEAF_CLASS = "l2_leaf_class";

    private final File cacheFile;
    private final String currentHostFingerprint;
    private final Properties props = new Properties();
    private final Executor writes;
    private boolean scheduled;
    private boolean dirty;
    private boolean invalidatedOnUpgrade = false;

    public FingerprintCache(File codeCacheDir, String hostVersionFingerprint) {
        this(codeCacheDir, hostVersionFingerprint, Runnable::run);
    }

    public FingerprintCache(File codeCacheDir, String hostVersionFingerprint, Executor writes) {
        this.cacheFile = new File(codeCacheDir, CACHE_FILE_NAME);
        this.currentHostFingerprint = hostVersionFingerprint != null ? hostVersionFingerprint : "unknown";
        this.writes = writes;
        load();
    }

    private void load() {
        if (!cacheFile.exists()) {
            return;
        }
        Properties loaded = new Properties();
        try (FileInputStream fis = new FileInputStream(cacheFile)) {
            loaded.load(fis);
        } catch (IOException ignored) {
            return;
        }
        String cachedFingerprint = loaded.getProperty(KEY_HOST_FINGERPRINT);
        if (!currentHostFingerprint.equals(cachedFingerprint)) {
            // Host upgraded or changed: invalidate stale cache
            invalidatedOnUpgrade = true;
            props.clear();
            //noinspection ResultOfMethodCallIgnored
            cacheFile.delete();
            return;
        }
        props.putAll(loaded);
    }

    public boolean wasInvalidatedOnUpgrade() {
        return invalidatedOnUpgrade;
    }

    public synchronized String getPreferredSource() {
        return props.getProperty(KEY_PREFERRED_SOURCE);
    }

    public synchronized void setPreferredSource(String source) {
        if (source == null) {
            props.remove(KEY_PREFERRED_SOURCE);
        } else {
            props.setProperty(KEY_PREFERRED_SOURCE, source);
        }
        save();
    }

    public synchronized String getL2LeafClass() {
        return props.getProperty(KEY_L2_LEAF_CLASS);
    }

    public synchronized void setL2LeafClass(String className) {
        if (className == null) {
            props.remove(KEY_L2_LEAF_CLASS);
        } else {
            props.setProperty(KEY_L2_LEAF_CLASS, className);
        }
        save();
    }

    public synchronized String getHostFingerprint() {
        return currentHostFingerprint;
    }

    private void save() {
        dirty = true;
        if (scheduled) return;
        scheduled = true;
        try {
            writes.execute(this::writePending);
        } catch (RuntimeException ignored) {
            scheduled = false;
        }
    }

    private void writePending() {
        while (true) {
            Properties snapshot;
            synchronized (this) {
                if (!dirty) {
                    scheduled = false;
                    return;
                }
                dirty = false;
                snapshot = (Properties) props.clone();
            }
            snapshot.setProperty(KEY_HOST_FINGERPRINT, currentHostFingerprint);
            try {
                File parent = cacheFile.getParentFile();
                if (parent != null && !parent.exists()) parent.mkdirs();
                try (FileOutputStream output = new FileOutputStream(cacheFile)) {
                    snapshot.store(output, "DouyinFit version fingerprint cache");
                }
            } catch (IOException | RuntimeException ignored) {
            }
        }
    }
}
