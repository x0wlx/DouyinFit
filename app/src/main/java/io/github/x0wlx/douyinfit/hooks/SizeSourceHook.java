package io.github.x0wlx.douyinfit.hooks;

import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;

import io.github.libxposed.api.XposedInterface;
import io.github.x0wlx.douyinfit.FitLogger;
import io.github.x0wlx.douyinfit.FitMath;
import io.github.x0wlx.douyinfit.SceneGate;
import io.github.x0wlx.douyinfit.ViewStateStore;
import io.github.x0wlx.douyinfit.healing.FingerprintCache;
import io.github.x0wlx.douyinfit.healing.RuntimeWatchdog;
import io.github.x0wlx.douyinfit.healing.StructureMatcher;

import java.lang.reflect.Method;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Three-tier video size acquisition (S1 / S2 / S3):
 * - S1: Geometric self-inference from host oversized Cover LayoutParams.
 * - S2: Unobfuscated onVideoSizeChanged method family + field-type topology binding.
 * - S3: Player controller structural fallback via StructureMatcher.
 */
public final class SizeSourceHook {

    private final XposedInterface xposed;
    private final ViewStateStore stateStore;
    private final RuntimeWatchdog watchdog;
    private final FingerprintCache cache;
    private final Set<Class<?>> probedCallbackClasses = Collections.newSetFromMap(new ConcurrentHashMap<>());
    private volatile FitMath.VideoSpec latestGlobalSpec;

    public SizeSourceHook(
            XposedInterface xposed,
            ViewStateStore stateStore,
            RuntimeWatchdog watchdog,
            FingerprintCache cache) {
        this.xposed = xposed;
        this.stateStore = stateStore;
        this.watchdog = watchdog;
        this.cache = cache;
    }

    /**
     * S1: Attempts to infer video aspect ratio from host Cover-mode LayoutParams.
     */
    public FitMath.VideoSpec tryS1InferFromLayoutParams(
            View view,
            ViewGroup.LayoutParams lp,
            int containerW,
            int containerH) {
        if (lp == null || lp.width <= 0 || lp.height <= 0) {
            return null;
        }
        FitMath.VideoSpec inferred = FitMath.inferFromHostCoverLayoutParams(
                lp.width, lp.height, containerW, containerH);
        if (inferred != null) {
            stateStore.updateVideoSpec(view, inferred, "S1");
            watchdog.recordSizeObservation(true);
            FitLogger.d("S1 inferred video size: " + inferred.width + "x" + inferred.height);
        }
        return inferred;
    }

    /**
     * S2: Dynamically hooks unobfuscated onVideoSizeChanged methods on a candidate class
     * (only probed once per class on cold start or new view mount).
     */
    public void tryHookVideoSizeCallbackClass(Class<?> candidateClass) {
        if (candidateClass == null || !probedCallbackClasses.add(candidateClass)) {
            return;
        }
        List<Method> methods = StructureMatcher.findVideoSizeChangedMethods(candidateClass);
        for (Method m : methods) {
            try {
                xposed.deoptimize(m);
                xposed.hook(m).intercept(chain -> {
                    Object result = chain.proceed();
                    try {
                        FitMath.VideoSpec spec = StructureMatcher.extractVideoSpecFromArgs(
                                chain.getArgs().toArray());
                        if (spec != null) {
                            latestGlobalSpec = spec;
                            Object thisObj = chain.getThisObject();
                            View boundView = StructureMatcher.findFieldByType(thisObj, View.class);
                            if (boundView != null && SceneGate.isRenderView(boundView)) {
                                stateStore.updateVideoSpec(boundView, spec, "S2");
                            }
                            watchdog.recordSizeObservation(true);
                            FitLogger.d("S2 captured video size: " + spec.width + "x" + spec.height);
                        }
                    } catch (Throwable t) {
                        FitLogger.e("S2 callback error", t);
                    }
                    return result;
                });
                FitLogger.d("S2 hooked " + candidateClass.getName() + "#" + m.getName());
            } catch (Throwable t) {
                FitLogger.e("Failed to hook S2 method " + m, t);
            }
        }
    }

    /**
     * Resolves the best available VideoSpec for the given render view according to
     * watchdog active source and fallback chain (S1 -> S2 -> S3).
     */
    public FitMath.VideoSpec resolveVideoSpec(View view, ViewGroup.LayoutParams incomingLp, int containerW, int containerH) {
        // Check existing per-view state first
        ViewStateStore.ViewState state = stateStore.get(view);
        if (state != null && state.videoSpec != null && state.videoSpec.isValid()) {
            return state.videoSpec;
        }

        // Try S1
        FitMath.VideoSpec s1 = tryS1InferFromLayoutParams(view, incomingLp, containerW, containerH);
        if (s1 != null) {
            return s1;
        }

        // Try S2 cached global spec if active or available
        if (latestGlobalSpec != null && latestGlobalSpec.isValid()) {
            stateStore.updateVideoSpec(view, latestGlobalSpec, "S2");
            watchdog.recordSizeObservation(true);
            return latestGlobalSpec;
        }

        // Try S3 controller structural fallback when watchdog has switched to S3
        if (watchdog.getActiveSource() == RuntimeWatchdog.SizeSource.S3_CONTROLLER_STRUCT) {
            FitMath.VideoSpec s3 = tryS3ProbeController(view);
            if (s3 != null) {
                stateStore.updateVideoSpec(view, s3, "S3");
                watchdog.recordSizeObservation(true);
                return s3;
            }
        }

        // Record zero-hit and persist preferred source if watchdog switches
        if (watchdog.recordSizeObservation(false)) {
            RuntimeWatchdog.SizeSource next = watchdog.getActiveSource();
            FitLogger.w("Watchdog switched size source to " + next.name());
            if (cache != null) {
                cache.setPreferredSource(next.name());
            }
        }
        return null;
    }

    private FitMath.VideoSpec tryS3ProbeController(View view) {
        // Probe view itself, its tag, and immediate parent
        FitMath.VideoSpec spec = StructureMatcher.probeControllerVideoSize(view);
        if (spec != null) {
            return spec;
        }
        Object tag = view.getTag();
        spec = StructureMatcher.probeControllerVideoSize(tag);
        if (spec != null) {
            return spec;
        }
        ViewParent parent = view.getParent();
        if (parent != null) {
            spec = StructureMatcher.probeControllerVideoSize(parent);
            if (spec != null) {
                return spec;
            }
            tryHookVideoSizeCallbackClass(parent.getClass());
        }
        return null;
    }
}
