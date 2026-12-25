package io.github.x0wlx.douyinfit.hooks;

import android.graphics.Matrix;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.FrameLayout;

import io.github.libxposed.api.XposedInterface;
import io.github.x0wlx.douyinfit.FitLogger;
import io.github.x0wlx.douyinfit.FitMath;
import io.github.x0wlx.douyinfit.SceneGate;
import io.github.x0wlx.douyinfit.ViewStateStore;
import io.github.x0wlx.douyinfit.healing.FingerprintCache;
import io.github.x0wlx.douyinfit.healing.RuntimeWatchdog;

import java.lang.reflect.Method;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Two-tier layout execution (L1 / L2):
 * - L1: Idempotent LayoutParams inward-shrink + parent OnLayoutChangeListener + TextureView matrix reset.
 * - L2: Dynamic leaf-subclass layout(l, t, r, b) terminal correction activated only when watchdog
 *   detects 2 consecutive non-convergences. Never hooks global View.layout.
 */
public final class LayoutExecutionHook {

    private final XposedInterface xposed;
    private final ViewStateStore stateStore;
    private final SizeSourceHook sizeSourceHook;
    private final RuntimeWatchdog watchdog;
    private final FingerprintCache cache;
    private final Set<Class<?>> hookedL2LeafClasses = Collections.newSetFromMap(new ConcurrentHashMap<>());

    public LayoutExecutionHook(
            XposedInterface xposed,
            ViewStateStore stateStore,
            SizeSourceHook sizeSourceHook,
            RuntimeWatchdog watchdog,
            FingerprintCache cache) {
        this.xposed = xposed;
        this.stateStore = stateStore;
        this.sizeSourceHook = sizeSourceHook;
        this.watchdog = watchdog;
        this.cache = cache;
    }

    public void installL1Hooks() {
        hookSetLayoutParams();
        hookTextureViewSetTransform();
    }

    private void hookSetLayoutParams() {
        try {
            Method setLp = View.class.getDeclaredMethod("setLayoutParams", ViewGroup.LayoutParams.class);
            xposed.deoptimize(setLp);
            xposed.hook(setLp).intercept(chain -> {
                Object thisObj = chain.getThisObject();
                List<Object> args = chain.getArgs();
                if (!(thisObj instanceof View) || args == null || args.isEmpty()
                        || !(args.get(0) instanceof ViewGroup.LayoutParams)) {
                    return chain.proceed();
                }

                View view = (View) thisObj;
                if (!SceneGate.isRenderView(view)) {
                    return chain.proceed();
                }

                ViewStateStore.ViewState state = stateStore.getOrCreate(view);
                if (state.applyingLayoutParams) {
                    return chain.proceed();
                }

                ViewGroup.LayoutParams lp = (ViewGroup.LayoutParams) args.get(0);
                ViewParent parent = view.getParent();
                if (parent instanceof View) {
                    View parentView = (View) parent;
                    ensureParentListener(view, parentView, state);
                    int containerW = parentView.getWidth();
                    int containerH = parentView.getHeight();
                    if (containerW > 0 && containerH > 0 && SceneGate.shouldApply(view, containerW, containerH)) {
                        FitMath.VideoSpec spec = sizeSourceHook.resolveVideoSpec(view, lp, containerW, containerH);
                        if (spec != null) {
                            FitMath.FitResult target = FitMath.computeTargetSize(containerW, containerH, spec);
                            if (target != null) {
                                applyTargetToLayoutParams(lp, target);
                                state.lastTargetW = target.width;
                                state.lastTargetH = target.height;
                                state.lastApplyTimeMs = System.currentTimeMillis();
                                FitLogger.d("L1 setLayoutParams -> " + target.width + "x" + target.height
                                        + " (container " + containerW + "x" + containerH + ")");
                            }
                        }
                    }
                }

                return chain.proceed();
            });
            FitLogger.d("L1 hooked View.setLayoutParams");
        } catch (Throwable t) {
            FitLogger.e("Failed to hook View.setLayoutParams", t);
        }
    }

    private void hookTextureViewSetTransform() {
        try {
            Method setTransform = TextureView.class.getDeclaredMethod("setTransform", Matrix.class);
            xposed.deoptimize(setTransform);
            xposed.hook(setTransform).intercept(chain -> {
                Object thisObj = chain.getThisObject();
                List<Object> args = chain.getArgs();
                if (thisObj instanceof TextureView && args != null && !args.isEmpty()) {
                    TextureView tv = (TextureView) thisObj;
                    ViewStateStore.ViewState state = stateStore.get(tv);
                    if (state != null && state.lastTargetW > 0 && state.lastTargetH > 0) {
                        // Reset host cover crop matrix to identity
                        Matrix identity = new Matrix();
                        FitLogger.d("L1 TextureView.setTransform reset to identity");
                        return chain.proceed(new Object[] { identity });
                    }
                }
                return chain.proceed();
            });
            FitLogger.d("L1 hooked TextureView.setTransform");
        } catch (Throwable t) {
            FitLogger.e("Failed to hook TextureView.setTransform", t);
        }
    }

    private void ensureParentListener(View renderView, View parentView, ViewStateStore.ViewState state) {
        if (state.parentListenerAttached) {
            return;
        }
        state.parentListenerAttached = true;
        // Probe parent class once on new view mount for S2 callbacks
        sizeSourceHook.tryHookVideoSizeCallbackClass(parentView.getClass());
        parentView.addOnLayoutChangeListener((v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
            int containerW = right - left;
            int containerH = bottom - top;
            if (containerW <= 0 || containerH <= 0) {
                return;
            }
            if (!SceneGate.shouldApply(renderView, containerW, containerH)) {
                return;
            }
            ViewGroup.LayoutParams currentLp = renderView.getLayoutParams();
            FitMath.VideoSpec spec = sizeSourceHook.resolveVideoSpec(renderView, currentLp, containerW, containerH);
            if (spec == null) {
                return;
            }
            FitMath.FitResult target = FitMath.computeTargetSize(containerW, containerH, spec);
            if (target == null) {
                return;
            }

            int actualW = renderView.getWidth();
            int actualH = renderView.getHeight();
            if (actualW > 0 && actualH > 0 && state.lastTargetW > 0 && state.lastTargetH > 0) {
                boolean converged = FitMath.isConverged(actualW, actualH, state.lastTargetW, state.lastTargetH);
                if (watchdog.recordLayoutConvergence(converged)) {
                    FitLogger.w("Watchdog activated L2 on leaf class: " + renderView.getClass().getName());
                    activateL2ForLeafClass(renderView.getClass());
                }
            }

            if (currentLp != null && !FitMath.isConverged(currentLp.width, currentLp.height, target.width, target.height)) {
                state.applyingLayoutParams = true;
                try {
                    applyTargetToLayoutParams(currentLp, target);
                    state.lastTargetW = target.width;
                    state.lastTargetH = target.height;
                    renderView.setLayoutParams(currentLp);
                } finally {
                    state.applyingLayoutParams = false;
                }
            }
        });
    }

    /**
     * L2: Hooks layout(int, int, int, int) ONLY on the specific dynamic leaf subclass
     * of SurfaceView/TextureView, never on android.view.View globally.
     */
    public void activateL2ForLeafClass(Class<?> leafClass) {
        if (leafClass == null || leafClass == View.class || leafClass == ViewGroup.class) {
            return;
        }
        if (!hookedL2LeafClasses.add(leafClass)) {
            return;
        }
        if (cache != null) {
            cache.setL2LeafClass(leafClass.getName());
        }
        try {
            Method layoutMethod = leafClass.getMethod("layout", int.class, int.class, int.class, int.class);
            // Guard against hooking base View.layout
            if (layoutMethod.getDeclaringClass() == View.class) {
                FitLogger.w("L2 skipped: leaf class does not override layout(): " + leafClass.getName());
                return;
            }
            xposed.deoptimize(layoutMethod);
            xposed.hook(layoutMethod).intercept(chain -> {
                Object thisObj = chain.getThisObject();
                List<Object> args = chain.getArgs();
                if (thisObj instanceof View && args != null && args.size() == 4) {
                    View view = (View) thisObj;
                    ViewStateStore.ViewState state = stateStore.get(view);
                    ViewParent parent = view.getParent();
                    if (state != null && state.lastTargetW > 0 && state.lastTargetH > 0
                            && parent instanceof View) {
                        View pv = (View) parent;
                        int cw = pv.getWidth();
                        int ch = pv.getHeight();
                        if (cw > 0 && ch > 0) {
                            int l = (cw - state.lastTargetW) / 2;
                            int t = (ch - state.lastTargetH) / 2;
                            int r = l + state.lastTargetW;
                            int b = t + state.lastTargetH;
                            FitLogger.d("L2 terminal layout correction -> [" + l + "," + t + "," + r + "," + b + "]");
                            return chain.proceed(new Object[] { l, t, r, b });
                        }
                    }
                }
                return chain.proceed();
            });
            FitLogger.d("L2 hooked leaf layout() on " + leafClass.getName());
        } catch (Throwable t) {
            FitLogger.e("Failed to activate L2 on " + leafClass.getName(), t);
        }
    }

    private static void applyTargetToLayoutParams(ViewGroup.LayoutParams lp, FitMath.FitResult target) {
        lp.width = target.width;
        lp.height = target.height;
        if (lp instanceof FrameLayout.LayoutParams) {
            ((FrameLayout.LayoutParams) lp).gravity = android.view.Gravity.CENTER;
        }
    }
}
