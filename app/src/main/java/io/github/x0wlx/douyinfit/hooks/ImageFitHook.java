package io.github.x0wlx.douyinfit.hooks;

import android.graphics.Bitmap;
import android.graphics.drawable.Drawable;
import android.view.View;
import android.widget.ImageView;
import android.widget.ImageView.ScaleType;

import io.github.libxposed.api.XposedInterface;
import io.github.x0wlx.douyinfit.DiagLog;
import io.github.x0wlx.douyinfit.FitLogger;
import io.github.x0wlx.douyinfit.ImageGate.ImageDecision;
import io.github.x0wlx.douyinfit.SceneGate;
import io.github.x0wlx.douyinfit.SceneGate.ImageGateDetail;
import io.github.x0wlx.douyinfit.hooks.HierarchyOwners.Owner;
import io.github.x0wlx.douyinfit.hooks.ImageClassCache.HierarchyAccess;

import java.lang.reflect.Method;
import java.util.Collections;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;

/** Android binding and lifecycle callbacks recheck both scales independently of app method hooks. */
public final class ImageFitHook {
    private static final class ImageState {
        final ScaleOverride standard = new ScaleOverride();
        boolean listenersAttached;
        boolean applying;
    }

    private final XposedInterface xposed;
    private final ImageClassCache classes;
    private final Set<Method> hookedSetters = ConcurrentHashMap.newKeySet();
    private final Map<ImageView, ImageState> states = Collections.synchronizedMap(new WeakHashMap<>());
    private final HierarchyOwners<ImageView> owners = new HierarchyOwners<>();

    private final View.OnLayoutChangeListener layoutListener = (v, l, t, r, b, ol, ot, or, ob) ->
            recheck((ImageView) v);
    private final View.OnAttachStateChangeListener attachListener = new View.OnAttachStateChangeListener() {
        @Override
        public void onViewAttachedToWindow(View view) {
            recheck((ImageView) view);
        }

        @Override
        public void onViewDetachedFromWindow(View view) {
            // Keep the original scale until the new scene is known on reattach.
        }
    };

    public ImageFitHook(XposedInterface xposed) {
        this(xposed, null);
    }

    public ImageFitHook(XposedInterface xposed, ClassLoader hostClassLoader) {
        this.xposed = xposed;
        classes = new ImageClassCache(hostClassLoader, this::hookViewSetter,
                setter -> hookSetter(setter, true));
    }

    public void installHooks() {
        hookViewSetter(ImageView.class);
        hookBinding("setImageDrawable", Drawable.class);
        hookBinding("setImageBitmap", Bitmap.class);
    }

    private void hookViewSetter(Class<?> type) {
        try {
            Method setter = ImageClassCache.scaleSetter(type, ImageView.class, ScaleType.class);
            if (setter != null) hookSetter(setter, false);
        } catch (Throwable t) {
            FitLogger.e("IMAGE_INSPECT_SCALE", t);
        }
    }

    private void hookSetter(Method setter, boolean hierarchy) {
        // Several runtime classes may inherit the very same implementation.
        if (!hookedSetters.add(setter)) return;
        try {
            deoptimize(setter);
            if (hierarchy) {
                xposed.hook(setter).intercept(this::onHierarchyScale);
            } else {
                xposed.hook(setter).intercept(this::onImageScale);
            }
            if (DiagLog.isEnabled()) {
                DiagLog.milestone("HOOK_IMG", "cls=" + DiagLog.shortClass(setter.getDeclaringClass())
                        + " method=" + DiagLog.sanitizeToken(setter.getName()) + " kind=" + (hierarchy ? "fresco" : "std"));
            }
        } catch (Throwable t) {
            FitLogger.e("IMAGE_HOOK_SCALE", t);
        }
    }

    private void deoptimize(Method method) {
        try {
            xposed.deoptimize(method);
        } catch (Throwable t) {
            FitLogger.e("IMAGE_DEOPT", t);
        }
    }

    private void hookBinding(String name, Class<?> parameter) {
        try {
            Method method = ImageView.class.getDeclaredMethod(name, parameter);
            deoptimize(method);
            xposed.hook(method).intercept(chain -> {
                Object result = chain.proceed();
                if (chain.getThisObject() instanceof ImageView view) recheck(view);
                return result;
            });
            if (DiagLog.isEnabled()) DiagLog.milestone("HOOK_IMG", "cls=ImageView method=" + name + " kind=std");
        } catch (Throwable t) {
            if (DiagLog.isEnabled()) FitLogger.e("IMAGE_HOOK_" + name, t);
        }
    }

    private Object onImageScale(XposedInterface.Chain chain) throws Throwable {
        if (!(chain.getThisObject() instanceof ImageView view)) return chain.proceed();
        Object requested = chain.getArg(0);
        // A PhotoView may reveal itself only through super.setScaleType(MATRIX).
        if (view.getClass() != ImageView.class && (requested == ScaleType.MATRIX
                || requested == ScaleType.CENTER_CROP)) {
            classes.view(view.getClass());
        }
        // Other visible values invalidate a correction on the next read. An explicit FIT_CENTER
        // must be distinguished immediately from our own identical write.
        if (requested != ScaleType.CENTER_CROP && requested != ScaleType.FIT_CENTER) {
            return chain.proceed();
        }
        ImageState state = states.get(view);
        if (state != null && state.applying) return chain.proceed();
        if (requested != ScaleType.CENTER_CROP) {
            Object result = chain.proceed();
            if (state != null) state.standard.clear();
            return result;
        }
        return interceptCrop(chain, view, state, null);
    }

    private Object onHierarchyScale(XposedInterface.Chain chain) throws Throwable {
        Object hierarchy = chain.getThisObject();
        Owner<ImageView> owner = owners.get(hierarchy);
        if (owner == null) return chain.proceed();
        ImageView view = owner.get();
        ImageState state = view != null ? states.get(view) : null;
        if (state != null && state.applying) return chain.proceed();
        if (chain.getArg(0) != owner.access.crop || view == null || hierarchyOf(view) != hierarchy) {
            // Explicit host writes supersede our previous correction, including FIT_CENTER.
            Object result = chain.proceed();
            owner.scale.clear();
            return result;
        }
        return interceptCrop(chain, view, state, owner);
    }

    private Object interceptCrop(XposedInterface.Chain chain, ImageView view, ImageState state,
                                 Owner<ImageView> owner) throws Throwable {
        ImageDecision decision;
        ImageGateDetail detail;
        try {
            detail = diagnosticGate(view);
            decision = detail == null ? SceneGate.evaluateImage(view) : detail.decision;
            if (needsListeners(view, decision)) state = listen(view, state);
        } catch (Throwable t) {
            FitLogger.e("IMAGE_EVALUATE_SCALE", t);
            return chain.proceed();
        }
        if (decision != ImageDecision.ALLOW) {
            if (detail != null) HookDiag.image(view, owner != null, detail, false);
            Object result = chain.proceed();
            if (owner != null) owner.scale.clear();
            else if (state != null) state.standard.clear();
            return result;
        }

        ScaleOverride scale = owner == null ? state.standard : owner.scale;
        Object fit = owner == null ? ScaleType.FIT_CENTER : owner.access.fit;
        Object original = chain.getArg(0);
        state.applying = true;
        try {
            Object result = chain.proceed(new Object[] {fit});
            scale.committed(decision, original);
            if (detail != null) HookDiag.image(view, owner != null, detail, true);
            return result;
        } finally {
            state.applying = false;
        }
    }

    private static ImageGateDetail diagnosticGate(ImageView view) {
        if (!DiagLog.isEnabled()) return null;
        try {
            return SceneGate.evaluateImageWithDetail(view);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private Object hierarchyOf(ImageView view) {
        Class<?> type = view.getClass();
        return type == ImageView.class ? null : classes.view(type).get(view);
    }

    private Owner<ImageView> bind(ImageView view, Object hierarchy) {
        if (hierarchy == null) return null;
        HierarchyAccess access = classes.hierarchy(hierarchy.getClass());
        return access == HierarchyAccess.NONE ? null : owners.bind(view, hierarchy, access);
    }

    private static ScaleType readStandard(ImageView view) {
        try {
            return view.getScaleType();
        } catch (Throwable ignored) {
            // Some custom views do not have an initialized scale controller during a bind.
            return null;
        }
    }

    private static boolean writeStandard(ImageView view, ScaleType target, ScaleType previous,
                                         ScaleOverride scale, ImageDecision decision) {
        try {
            view.setScaleType(target);
            scale.committed(decision, previous);
            return true;
        } catch (Throwable t) {
            FitLogger.e("IMAGE_APPLY_SCALE", t);
            return false;
        }
    }

    private void recheck(ImageView view) {
        try {
            ImageState state = states.get(view);
            if (state != null && state.applying) return;

            Object hierarchy = hierarchyOf(view);
            Owner<ImageView> owner = bind(view, hierarchy);
            Object actual = owner == null ? null : owner.access.read(hierarchy);
            ScaleType standard = readStandard(view);
            // Ordinary non-crop views need neither state/listeners nor an ancestor walk.
            if (standard != ScaleType.CENTER_CROP && (state == null || !state.standard.active())
                    && (owner == null || (actual != owner.access.crop && !owner.scale.active()))) return;

            ImageGateDetail detail = diagnosticGate(view);
            ImageDecision decision = detail == null ? SceneGate.evaluateImage(view) : detail.decision;
            if (detail != null && decision != ImageDecision.ALLOW) {
                if (standard == ScaleType.CENTER_CROP) HookDiag.image(view, false, detail, false);
                if (owner != null && actual == owner.access.crop) HookDiag.image(view, true, detail, false);
            }
            if (needsListeners(view, decision)) state = listen(view, state);
            if (state == null) {
                // A previously corrected hierarchy may now belong to a denied, untracked view.
                if (owner == null || !owner.scale.active()) return;
                state = getOrCreate(view);
            }
            state.applying = true;
            try {
                Object target = state.standard.target(decision, standard, ScaleType.CENTER_CROP,
                        ScaleType.FIT_CENTER);
                if (target != null) {
                    boolean written = writeStandard(view, (ScaleType) target, standard, state.standard, decision);
                    if (written && detail != null) HookDiag.image(view, false, detail, true);
                    // A custom setter may rebind the hierarchy while nested callbacks are guarded.
                    Object current = hierarchyOf(view);
                    if (current != hierarchy) {
                        hierarchy = current;
                        owner = bind(view, hierarchy);
                    }
                    if (owner != null) actual = owner.access.read(hierarchy);
                }
                if (owner != null && owner.access.reconcile(hierarchy, actual, owner.scale, decision) && detail != null) {
                    HookDiag.image(view, true, detail, true);
                }
            } finally {
                state.applying = false;
            }
        } catch (Throwable t) {
            // Module-side inspection of optional plugin views must not fail an Android bind/layout.
            FitLogger.e("IMAGE_RECHECK", t);
        }
    }

    private static boolean needsListeners(ImageView view, ImageDecision decision) {
        return decision != ImageDecision.DENY || !view.isAttachedToWindow()
                || view.getWidth() <= 0 || view.getHeight() <= 0;
    }

    private ImageState listen(ImageView view, ImageState state) {
        if (state == null) state = getOrCreate(view);
        if (!state.listenersAttached) {
            state.listenersAttached = true;
            view.addOnLayoutChangeListener(layoutListener);
            view.addOnAttachStateChangeListener(attachListener);
        }
        return state;
    }

    private ImageState getOrCreate(ImageView view) {
        synchronized (states) {
            return states.computeIfAbsent(view, ignored -> new ImageState());
        }
    }
}
