package io.github.x0wlx.douyinfit;

import android.util.Log;

import java.lang.reflect.Method;

/**
 * Default-silent logger controlled by system property {@code debug.douyinfit.log=1}.
 */
public final class FitLogger {
    public static final String TAG = "DouyinFit";
    public static final String PROP_LOG = "debug.douyinfit.log";

    private static volatile boolean sInitialized = false;
    private static volatile boolean sEnabled = false;

    private FitLogger() {}

    public static boolean isEnabled() {
        if (!sInitialized) {
            refresh();
        }
        return sEnabled;
    }

    public static void refresh() {
        sEnabled = "1".equals(readSystemProperty(PROP_LOG));
        sInitialized = true;
    }

    public static void setEnabledForTest(boolean enabled) {
        sEnabled = enabled;
        sInitialized = true;
    }

    public static void d(String msg) {
        if (isEnabled()) {
            Log.d(TAG, msg);
        }
    }

    public static void w(String msg) {
        if (isEnabled()) {
            Log.w(TAG, msg);
        }
    }

    public static void e(String msg, Throwable t) {
        if (isEnabled()) {
            Log.e(TAG, msg, t);
        }
    }

    private static String readSystemProperty(String key) {
        try {
            Class<?> sp = Class.forName("android.os.SystemProperties");
            Method get = sp.getMethod("get", String.class, String.class);
            Object val = get.invoke(null, key, "0");
            return val != null ? val.toString() : "0";
        } catch (Throwable ignored) {
            return "0";
        }
    }
}
