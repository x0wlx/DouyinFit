package io.github.x0wlx.douyinfit.hooks;

import android.graphics.Matrix;
import android.os.SystemClock;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.FrameLayout;

import io.github.libxposed.api.XposedInterface;
import io.github.x0wlx.douyinfit.DiagLog;
import io.github.x0wlx.douyinfit.FitLogger;
import io.github.x0wlx.douyinfit.FitMath;
import io.github.x0wlx.douyinfit.SceneGate;
import io.github.x0wlx.douyinfit.VideoBinding;
import io.github.x0wlx.douyinfit.ViewStateStore;
import io.github.x0wlx.douyinfit.healing.FingerprintCache;
import io.github.x0wlx.douyinfit.healing.RuntimeWatchdog;

import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Collections;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Two-tier layout execution (L1 / L2):
 * - L1: Fit oversized layouts and remove redundant Cover transforms on active render views.
 * - L2: Correct a render subclass after repeated non-convergence in a stable container.
 */
public final class LayoutExecutionHook {

    private final XposedInterface xposed;
    private final ViewStateStore stateStore;
    private final SizeSourceHook sizeSourceHook;
    private final RuntimeWatchdog watchdog;
    private final FingerprintCache cache;
    private final Set<Class<?>> hookedL2LeafClasses = Collections.newSetFromMap(new ConcurrentHashMap<>());
    private final Set<Class<?>> hookedLayoutOwners = new HashSet<>();
    private final ThreadLocal<float[]> matrixValues = ThreadLocal.withInitial(() -> new float[9]);
    private final ConcurrentHashMap<Class<?>, Optional<Method>> surfaceGetters = new ConcurrentHashMap<>();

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
        sizeSourceHook.setBoundSizeListener(this::onBoundSizeChanged);
        hookSetLayoutParams();
        hookTextureViewSetTransform();
    }

    private void onBoundSizeChanged(View view) {
        ViewStateStore.ViewState state = stateStore.get(view);
        if (state == null || !(view.getParent() instanceof View parent)) return;
        ensureViewListeners(view, state);
        ensureParentListener(view, parent, state);
        recomputeIfNeeded(view, parent, state);
    }

    private void hookSetLayoutParams() {
        try {
            Method setLp = View.class.getDeclaredMethod("setLayoutParams", ViewGroup.LayoutParams.class);
            xposed.deoptimize(setLp);
            xposed.hook(setLp).intercept(chain -> {
                Object thisObj = chain.getThisObject();
                if (!(thisObj instanceof View) || !SceneGate.isRenderView((View) thisObj)) {
                    return chain.proceed();
                }
                if (!(chain.getArg(0) instanceof ViewGroup.LayoutParams lp)) {
                    return chain.proceed();
                }

                View view = (View) thisObj;
                ViewStateStore.ViewState state = stateStore.getOrCreate(view);
                if (state.applyingLayoutParams) {
                    registerRenderSurface(view);
                    return chain.proceed();
                }

                ensureViewListeners(view, state);
                ViewParent parent = view.getParent();
                View parentView = parent instanceof View ? (View) parent : null;
                ensureParentListener(view, parentView, state);
                int containerW = parentView != null ? parentView.getWidth() : 0;
                int containerH = parentView != null ? parentView.getHeight() : 0;
                // Our own setLayoutParams is guarded above. A host fit wins even before attach.
                if (state.shouldYieldToHost(lp.width, lp.height, containerW, containerH, true)) {
                    if (DiagLog.isEnabled()) traceHostLp(view, lp, state, containerW, containerH, true);
                    stateStore.clearVideoBinding(view);
                    return chain.proceed();
                }
                if (!passesGate(view, lp, containerW, containerH)) {
                    if (state.activeCoverOverride) stateStore.clearVideoBinding(view);
                    sizeSourceHook.cachePendingS1IfCover(view, lp, containerW, containerH);
                    return chain.proceed();
                }

                FitMath.FitResult target = resolveTarget(view, lp, state, containerW, containerH);
                if (target != null) {
                    applyTarget(view, lp, state, target, containerW, containerH);
                }
                return chain.proceed();
            });
            if (DiagLog.isEnabled()) DiagLog.milestone("HOOK_L1", "cls=View method=setLayoutParams");
        } catch (Throwable t) {
            FitLogger.e("L1_HOOK_LAYOUT", t);
        }
    }

    private void hookTextureViewSetTransform() {
        try {
            Method setTransform = TextureView.class.getDeclaredMethod("setTransform", Matrix.class);
            xposed.deoptimize(setTransform);
            xposed.hook(setTransform).intercept(chain -> {
                Object thisObj = chain.getThisObject();
                if (!(thisObj instanceof TextureView)) {
                    return chain.proceed();
                }
                TextureView view = (TextureView) thisObj;
                ViewStateStore.ViewState state = stateStore.get(view);
                if (!(chain.getArg(0) instanceof Matrix matrix)) {
                    return chain.proceed();
                }
                float[] values = matrixValues.get();
                matrix.getValues(values);
                if (state == null || !state.activeCoverOverride) {
                    if (inferTextureCover(view, values)) return chain.proceed(new Object[] { new Matrix() });
                    return chain.proceed();
                }
                boolean cover = FitMath.shouldResetTextureTransform(values, state.lastTargetW, state.lastTargetH,
                        state.lastContainerW, state.lastContainerH);
                boolean hostFit = cover && state.yieldsToLayout(view.getWidth(), view.getHeight(),
                        state.lastContainerW, state.lastContainerH);
                if (!cover || hostFit || !canApplyOverride(view, state)) {
                    if (DiagLog.isEnabled() && !HookDiag.identity(values)) {
                        String reason = !cover ? "NOT_COVER" : hostFit ? "HOST_FIT" : "INACTIVE";
                        HookDiag.trace("TX_PASS", view, "reason=" + reason + " scale=" + HookDiag.scale(values[0], values[4]));
                    }
                    return chain.proceed();
                }
                if (DiagLog.isEnabled()) {
                    HookDiag.trace("TX_RESET", view, "scale=" + HookDiag.scale(values[0], values[4])
                            + " target=" + state.lastTargetW + "x" + state.lastTargetH);
                }
                return chain.proceed(new Object[] { new Matrix() });
            });
            if (DiagLog.isEnabled()) DiagLog.milestone("HOOK_L1", "cls=TextureView method=setTransform");
        } catch (Throwable t) {
            FitLogger.e("L1_HOOK_TRANSFORM", t);
        }
    }

    private boolean inferTextureCover(TextureView view, float[] values) {
        try {
            if (!FitMath.shouldResetTextureTransform(values) || !(view.getParent() instanceof View parent)) return false;
            int width = parent.getWidth();
            int height = parent.getHeight();
            ViewGroup.LayoutParams lp = view.getLayoutParams();
            if (lp == null || !FitMath.isFullContainerLayout(lp.width, lp.height, width, height)) return false;
            FitMath.VideoSpec inferred = FitMath.inferFromTextureCoverTransform(values, width, height);
            if (inferred == null || !passesGate(view, lp, width, height)) return false;
            ViewStateStore.ViewState state = stateStore.getOrCreate(view);
            if (state.applyingLayoutParams || state.activeCoverOverride) return false;
            ensureViewListeners(view, state);
            ensureParentListener(view, parent, state);
            long generation;
            FitMath.VideoSpec previous;
            String previousSource;
            long previousTime;
            synchronized (stateStore) {
                generation = state.bindingGeneration;
                previous = state.videoSpec;
                previousSource = state.sizeSource;
                previousTime = state.videoSpecTimestampMs;
                state.setVideoSpec(inferred, VideoBinding.S1_TX, SystemClock.elapsedRealtime());
            }
            boolean posted = false;
            try {
                posted = view.post(() -> {
                    try {
                        synchronized (stateStore) {
                            if (stateStore.get(view) != state || !state.isCurrentCallback(generation, inferred)) return;
                            state.clearPending();
                        }
                        if (view.getParent() == parent) recomputeIfNeeded(view, parent, state);
                    } catch (Throwable error) {
                        FitLogger.e("TX_RECHECK", error);
                    }
                });
            } finally {
                if (!posted) {
                    synchronized (stateStore) {
                        if (state.isCurrentCallback(generation, inferred) && VideoBinding.S1_TX.equals(state.sizeSource)) {
                            state.setVideoSpec(previous, previousSource, previousTime);
                        }
                    }
                }
            }
            if (!posted) return false;
            if (DiagLog.isEnabled()) {
                HookDiag.trace("S1_TX", view, "src=S1_TX spec=" + inferred.width + "x" + inferred.height
                        + " cont=" + width + "x" + height + " scale=" + HookDiag.scale(values[0], values[4]));
            }
            return true;
        } catch (Throwable error) {
            FitLogger.e("TX_INFER", error);
            return false;
        }
    }

    private static boolean passesGate(View view, ViewGroup.LayoutParams lp, int containerW, int containerH) {
        if (!DiagLog.isEnabled()) {
            return containerW > 0 && containerH > 0 && SceneGate.shouldApply(view, containerW, containerH);
        }
        SceneGate.VideoGateResult gate;
        try {
            gate = SceneGate.evaluateVideo(view, containerW, containerH);
        } catch (Throwable ignored) {
            return containerW > 0 && containerH > 0 && SceneGate.shouldApply(view, containerW, containerH);
        }
        if (!gate.allowed) {
            HookDiag.trace("VIDEO_GATE", view, "cls=" + DiagLog.shortClass(view.getClass())
                    + " lp=" + lp.width + "x" + lp.height + " cont=" + containerW + "x" + containerH
                    + " reason=" + gate.reason + " detail=" + (gate.detail.isEmpty() ? "none" : gate.detail));
        }
        return gate.allowed;
    }

    private static void traceHostLp(View view, ViewGroup.LayoutParams lp, ViewStateStore.ViewState state,
                                    int containerW, int containerH, boolean hostRequest) {
        HookDiag.trace("YIELD_HOST_LP", view, "lp=" + lp.width + "x" + lp.height
                + " cont=" + containerW + "x" + containerH + " prev=" + state.lastTargetW + "x" + state.lastTargetH
                + " hostReq=" + hostRequest);
    }

    private static void traceHostLayout(View view, ViewStateStore.ViewState state, int width, int height) {
        HookDiag.trace("YIELD_HOST_LAYOUT", view, "view=" + width + "x" + height
                + " cont=" + state.lastContainerW + "x" + state.lastContainerH
                + " prev=" + state.lastTargetW + "x" + state.lastTargetH);
    }

    private boolean canApplyOverride(View view, ViewStateStore.ViewState state) {
        if (state.applyingLayoutParams || state.attachedParentRef == null) {
            return false;
        }
        View parent = state.attachedParentRef.get();
        if (parent == null || view.getParent() != parent) {
            return false;
        }
        int containerW = parent.getWidth();
        int containerH = parent.getHeight();
        if (!state.hasCurrentTarget(containerW, containerH)) return false;
        if (VideoBinding.S2_GLOBAL.equals(state.sizeSource)) {
            synchronized (stateStore) {
                if (state.expireGlobal(SystemClock.elapsedRealtime())) {
                    if (DiagLog.isEnabled()) {
                        HookDiag.trace("S2_GLOBAL_EXPIRE", view, "state=BOUND gen=" + state.bindingGeneration);
                    }
                    return false;
                }
            }
        }
        ViewGroup.LayoutParams lp = view.getLayoutParams();
        return lp != null && state.ownsTarget(lp.width, lp.height)
                && passesGate(view, lp, containerW, containerH);
    }

    private void ensureParentListener(View renderView, View parentView, ViewStateStore.ViewState state) {
        View oldParent = state.attachedParentRef != null ? state.attachedParentRef.get() : null;
        if (parentView != null && oldParent == parentView && state.parentLayoutListener != null) {
            return;
        }
        if (state.attachedParentRef != null) {
            removeParentListener(state);
            if (oldParent != parentView || parentView == null) {
                stateStore.clearVideoBinding(renderView);
                if (DiagLog.isEnabled()) {
                    HookDiag.trace("REPARENT", renderView, "oldP=" + DiagLog.viewId(oldParent)
                            + " newP=" + DiagLog.viewId(parentView) + " gen=" + state.bindingGeneration);
                }
            }
        }
        if (parentView == null) {
            return;
        }

        WeakReference<View> renderRef = new WeakReference<>(renderView);
        state.parentLayoutListener = new View.OnLayoutChangeListener() {
            private int consecutiveFailures;

            @Override
            public void onLayoutChange(View parent, int left, int top, int right, int bottom,
                                       int oldLeft, int oldTop, int oldRight, int oldBottom) {
                View child = renderRef.get();
                if (child == null || state.parentLayoutListener != this) {
                    parent.removeOnLayoutChangeListener(this);
                    return;
                }
                if (state.applyingLayoutParams || child.getParent() != parent) {
                    return;
                }
                int targetW = state.lastTargetW;
                int targetH = state.lastTargetH;
                boolean comparable = state.activeCoverOverride && targetW > 0 && targetH > 0
                        && state.lastContainerW == parent.getWidth() && state.lastContainerH == parent.getHeight()
                        && right - left == oldRight - oldLeft && bottom - top == oldBottom - oldTop;
                recomputeIfNeeded(child, parent, state);
                if (!comparable || !state.activeCoverOverride || targetW != state.lastTargetW
                        || targetH != state.lastTargetH || child.getWidth() <= 0 || child.getHeight() <= 0) {
                    consecutiveFailures = 0;
                    return;
                }
                int actualW = child.getWidth();
                int actualH = child.getHeight();
                boolean converged = FitMath.isConverged(actualW, actualH, targetW, targetH);
                watchdog.recordLayoutConvergence(converged);
                if (converged) {
                    consecutiveFailures = 0;
                } else {
                    consecutiveFailures++;
                    if (DiagLog.isEnabled()) {
                        String id = DiagLog.viewId(child);
                        String geometry = "actual=" + actualW + "x" + actualH + " target=" + targetW + "x" + targetH;
                        DiagLog.eventThrottled("NON_CONVERGE", id, geometry + ":" + Math.min(consecutiveFailures,
                                RuntimeWatchdog.NON_CONVERGENCE_L2_THRESHOLD), 1000L,
                                id + " " + geometry + " fails=" + consecutiveFailures);
                    }
                    if (consecutiveFailures == RuntimeWatchdog.NON_CONVERGENCE_L2_THRESHOLD) {
                        activateL2ForLeafClass(child.getClass());
                    }
                }
            }
        };
        state.attachedParentRef = new WeakReference<>(parentView);
        parentView.addOnLayoutChangeListener(state.parentLayoutListener);
        state.parentListenerAttached = true;
        sizeSourceHook.tryHookVideoSizeCallbackClass(parentView.getClass());
    }

    private static void removeParentListener(ViewStateStore.ViewState state) {
        View parent = state.attachedParentRef != null ? state.attachedParentRef.get() : null;
        if (parent != null && state.parentLayoutListener != null) {
            parent.removeOnLayoutChangeListener(state.parentLayoutListener);
        }
        state.attachedParentRef = null;
        state.parentLayoutListener = null;
        state.parentListenerAttached = false;
    }

    private static Optional<Method> surfaceGetter(Class<?> type) {
        try {
            Method getter = type.getMethod("getSurface");
            if (Modifier.isStatic(getter.getModifiers())) return Optional.empty();
            if (!Modifier.isPublic(getter.getDeclaringClass().getModifiers())) getter.setAccessible(true);
            return Optional.of(getter);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
            return Optional.empty();
        }
    }

    private void registerRenderSurface(View view) {
        if (!sizeSourceHook.observesEngineOutputs()) return;
        try {
            if (view instanceof SurfaceView surfaceView) {
                SurfaceHolder holder = surfaceView.getHolder();
                if (holder == null) return;
                Surface surface = null;
                try {
                    surface = holder.getSurface();
                } catch (RuntimeException ignored) {
                }
                sizeSourceHook.registerSurfaces(view, holder, surface);
            } else if (view instanceof TextureView) {
                Optional<Method> getter = surfaceGetters.computeIfAbsent(view.getClass(), LayoutExecutionHook::surfaceGetter);
                if (getter.isPresent()) {
                    Object value = getter.get().invoke(view);
                    sizeSourceHook.registerSurfaces(view, null, value instanceof Surface surface ? surface : null);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private void ensureViewListeners(View renderView, ViewStateStore.ViewState state) {
        registerRenderSurface(renderView);
        if (state.viewListenersAttached) {
            return;
        }
        renderView.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(View view) {
                registerRenderSurface(view);
                ViewParent parent = view.getParent();
                if (DiagLog.isEnabled()) HookDiag.trace("ATTACH", view, "p=" + DiagLog.viewId(parent)
                        + " gen=" + state.bindingGeneration);
                if (parent instanceof View) {
                    ensureParentListener(view, (View) parent, state);
                    recomputeIfNeeded(view, (View) parent, state);
                }
            }

            @Override
            public void onViewDetachedFromWindow(View view) {
                boolean hadOverride = state.activeCoverOverride;
                removeParentListener(state);
                sizeSourceHook.detachRenderView(view);
                if (DiagLog.isEnabled()) HookDiag.trace("DETACH", view, "hadOverride=" + hadOverride
                        + " gen=" + state.bindingGeneration);
            }
        });
        renderView.addOnLayoutChangeListener((view, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
            int width = right - left;
            int height = bottom - top;
            if (state.applyingLayoutParams || width <= 0 || height <= 0) {
                return;
            }
            ViewParent parent = view.getParent();
            if (!(parent instanceof View)) {
                return;
            }
            View parentView = (View) parent;
            boolean parentChanged = state.attachedParentRef == null || state.attachedParentRef.get() != parentView;
            if (parentChanged) {
                ensureParentListener(view, parentView, state);
            }
            if (state.activeCoverOverride && state.yieldsToLayout(
                    width, height, parentView.getWidth(), parentView.getHeight())) {
                if (DiagLog.isEnabled()) traceHostLayout(view, state, width, height);
                stateStore.clearVideoBinding(view);
                return;
            }
            boolean sizeChanged = width != oldRight - oldLeft || height != oldBottom - oldTop;
            if (parentChanged || state.pendingS1Spec != null || (sizeChanged && (!state.activeCoverOverride
                    || !FitMath.isConverged(width, height, state.lastTargetW, state.lastTargetH)))) {
                recomputeIfNeeded(view, parentView, state);
            }
        });
        state.viewListenersAttached = true;
    }

    private void recomputeIfNeeded(View renderView, View parentView, ViewStateStore.ViewState state) {
        if (state.applyingLayoutParams || renderView.getParent() != parentView) {
            return;
        }
        int containerW = parentView.getWidth();
        int containerH = parentView.getHeight();
        ViewGroup.LayoutParams lp = renderView.getLayoutParams();
        if (lp != null && state.shouldYieldToHost(lp.width, lp.height, containerW, containerH, false)) {
            if (DiagLog.isEnabled()) traceHostLp(renderView, lp, state, containerW, containerH, false);
            stateStore.clearVideoBinding(renderView);
            return;
        }
        if (lp == null || !passesGate(renderView, lp, containerW, containerH)) {
            if (state.activeCoverOverride) {
                stateStore.clearVideoBinding(renderView);
            }
            return;
        }
        FitMath.FitResult target = resolveTarget(renderView, lp, state, containerW, containerH);
        if (target == null) {
            return;
        }
        if (FitMath.isConverged(lp.width, lp.height, target.width, target.height)) {
            if (state.activeCoverOverride) {
                recordTarget(renderView, state, target, containerW, containerH, state.lastApplyTimeMs);
            }
            return;
        }
        state.applyingLayoutParams = true;
        try {
            if (applyTarget(renderView, lp, state, target, containerW, containerH)) renderView.setLayoutParams(lp);
        } finally {
            state.applyingLayoutParams = false;
        }
    }

    private FitMath.FitResult resolveTarget(View view, ViewGroup.LayoutParams lp, ViewStateStore.ViewState state,
                                            int containerW, int containerH) {
        FitMath.VideoSpec spec = sizeSourceHook.resolveVideoSpec(view, lp, containerW, containerH);
        FitMath.FitResult target = FitMath.computeTargetSize(containerW, containerH, spec);
        if (target == null || (lp.width == containerW && lp.height == containerH && target.snapped)) {
            if (target == null && DiagLog.isEnabled()) {
                String reason = spec == null ? "NO_SPEC" : "INVALID_SPEC";
                HookDiag.trace("L1_NO_TARGET", view, layoutFields(view, state, containerW, containerH)
                        + " lp=" + lp.width + "x" + lp.height + " reason=" + reason);
            }
            if (state.activeCoverOverride) stateStore.clearActiveOverride(view);
            return null;
        }
        return target;
    }

    private static String layoutFields(View view, ViewStateStore.ViewState state, int containerW, int containerH) {
        String scale;
        try {
            scale = HookDiag.scale(view.getScaleX(), view.getScaleY());
        } catch (Throwable ignored) {
            scale = "unknown";
        }
        return "cls=" + DiagLog.shortClass(view.getClass()) + " src=" + (state.sizeSource == null ? "NONE" : state.sizeSource)
                + " cont=" + containerW + "x" + containerH + " scale=" + scale;
    }

    private static boolean recordTarget(View view, ViewStateStore.ViewState state, FitMath.FitResult target,
                                        int containerW, int containerH, long nowMs) {
        if (state.recordTarget(target, containerW, containerH, nowMs)) return true;
        if (DiagLog.isEnabled()) HookDiag.trace("TARGET_RACE_REJECT", view, "target=" + target.width + "x" + target.height);
        return false;
    }

    private static boolean applyTarget(View view, ViewGroup.LayoutParams lp, ViewStateStore.ViewState state,
                                       FitMath.FitResult target, int containerW, int containerH) {
        if (!recordTarget(view, state, target, containerW, containerH, SystemClock.elapsedRealtime())) return false;
        int inputW = lp.width;
        int inputH = lp.height;
        applyTargetToLayoutParams(lp, target);
        if (DiagLog.isEnabled()) {
            HookDiag.trace("L1_APPLY", view, layoutFields(view, state, containerW, containerH)
                    + " inLp=" + inputW + "x" + inputH + " target=" + target.width + "x" + target.height
                    + " snapped=" + target.snapped);
        }
        return true;
    }

    /**
     * L2: Hooks layout(int, int, int, int) ONLY on the specific dynamic leaf subclass
     * of SurfaceView/TextureView, never on android.view.View globally.
     */
    public synchronized void activateL2ForLeafClass(Class<?> leafClass) {
        if (leafClass == null || hookedL2LeafClasses.contains(leafClass)
                || !(SurfaceView.class.isAssignableFrom(leafClass) || TextureView.class.isAssignableFrom(leafClass))) {
            return;
        }
        try {
            Method layoutMethod = leafClass.getMethod("layout", int.class, int.class, int.class, int.class);
            Class<?> owner = layoutMethod.getDeclaringClass();
            if (owner == View.class || owner == SurfaceView.class || owner == TextureView.class
                    || Modifier.isAbstract(layoutMethod.getModifiers())) {
                return;
            }
            if (!hookedLayoutOwners.contains(owner)) {
                xposed.deoptimize(layoutMethod);
                xposed.hook(layoutMethod).intercept(this::onLeafLayout);
                hookedLayoutOwners.add(owner);
            }
            hookedL2LeafClasses.add(leafClass);
            if (cache != null && !leafClass.getName().equals(cache.getL2LeafClass())) {
                cache.setL2LeafClass(leafClass.getName());
            }
            if (DiagLog.isEnabled()) {
                DiagLog.milestone("HOOK_L2", "leaf=" + DiagLog.shortClass(leafClass)
                        + " owner=" + DiagLog.shortClass(owner) + " method=layout");
            }
        } catch (Throwable t) {
            FitLogger.e("L2_HOOK", t);
        }
    }

    public boolean isL2ActiveForLeafClass(Class<?> leafClass) {
        return leafClass != null && hookedL2LeafClasses.contains(leafClass);
    }

    private Object onLeafLayout(XposedInterface.Chain chain) throws Throwable {
        Object receiver = chain.getThisObject();
        if (!(receiver instanceof View) || !hookedL2LeafClasses.contains(receiver.getClass())) {
            return chain.proceed();
        }
        View view = (View) receiver;
        ViewStateStore.ViewState state = stateStore.get(view);
        if (state == null || !state.activeCoverOverride) {
            return chain.proceed();
        }
        int width = (int) chain.getArg(2) - (int) chain.getArg(0);
        int height = (int) chain.getArg(3) - (int) chain.getArg(1);
        if (width <= 0 || height <= 0 || state.applyingLayoutParams
                || FitMath.isConverged(width, height, state.lastTargetW, state.lastTargetH)) {
            return chain.proceed();
        }
        if (view.getParent() instanceof View parent
                && state.yieldsToLayout(width, height, parent.getWidth(), parent.getHeight())) {
            if (DiagLog.isEnabled()) {
                traceHostLayout(view, state, width, height);
                HookDiag.trace("L2_YIELD", view, "reason=HOST_LAYOUT actual=" + width + "x" + height);
            }
            stateStore.clearVideoBinding(view);
            return chain.proceed();
        }
        boolean hostFit = FitMath.isHostInBoundsFit(width, height, state.lastContainerW, state.lastContainerH);
        if (hostFit || !canApplyOverride(view, state)) {
            if (DiagLog.isEnabled()) HookDiag.trace("L2_YIELD", view, "reason=" + (hostFit ? "HOST_FIT" : "INACTIVE")
                    + " actual=" + width + "x" + height);
            return chain.proceed();
        }
        if (DiagLog.isEnabled()) HookDiag.trace("L2_OVERRIDE", view, "actual=" + width + "x" + height
                + " target=" + state.lastTargetW + "x" + state.lastTargetH);
        int left = (state.lastContainerW - state.lastTargetW) / 2;
        int top = (state.lastContainerH - state.lastTargetH) / 2;
        return chain.proceed(new Object[] { left, top, left + state.lastTargetW, top + state.lastTargetH });
    }

    private static void applyTargetToLayoutParams(ViewGroup.LayoutParams lp, FitMath.FitResult target) {
        lp.width = target.width;
        lp.height = target.height;
        if (lp instanceof FrameLayout.LayoutParams) {
            ((FrameLayout.LayoutParams) lp).gravity = android.view.Gravity.CENTER;
        }
    }
}
