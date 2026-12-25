package io.github.x0wlx.douyinfit;

import android.app.Application;
import android.content.Context;
import android.content.pm.PackageInfo;

import io.github.libxposed.api.XposedModule;
import io.github.x0wlx.douyinfit.healing.FingerprintCache;
import io.github.x0wlx.douyinfit.healing.RuntimeWatchdog;
import io.github.x0wlx.douyinfit.hooks.ImageFitHook;
import io.github.x0wlx.douyinfit.hooks.LayoutExecutionHook;
import io.github.x0wlx.douyinfit.hooks.SizeSourceHook;

import java.lang.reflect.Method;

/**
 * DouyinFit libxposed API 102 entry point.
 * Headless (no UI, no Activity), scoped to {@code com.ss.android.ugc.aweme}.
 * Immediately detaches in non-main processes.
 */
public final class DouyinFitModule extends XposedModule {

    public static final String TARGET_PACKAGE = "com.ss.android.ugc.aweme";

    private volatile boolean initialized = false;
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
        if (initialized) {
            return;
        }
        initialized = true;

        FitLogger.refresh();
        FitLogger.d("DouyinFit initializing in main process: " + currentProcessName);

        hookApplicationAttach(param.getClassLoader());
    }

    private void hookApplicationAttach(ClassLoader hostClassLoader) {
        try {
            Method attachBaseContext = Application.class.getDeclaredMethod("attach", Context.class);
            deoptimize(attachBaseContext);
            hook(attachBaseContext).intercept(chain -> {
                Object result = chain.proceed();
                Object thisObj = chain.getThisObject();
                if (thisObj instanceof Application) {
                    installWithContext((Application) thisObj, hostClassLoader);
                }
                return result;
            });
        } catch (Throwable t) {
            FitLogger.e("Failed to hook Application.attach, installing directly", t);
            installDirect(null, hostClassLoader);
        }
    }

    private void installWithContext(Context context, ClassLoader hostClassLoader) {
        FingerprintCache cache = null;
        try {
            String fingerprint = buildHostFingerprint(context);
            cache = new FingerprintCache(context.getCodeCacheDir(), fingerprint);
            if (cache.wasInvalidatedOnUpgrade()) {
                FitLogger.d("Host upgraded (" + fingerprint + "), cache invalidated for re-probing");
            }
        } catch (Throwable t) {
            FitLogger.e("Failed to initialize FingerprintCache", t);
        }
        installDirect(cache, hostClassLoader);
    }

    private void installDirect(FingerprintCache cache, ClassLoader hostClassLoader) {
        ViewStateStore stateStore = new ViewStateStore();
        RuntimeWatchdog watchdog = new RuntimeWatchdog();

        if (cache != null) {
            String preferred = cache.getPreferredSource();
            if (preferred != null) {
                try {
                    watchdog.setActiveSource(RuntimeWatchdog.SizeSource.valueOf(preferred));
                } catch (IllegalArgumentException ignored) {
                }
            }
        }

        SizeSourceHook sizeSourceHook = new SizeSourceHook(this, stateStore, watchdog, cache);
        LayoutExecutionHook layoutHook = new LayoutExecutionHook(
                this, stateStore, sizeSourceHook, watchdog, cache);
        layoutHook.installL1Hooks();

        // v1.1: fullscreen Feed multi-image / album full-display hook
        new ImageFitHook(this).installHooks();

        if (cache != null && cache.getL2LeafClass() != null && hostClassLoader != null) {
            try {
                Class<?> leaf = Class.forName(cache.getL2LeafClass(), false, hostClassLoader);
                layoutHook.activateL2ForLeafClass(leaf);
            } catch (Throwable ignored) {
            }
        }
    }

    private static String buildHostFingerprint(Context context) {
        try {
            PackageInfo pi = context.getPackageManager().getPackageInfo(context.getPackageName(), 0);
            long versionCode = pi.getLongVersionCode();
            return versionCode + "_" + pi.lastUpdateTime;
        } catch (Throwable ignored) {
            return "unknown";
        }
    }
}
