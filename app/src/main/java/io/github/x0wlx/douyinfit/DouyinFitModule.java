package io.github.x0wlx.douyinfit;

import android.app.Application;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Build;

import io.github.libxposed.api.XposedModule;
import io.github.x0wlx.douyinfit.healing.FingerprintCache;
import io.github.x0wlx.douyinfit.healing.RuntimeWatchdog;
import io.github.x0wlx.douyinfit.hooks.ImageFitHook;
import io.github.x0wlx.douyinfit.hooks.LayoutExecutionHook;
import io.github.x0wlx.douyinfit.hooks.SizeSourceHook;

import java.lang.reflect.Method;
import java.util.Locale;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * DouyinFit libxposed API 102 entry point.
 * Headless (no UI, no Activity), scoped to {@code com.ss.android.ugc.aweme}.
 * Immediately detaches in non-main processes.
 */
public final class DouyinFitModule extends XposedModule {

    public static final String TARGET_PACKAGE = "com.ss.android.ugc.aweme";

    private static final AtomicBoolean attachHookStarted = new AtomicBoolean();
    private static final InstallGuard INSTALL_GUARD = new InstallGuard();
    private volatile String currentProcessName;

    public DouyinFitModule() {
        super();
    }

    @Override
    public void onModuleLoaded(ModuleLoadedParam param) {
        currentProcessName = param.getProcessName();
        if (!TARGET_PACKAGE.equals(currentProcessName)) {
            // Non-main process (push, miniapp, webview, etc.): detach immediately
            detach();
        }
    }

    @Override
    public void onPackageReady(PackageReadyParam param) {
        if (!TARGET_PACKAGE.equals(param.getPackageName())) {
            return;
        }
        if (currentProcessName != null && !TARGET_PACKAGE.equals(currentProcessName)) {
            detach();
            return;
        }
        if (!attachHookStarted.compareAndSet(false, true)) {
            if (FitLogger.isEnabled()) DiagLog.milestone("PACKAGE_READY", "result=DUPLICATE");
            return;
        }

        FitLogger.refresh();
        if (FitLogger.isEnabled()) DiagLog.milestone("PACKAGE_READY", "result=MAIN_PROCESS");

        // Capture the host declaration before a plugin can supply its own Context.
        ApplicationInfo hostInfo = param.getApplicationInfo();
        hookApplicationAttach(param.getClassLoader(), hostInfo == null ? null : hostInfo.className);
    }

    private void hookApplicationAttach(ClassLoader hostClassLoader, String declaredApplication) {
        try {
            Method attach = Application.class.getDeclaredMethod("attach", Context.class);
            deoptimize(attach);
            hook(attach).intercept(chain -> {
                Object result = chain.proceed();
                boolean claimed = INSTALL_GUARD.isClaimed();
                if (claimed && !FitLogger.isEnabled()) return result;
                if (!(chain.getThisObject() instanceof Application app)) return result;
                if (claimed) {
                    InstallGuard.report(app.getClass(), declaredApplication, InstallGuard.Outcome.ALREADY_CLAIMED);
                    return result;
                }
                String packageName;
                try {
                    packageName = app.getPackageName();
                } catch (Throwable t) {
                    InstallGuard.report(app.getClass(), declaredApplication, InstallGuard.Outcome.IDENTIFY_FAILED);
                    FitLogger.e("ATTACH_IDENTIFY", t);
                    return result;
                }
                InstallGuard.Outcome outcome = INSTALL_GUARD.claimHost(packageName, app.getClass().getName(), declaredApplication);
                InstallGuard.report(app.getClass(), declaredApplication, outcome);
                if (outcome == InstallGuard.Outcome.CLAIMED) {
                    installWithContext(app, hostClassLoader);
                }
                return result;
            });
            if (FitLogger.isEnabled()) DiagLog.milestone("ATTACH_HOOK", "result=INSTALLED");
        } catch (Throwable t) {
            if (INSTALL_GUARD.tryClaim()) {
                if (FitLogger.isEnabled()) {
                    DiagLog.initLogcatOnly();
                    DiagLog.milestone("ATTACH_HOOK", "result=DIRECT_FALLBACK");
                }
                FitLogger.e("ATTACH_DIRECT_FALLBACK", t);
                installDirect(null, hostClassLoader);
            }
        }
    }

    // Claim before touching the fingerprint cache. A plugin may attach before the host.
    static final class InstallGuard {
        enum Outcome {
            CLAIMED, ALREADY_CLAIMED, IDENTIFY_FAILED, DECLARED_MISMATCH,
            WRONG_PACKAGE, MISSING_CLASS, PLUGIN, SAFE_MODE, SUBPROCESS
        }

        private final AtomicBoolean hooksInstalled = new AtomicBoolean();

        boolean isClaimed() {
            return hooksInstalled.get();
        }

        boolean tryClaimHost(String packageName, String className, String declaredApplication) {
            return claimHost(packageName, className, declaredApplication) == Outcome.CLAIMED;
        }

        Outcome claimHost(String packageName, String className, String declaredApplication) {
            if (isClaimed()) return Outcome.ALREADY_CLAIMED;
            if (declaredApplication != null && !declaredApplication.isEmpty()
                    && !declaredApplication.equals(className)) return Outcome.DECLARED_MISMATCH;
            Outcome rejection = rejection(packageName, className);
            if (rejection != null) return rejection;
            return tryClaim() ? Outcome.CLAIMED : Outcome.ALREADY_CLAIMED;
        }

        boolean tryClaim() {
            return hooksInstalled.compareAndSet(false, true);
        }

        static boolean isMainHostApplication(String packageName, String className) {
            return rejection(packageName, className) == null;
        }

        private static Outcome rejection(String packageName, String className) {
            if (!TARGET_PACKAGE.equals(packageName)) return Outcome.WRONG_PACKAGE;
            if (className == null || className.isEmpty()) return Outcome.MISSING_CLASS;
            String name = className.toLowerCase(Locale.ROOT);
            if (name.contains("pluginapplication")) return Outcome.PLUGIN;
            if (name.contains("safemode")) return Outcome.SAFE_MODE;
            if (name.contains("subprocess")) return Outcome.SUBPROCESS;
            return null;
        }

        static void report(Class<?> type, String declaredApplication, Outcome outcome) {
            if (!FitLogger.isEnabled()) return;
            String declaration = declaredApplication == null || declaredApplication.isEmpty() ? "ABSENT"
                    : declaredApplication.equals(type.getName()) ? "MATCH" : "MISMATCH";
            DiagLog.milestone("HOST_ATTACH", "result=" + (outcome == Outcome.CLAIMED ? "INSTALL" : "SKIP")
                    + " reason=" + outcome.name() + " class=" + DiagLog.shortClass(type) + " declared=" + declaration);
        }
    }

    private void installWithContext(Context context, ClassLoader hostClassLoader) {
        PackageInfo host = hostPackageInfo(context);
        long versionCode = hostVersionCode(host);
        if (FitLogger.isEnabled()) {
            DiagLog.init(context, versionCode, currentProcessName, () -> moduleVersionName(context));
            DiagLog.milestone("INSTALL_CONTEXT", host == null ? "status=VERSION_UNKNOWN" : "status=READY");
        }
        FingerprintCache cache = null;
        try {
            String fingerprint = host == null ? "unknown" : versionCode + "_" + host.lastUpdateTime;
            cache = new FingerprintCache(context.getCodeCacheDir(), fingerprint, ForkJoinPool.commonPool());
        } catch (Throwable t) {
            FitLogger.e("HOST_CACHE_INIT", t);
        }
        CacheRestore.reportCache(cache);
        installDirect(cache, hostClassLoader);
    }

    private void installDirect(FingerprintCache cache, ClassLoader hostClassLoader) {
        ViewStateStore stateStore = new ViewStateStore();
        RuntimeWatchdog watchdog = new RuntimeWatchdog();

        CacheRestore.restorePreferredSource(cache, watchdog);

        SizeSourceHook sizeSourceHook = new SizeSourceHook(this, stateStore, watchdog, cache, hostClassLoader);
        LayoutExecutionHook layoutHook = new LayoutExecutionHook(
                this, stateStore, sizeSourceHook, watchdog, cache);
        layoutHook.installL1Hooks();
        sizeSourceHook.installEngineHooks();

        // v1.1: fullscreen Feed multi-image / album full-display hook
        new ImageFitHook(this, hostClassLoader).installHooks();

        Class<?> leaf = CacheRestore.loadLeaf(cache, hostClassLoader);
        if (leaf != null) {
            try {
                layoutHook.activateL2ForLeafClass(leaf);
                if (FitLogger.isEnabled()) CacheRestore.reportLeaf(leaf, layoutHook.isL2ActiveForLeafClass(leaf));
            } catch (Throwable error) {
                CacheRestore.reportFailure(error);
            }
        }
        if (FitLogger.isEnabled()) DiagLog.milestone("INSTALL_DIRECT", "status=COMPLETE");
    }

    static final class CacheRestore {
        static void reportCache(FingerprintCache cache) {
            if (!FitLogger.isEnabled()) return;
            DiagLog.milestone("FINGERPRINT_CACHE", cache == null ? "state=UNAVAILABLE"
                    : cache.wasInvalidatedOnUpgrade() ? "state=INVALIDATED" : "state=READY");
        }

        static void restorePreferredSource(FingerprintCache cache, RuntimeWatchdog watchdog) {
            String preferred = cache == null ? null : cache.getPreferredSource();
            String result = cache == null ? "NO_CACHE" : "EMPTY";
            if (preferred != null) {
                try {
                    watchdog.setActiveSource(RuntimeWatchdog.SizeSource.valueOf(preferred));
                    result = "RESTORED";
                } catch (IllegalArgumentException ignored) {
                    result = "INVALID";
                }
            }
            if (FitLogger.isEnabled()) {
                DiagLog.milestone("PREFERRED_SOURCE", "result=" + result + " source=" + watchdog.getActiveSource().name());
            }
        }

        static Class<?> loadLeaf(FingerprintCache cache, ClassLoader hostClassLoader) {
            String name = cache == null ? null : cache.getL2LeafClass();
            if (name == null || hostClassLoader == null) {
                if (FitLogger.isEnabled()) {
                    DiagLog.milestone("L2_RESTORE", cache == null ? "result=NO_CACHE"
                            : name == null ? "result=EMPTY" : "result=NO_LOADER");
                }
                return null;
            }
            try {
                return Class.forName(name, false, hostClassLoader);
            } catch (Throwable error) {
                reportFailure(error);
                return null;
            }
        }

        static void reportLeaf(Class<?> leaf, boolean active) {
            if (!FitLogger.isEnabled()) return;
            DiagLog.milestone("L2_RESTORE", "result=" + (active ? "RESTORED" : "INACTIVE")
                    + " class=" + DiagLog.shortClass(leaf));
        }

        private static void reportFailure(Throwable error) {
            if (FitLogger.isEnabled()) {
                DiagLog.milestone("L2_RESTORE", "result=FAILED error=" + DiagLog.shortClass(error.getClass()));
            }
        }
    }

    private static PackageInfo hostPackageInfo(Context context) {
        try {
            return context.getPackageManager().getPackageInfo(context.getPackageName(), 0);
        } catch (Throwable ignored) {
            return null;
        }
    }

    @SuppressWarnings("deprecation")
    private static long hostVersionCode(PackageInfo host) {
        if (host == null) return -1L;
        return Build.VERSION.SDK_INT >= 28 ? host.getLongVersionCode() : host.versionCode;
    }

    private String moduleVersionName(Context context) {
        try {
            ApplicationInfo module = getModuleApplicationInfo();
            PackageManager packages = context.getPackageManager();
            PackageInfo info;
            try {
                info = packages.getPackageInfo(module.packageName, 0);
            } catch (PackageManager.NameNotFoundException ignored) {
                info = packages.getPackageArchiveInfo(module.sourceDir, 0);
            }
            if (info != null && info.versionName != null) return info.versionName;
        } catch (Exception ignored) {
        }
        return "unknown";
    }
}
