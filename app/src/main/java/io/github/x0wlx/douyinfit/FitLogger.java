package io.github.x0wlx.douyinfit;

import java.lang.reflect.Method;

public final class FitLogger {
    public static final String TAG = "DouyinFit";
    public static final String PROP_LOG = "debug.douyinfit.log";

    enum Mode { OFF, DIAG, VERBOSE }

    private static volatile Mode mode;

    private FitLogger() {}

    public static boolean isEnabled() {
        if (mode == null) refresh();
        return mode != Mode.OFF;
    }

    public static void refresh() {
        mode = resolveMode(DiagLog.DIAG_BUILD_ENABLED, readSystemProperty(PROP_LOG));
    }

    static Mode resolveMode(boolean diagBuild, String property) {
        if ("1".equals(property)) return Mode.VERBOSE;
        return diagBuild ? Mode.DIAG : Mode.OFF;
    }

    public static void setEnabledForTest(boolean enabled) {
        mode = enabled ? Mode.DIAG : Mode.OFF;
    }

    public static void d(String category) {
        d(category, null);
    }

    public static void d(String category, String fields) {
        if (isEnabled()) DiagLog.log(mode == Mode.VERBOSE ? 'D' : '-', category, fields);
    }

    public static void w(String category) {
        w(category, null);
    }

    public static void w(String category, String fields) {
        DiagLog.log('W', category, fields);
    }

    public static void e(String category, Throwable error) {
        if (!isEnabled()) return;
        DiagLog.log('E', category, error == null ? null : "error=" + DiagLog.shortClass(error.getClass()));
    }

    private static String readSystemProperty(String key) {
        try {
            Class<?> sp = Class.forName("android.os.SystemProperties");
            Method get = sp.getMethod("get", String.class, String.class);
            return (String) get.invoke(null, key, "0");
        } catch (Throwable ignored) {
            return "0";
        }
    }
}
