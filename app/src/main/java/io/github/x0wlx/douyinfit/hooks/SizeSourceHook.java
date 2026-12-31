package io.github.x0wlx.douyinfit.hooks;

import android.os.SystemClock;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;

import io.github.libxposed.api.XposedInterface;
import io.github.x0wlx.douyinfit.DiagLog;
import io.github.x0wlx.douyinfit.FitLogger;
import io.github.x0wlx.douyinfit.FitMath;
import io.github.x0wlx.douyinfit.SceneGate;
import io.github.x0wlx.douyinfit.VideoBinding;
import io.github.x0wlx.douyinfit.ViewStateStore;
import io.github.x0wlx.douyinfit.healing.FingerprintCache;
import io.github.x0wlx.douyinfit.healing.RuntimeWatchdog;
import io.github.x0wlx.douyinfit.healing.StructureMatcher;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * Three-tier video size acquisition (S1 / S2 / S3):
 * - S1: Geometric self-inference from host oversized Cover LayoutParams.
 * - S2: Unobfuscated onVideoSizeChanged method family + field-type topology binding.
 * - S3: Player controller structural fallback via StructureMatcher.
 */
public final class SizeSourceHook {

    private static final Object AMBIGUOUS_OWNER = new Object();
    private static final String ENGINE_CLASS = "com.ss.ttvideoengine.TTVideoEngine";
    private final XposedInterface xposed;
    private final ViewStateStore stateStore;
    private final RuntimeWatchdog watchdog;
    private final FingerprintCache cache;
    private final ClassLoader hostClassLoader;
    private final EngineBindingStore<View> engines;
    private volatile Class<?> engineType;
    private final Set<Class<?>> probedCallbackClasses = Collections.newSetFromMap(new ConcurrentHashMap<>());
    private final VideoBinding.GlobalHint latestGlobalSpec = new VideoBinding.GlobalHint();
    private Consumer<View> boundSizeListener;

    void setBoundSizeListener(Consumer<View> listener) {
        boundSizeListener = listener;
    }

    public SizeSourceHook(
            XposedInterface xposed,
            ViewStateStore stateStore,
            RuntimeWatchdog watchdog,
            FingerprintCache cache) {
        this(xposed, stateStore, watchdog, cache, null);
    }

    public SizeSourceHook(XposedInterface xposed, ViewStateStore stateStore, RuntimeWatchdog watchdog,
                          FingerprintCache cache, ClassLoader hostClassLoader) {
        this.xposed = xposed;
        this.stateStore = stateStore;
        this.watchdog = watchdog;
        this.cache = cache;
        this.hostClassLoader = hostClassLoader;
        engines = new EngineBindingStore<>(view -> {
            ViewStateStore.ViewState state = stateStore.get(view);
            if (state != null) state.releaseEngine();
        });
    }

    public synchronized void installEngineHooks() {
        if (hostClassLoader == null || engineType != null) return;
        Set<Method> methods = new LinkedHashSet<>();
        try {
            Class<?> type = Class.forName(ENGINE_CLASS, false, hostClassLoader);
            Collections.addAll(methods, type.getDeclaredMethods());
            Collections.addAll(methods, type.getMethods());
            engineType = type;
        } catch (ClassNotFoundException | LinkageError | SecurityException ignored) {
            return;
        }
        for (Method method : methods) {
            StructureMatcher.EngineMethod kind = StructureMatcher.engineMethod(method);
            if (kind == null) continue;
            try {
                Class<?>[] parameters = method.getParameterTypes();
                deoptimize(method);
                xposed.hook(method).intercept(chain -> {
                    if (!engineType.isInstance(chain.getThisObject())) return chain.proceed();
                    if (kind == StructureMatcher.EngineMethod.CALLBACK) {
                        try {
                            for (int index = 0; index < parameters.length; index++) {
                                Object callback = chain.getArg(index);
                                if (callback == null || parameters[index].isPrimitive()) continue;
                                for (Class<?> type = callback.getClass(); type != null && type != Object.class;
                                     type = type.getSuperclass()) {
                                    tryHookVideoSizeCallbackClass(type);
                                }
                            }
                        } catch (Throwable error) {
                            FitLogger.e("ENGINE_CALLBACK", error);
                        }
                    }
                    Object result = chain.proceed();
                    if (kind == StructureMatcher.EngineMethod.OUTPUT) {
                        try {
                            bindOutput(chain.getThisObject(), chain.getArgs(), parameters);
                        } catch (Throwable error) {
                            FitLogger.e("ENGINE_OUTPUT", error);
                        }
                    }
                    return result;
                });
                if (DiagLog.isEnabled()) {
                    DiagLog.milestone("HOOK_ENGINE", "cls=" + DiagLog.shortClass(engineType)
                            + " method=" + method.getName() + " hook=" + kind.name());
                }
            } catch (Throwable error) {
                FitLogger.e("ENGINE_HOOK", error);
            }
        }
    }

    private void deoptimize(Method method) {
        try {
            xposed.deoptimize(method);
        } catch (Throwable ignored) {
        }
    }

    private void bindOutput(Object engine, List<Object> args, Class<?>[] parameters) {
        if (engine == null) return;
        View view = null;
        Object token = null;
        boolean clear = false;
        for (int index = 0; index < args.size(); index++) {
            Object value = args.get(index);
            if (value instanceof View candidate && SceneGate.isRenderView(candidate)) {
                view = candidate;
                break;
            }
            if (value instanceof Surface || value instanceof SurfaceHolder) token = value;
            if (value == null && (Surface.class.isAssignableFrom(parameters[index])
                    || SurfaceHolder.class.isAssignableFrom(parameters[index])
                    || View.class.isAssignableFrom(parameters[index]))) clear = true;
        }
        if (view == null && token == null && !clear) return;
        synchronized (stateStore) {
            if (view != null) engines.bindView(engine, view);
            else view = engines.bindSurface(engine, token);
        }
        if (view != null) {
            applyEngineBinding(engine, view);
        } else if (DiagLog.isEnabled()) {
            HookDiag.trace("ENGINE_BIND", null, token == null ? "state=RELEASE" : "state=WAIT_VIEW");
        }
    }

    boolean observesEngineOutputs() {
        return engineType != null;
    }

    void registerSurfaces(View view, SurfaceHolder holder, Surface surface) {
        Object engine;
        synchronized (stateStore) {
            engine = engines.register(view, holder, surface);
        }
        if (engine != null) applyEngineBinding(engine, view);
    }

    void detachRenderView(View view) {
        synchronized (stateStore) {
            engines.detach(view);
            stateStore.clearVideoBinding(view);
        }
    }

    private void applyEngineBinding(Object engine, View view) {
        EngineBindingStore.Sample sample;
        ViewStateStore.ViewState state;
        FitMath.VideoSpec previous;
        long generation;
        synchronized (stateStore) {
            if (engines.viewFor(engine) != view) return;
            sample = engines.latest(engine);
            state = stateStore.getOrCreate(view);
            if (VideoBinding.S2_GLOBAL.equals(state.sizeSource)) state.releaseEngine();
            previous = state.videoSpec;
            generation = state.bindingGeneration;
        }
        long receivedMs = sample == null ? SystemClock.elapsedRealtime() : sample.receivedMs;
        FitMath.VideoSpec spec = EngineBindingStore.bindingSize(engine, sample);
        if (DiagLog.isEnabled()) {
            String fields = spec == null ? "state=WAIT_SIZE" : "state=" + (sample == null ? "PROBE" : "CACHED")
                    + " spec=" + spec.width + "x" + spec.height;
            HookDiag.trace("ENGINE_BIND", view, fields + " gen=" + generation);
        }
        if (spec == null) return;
        boolean changed;
        synchronized (stateStore) {
            if (engines.viewFor(engine) != view || engines.latest(engine) != sample || stateStore.get(view) != state
                    || !state.acceptsBoundCallback(generation, previous, receivedMs)) return;
            changed = state.commitBoundSize(spec, receivedMs);
        }
        watchdog.recordSizeObservation(true);
        if (changed) postBoundSize(view, state, generation, spec);
    }

    /**
     * S1: Attempts to infer video aspect ratio from host Cover-mode LayoutParams.
     */
    public FitMath.VideoSpec tryS1InferFromLayoutParams(
            View view,
            ViewGroup.LayoutParams lp,
            int containerW,
            int containerH) {
        if (view == null || lp == null || lp.width <= 0 || lp.height <= 0) {
            return null;
        }
        FitMath.VideoSpec inferred = FitMath.inferFromHostCoverLayoutParams(
                lp.width, lp.height, containerW, containerH);
        if (inferred != null) {
            synchronized (stateStore) {
                stateStore.updateVideoSpec(view, inferred, "S1");
                stateStore.get(view).clearPending();
            }
            recordS1Hit();
            if (DiagLog.isEnabled()) {
                HookDiag.trace("S1_HIT", view, "lp=" + lp.width + "x" + lp.height
                        + " cont=" + containerW + "x" + containerH + " spec=" + inferred.width + "x" + inferred.height);
            }
        }
        return inferred;
    }

    public void cachePendingS1IfCover(View view, ViewGroup.LayoutParams lp, int containerW, int containerH) {
        if (view == null || lp == null || lp.width <= 0 || lp.height <= 0) {
            return;
        }
        FitMath.VideoSpec candidate = containerW > 0 && containerH > 0
                ? FitMath.inferFromHostCoverLayoutParams(lp.width, lp.height, containerW, containerH)
                : new FitMath.VideoSpec(lp.width, lp.height);
        synchronized (stateStore) {
            ViewStateStore.ViewState state = stateStore.get(view);
            if (state != null && state.ownsTarget(lp.width, lp.height)) {
                return;
            }
            if (candidate != null) {
                stateStore.updatePendingS1Spec(view, candidate);
            } else if (state != null) {
                state.clearPending();
            }
        }
        if (DiagLog.isEnabled() && candidate != null && candidate.isValid()) {
            HookDiag.trace("S1_PENDING", view, "state=WRITE lp=" + lp.width + "x" + lp.height
                    + " cont=" + containerW + "x" + containerH);
        }
    }

    private void recordS1Hit() {
        if (watchdog.recordS1Hit()) {
            if (DiagLog.isEnabled()) DiagLog.milestone("WATCHDOG", "source=S1_COVER_LP reason=RECOVERY");
            if (cache != null) cache.setPreferredSource(RuntimeWatchdog.SizeSource.S1_COVER_LP.name());
        }
    }

    /**
     * S2: Dynamically hooks unobfuscated onVideoSizeChanged methods on a candidate class
     * (only probed once per class on cold start or new view mount).
     */
    public void tryHookVideoSizeCallbackClass(Class<?> candidateClass) {
        if (candidateClass == null || !probedCallbackClasses.add(candidateClass)) {
            return;
        }
        List<Method> methods;
        try {
            methods = StructureMatcher.findVideoSizeChangedMethods(candidateClass);
        } catch (LinkageError | SecurityException error) {
            probedCallbackClasses.remove(candidateClass);
            FitLogger.e("S2_DISCOVER", error);
            return;
        }
        if (methods.isEmpty()) {
            return;
        }
        Field[] viewFields = findViewFields(candidateClass);
        for (Method m : methods) {
            try {
                deoptimize(m);
                xposed.hook(m).intercept(chain -> onVideoSizeChanged(chain, viewFields));
                if (DiagLog.isEnabled()) {
                    DiagLog.milestone("HOOK_S2", "cls=" + DiagLog.shortClass(candidateClass)
                            + " method=" + DiagLog.sanitizeToken(m.getName()));
                }
            } catch (Throwable t) {
                FitLogger.e("S2_HOOK", t);
            }
        }
    }

    private Object onVideoSizeChanged(XposedInterface.Chain chain, Field[] viewFields) throws Throwable {
        long receivedMs = SystemClock.elapsedRealtime();
        FitMath.VideoSpec spec;
        Object engine;
        View mapped;
        Object owner;
        View boundView;
        ViewStateStore.ViewState binding;
        long generation;
        FitMath.VideoSpec previousSpec;
        try {
            Object[] args = chain.getArgs().toArray();
            spec = StructureMatcher.extractVideoSpecFromArgs(args);
            engine = StructureMatcher.videoSizeOwner(args);
            synchronized (stateStore) {
                if (engine != null && !engines.record(engine, spec, receivedMs)) spec = null;
                mapped = engines.viewFor(engine);
            }
            owner = mapped != null ? mapped : findRenderView(chain.getThisObject(), viewFields);
            boundView = owner instanceof View ? (View) owner : null;
            synchronized (stateStore) {
                binding = stateStore.getOrCreate(boundView);
                generation = binding != null ? binding.bindingGeneration : 0L;
                previousSpec = binding != null ? binding.videoSpec : null;
            }
        } catch (Throwable error) {
            FitLogger.e("S2_BINDING_LOOKUP", error);
            return chain.proceed();
        }

        Object result = chain.proceed();
        if (spec == null) return result;
        if (owner == AMBIGUOUS_OWNER) {
            if (DiagLog.isEnabled()) HookDiag.trace("S2_AMBIGUOUS", null, "reason=MULTIPLE_VIEWS");
            return result;
        }
        try {
            Object currentOwner = mapped != null ? mapped : findRenderView(chain.getThisObject(), viewFields);
            if (currentOwner != boundView) {
                if (DiagLog.isEnabled()) {
                    HookDiag.trace(currentOwner == AMBIGUOUS_OWNER ? "S2_AMBIGUOUS" : "S2_STALE_REJECT", boundView,
                            "reason=OWNER_CHANGED gen=" + generation + " spec=" + spec.width + "x" + spec.height);
                }
                return result;
            }
            boolean changed = false;
            boolean offered = false;
            synchronized (stateStore) {
                boolean recognized = engine != null && ((engineType != null && engineType.isInstance(engine))
                        || ENGINE_CLASS.equals(engine.getClass().getName()));
                EngineBindingStore.Route route = engines.route(engine, recognized, mapped, boundView, spec);
                if (route == EngineBindingStore.Route.STALE || route == EngineBindingStore.Route.PENDING) {
                    if (DiagLog.isEnabled()) {
                        HookDiag.trace(route == EngineBindingStore.Route.STALE ? "S2_STALE_REJECT" : "ENGINE_PENDING",
                                boundView, "reason=ENGINE_BINDING spec=" + spec.width + "x" + spec.height);
                    }
                    return result;
                }
                if (route == EngineBindingStore.Route.BOUND) {
                    if (stateStore.get(boundView) != binding
                            || !binding.acceptsBoundCallback(generation, previousSpec, receivedMs)) {
                        if (DiagLog.isEnabled()) {
                            HookDiag.trace("S2_STALE_REJECT", boundView, "reason=BINDING_CHANGED gen=" + generation
                                    + " spec=" + spec.width + "x" + spec.height);
                        }
                        return result;
                    }
                    changed = binding.commitBoundSize(spec, receivedMs);
                } else {
                    // A callback with a known owner must never become another view's fallback.
                    offered = latestGlobalSpec.offer(spec, receivedMs);
                }
            }
            watchdog.recordSizeObservation(true);
            if (DiagLog.isEnabled()) {
                String size = "spec=" + spec.width + "x" + spec.height;
                if (binding != null) {
                    HookDiag.trace("S2_BOUND", boundView, size + " changed=" + changed + " gen=" + generation);
                } else if (offered) {
                    HookDiag.trace("S2_GLOBAL_OFFER", null, size + " reason=UNBOUND");
                } else {
                    HookDiag.trace("S2_STALE_REJECT", null, size + " reason=OLDER_GLOBAL");
                }
            }
            if (changed) postBoundSize(boundView, binding, generation, spec);
        } catch (Throwable error) {
            FitLogger.e("S2_CALLBACK", error);
        }
        return result;
    }

    private void postBoundSize(View view, VideoBinding binding, long generation, FitMath.VideoSpec spec) {
        if (boundSizeListener == null) return;
        view.post(() -> {
            try {
                if (binding.isCurrentCallback(generation, spec) && view.isAttachedToWindow()
                        && stateStore.get(view) == binding) {
                    boundSizeListener.accept(view);
                } else if (DiagLog.isEnabled()) {
                    HookDiag.trace("S2_STALE_REJECT", view, "reason=POST_RECHECK gen=" + generation);
                }
            } catch (Throwable error) {
                FitLogger.e("S2_LAYOUT_RECHECK", error);
            }
        });
    }

    private static Field[] findViewFields(Class<?> callbackClass) {
        List<Field> fields = new ArrayList<>();
        Class<?> type = callbackClass;
        for (int depth = 0; depth < 3 && type != null && type != View.class && type != ViewGroup.class; depth++) {
            try {
                for (Field field : type.getDeclaredFields()) {
                    if (!Modifier.isStatic(field.getModifiers()) && View.class.isAssignableFrom(field.getType())) {
                        field.setAccessible(true);
                        fields.add(field);
                    }
                }
            } catch (LinkageError | SecurityException ignored) {
            }
            type = type.getSuperclass();
        }
        return fields.toArray(new Field[0]);
    }

    private static Object findRenderView(Object callback, Field[] fields) {
        if (callback == null) {
            return null;
        }
        if (callback instanceof View && SceneGate.isRenderView((View) callback)) {
            return (View) callback;
        }
        View renderView = null;
        for (Field field : fields) {
            try {
                View candidate = (View) field.get(callback);
                if (SceneGate.isRenderView(candidate)) {
                    if (renderView != null && renderView != candidate) {
                        return AMBIGUOUS_OWNER;
                    }
                    renderView = candidate;
                }
            } catch (IllegalAccessException | IllegalArgumentException ignored) {
            }
        }
        return renderView;
    }

    public FitMath.VideoSpec resolveVideoSpec(View view, ViewGroup.LayoutParams incomingLp, int containerW, int containerH) {
        if (view == null) {
            return null;
        }
        if (containerW <= 0 || containerH <= 0) {
            cachePendingS1IfCover(view, incomingLp, containerW, containerH);
            return null;
        }
        ViewStateStore.ViewState state = stateStore.get(view);
        boolean ownTarget = incomingLp != null && state != null
                && state.ownsTarget(incomingLp.width, incomingLp.height);
        if (incomingLp != null && (state == null
                ? FitMath.isHostInBoundsFit(incomingLp.width, incomingLp.height, containerW, containerH)
                : state.shouldYieldToHost(incomingLp.width, incomingLp.height, containerW, containerH, false))) {
            stateStore.clearVideoBinding(view);
            return null;
        }

        // After rotation our old fitted LP can itself look oversized. It is never fresh S1 evidence.
        FitMath.VideoSpec s1 = ownTarget ? null
                : tryS1InferFromLayoutParams(view, incomingLp, containerW, containerH);
        if (s1 != null) {
            return s1;
        }

        long generation;
        FitMath.VideoSpec pending;
        synchronized (stateStore) {
            if (state == null) state = stateStore.get(view);
            pending = null;
            if (state != null && state.pendingS1Spec != null) {
                long nowMs = SystemClock.elapsedRealtime();
                long timestamp = state.pendingS1TimestampMs;
                FitMath.VideoSpec candidate = state.pendingS1Spec;
                pending = state.takePending(containerW, containerH, nowMs);
                if (DiagLog.isEnabled()) {
                    String status = pending != null ? "HIT"
                            : VideoBinding.isFresh(timestamp, nowMs, VideoBinding.PENDING_S1_TTL_MS) ? "NOT_COVER" : "EXPIRE";
                    HookDiag.trace("S1_PENDING", view, "state=" + status + " lp=" + candidate.width + "x" + candidate.height
                            + " cont=" + containerW + "x" + containerH);
                }
            }
            if (pending != null) {
                stateStore.updateVideoSpec(view, pending, "S1");
            } else {
                FitMath.VideoSpec cached = resolveCachedSpec(view, state);
                if (cached != null) {
                    return cached;
                }
            }
            generation = state != null ? state.bindingGeneration : 0L;
        }
        if (pending != null) {
            recordS1Hit();
            return pending;
        }

        if (watchdog.getActiveSource() == RuntimeWatchdog.SizeSource.S3_CONTROLLER_STRUCT) {
            Object engine;
            synchronized (stateStore) {
                engine = engines.engineFor(view);
            }
            FitMath.VideoSpec s3 = tryS3ProbeController(view, engine);
            synchronized (stateStore) {
                if (engines.engineFor(view) != engine || stateStore.get(view) != state
                        || (state != null && state.bindingGeneration != generation)) {
                    return null;
                }
                FitMath.VideoSpec newer = resolveCachedSpec(view, state);
                if (newer != null) {
                    return newer;
                }
                if (s3 != null) {
                    stateStore.updateVideoSpec(view, s3, "S3");
                }
            }
            if (s3 != null) {
                watchdog.recordSizeObservation(true);
                if (DiagLog.isEnabled()) HookDiag.trace("S3_HIT", view, "spec=" + s3.width + "x" + s3.height);
                return s3;
            }
        }

        if (watchdog.recordSizeObservation(false)) {
            RuntimeWatchdog.SizeSource next = watchdog.getActiveSource();
            if (DiagLog.isEnabled()) DiagLog.milestone("WATCHDOG", "source=" + next.name() + " reason=ZERO_HITS");
            if (cache != null) {
                cache.setPreferredSource(next.name());
            }
        }
        return null;
    }

    // Called under the store lock. A copied global hint keeps its original timestamp.
    private FitMath.VideoSpec resolveCachedSpec(View view, ViewStateStore.ViewState state) {
        if (state != null && state.videoSpec != null) {
            if (!VideoBinding.S2_GLOBAL.equals(state.sizeSource)) return state.videoSpec;
            if (!state.expireGlobal(SystemClock.elapsedRealtime())) return state.videoSpec;
            if (DiagLog.isEnabled()) HookDiag.trace("S2_GLOBAL_EXPIRE", view, "state=BOUND gen=" + state.bindingGeneration);
            return null;
        }
        if (latestGlobalSpec.isEmpty() || engines.engineFor(view) != null) return null;
        if (state == null) state = stateStore.getOrCreate(view);
        FitMath.VideoSpec claimed = latestGlobalSpec.claim(state, SystemClock.elapsedRealtime());
        if (claimed != null) {
            watchdog.recordSizeObservation(true);
            if (DiagLog.isEnabled()) {
                HookDiag.trace("S2_GLOBAL_CLAIM", view, "spec=" + claimed.width + "x" + claimed.height
                        + " gen=" + state.bindingGeneration);
            }
        } else if (DiagLog.isEnabled()) {
            if (latestGlobalSpec.isEmpty()) {
                HookDiag.trace("S2_GLOBAL_EXPIRE", view, "state=UNBOUND");
            } else {
                HookDiag.trace("S2_STALE_REJECT", view, "reason=BEFORE_REBIND gen=" + state.bindingGeneration);
            }
        }
        return claimed;
    }

    private FitMath.VideoSpec tryS3ProbeController(View view, Object engine) {
        FitMath.VideoSpec spec = StructureMatcher.probeControllerVideoSize(engine);
        if (spec != null) return spec;
        // Probe view itself, its tag, and immediate parent
        spec = StructureMatcher.probeControllerVideoSize(view);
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
