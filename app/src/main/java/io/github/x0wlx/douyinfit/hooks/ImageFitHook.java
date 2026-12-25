package io.github.x0wlx.douyinfit.hooks;

import android.graphics.Bitmap;
import android.graphics.drawable.Drawable;
import android.view.View;
import android.widget.ImageView;

import io.github.libxposed.api.XposedInterface;
import io.github.x0wlx.douyinfit.FitLogger;
import io.github.x0wlx.douyinfit.ImageGate;
import io.github.x0wlx.douyinfit.SceneGate;

import java.lang.reflect.Method;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * Image full-display hook (v1.1):
 * - Primary entry: ImageView.setScaleType(ScaleType), covering ImageView, Fresco
 *   SimpleDraweeView, and PhotoView subclasses without hardcoding obfuscated names.
 * - Auxiliary entries: ImageView.setImageDrawable / setImageBitmap for post-bind
 *   re-check on already-tracked views.
 * - Handles pre-layout views (0x0) via deferred OnLayoutChangeListener /
 *   OnAttachStateChangeListener so carousel images are corrected once laid out.
 */
public final class ImageFitHook {

    private static final class ImageState {
        ImageView.ScaleType originalScaleType;
        ImageGate.ImageDecision lastDecision = ImageGate.ImageDecision.DEFER;
        boolean listenerAttached = false;
        boolean applying = false;
    }

    private final XposedInterface xposed;
    private final Map<ImageView, ImageState> states =
            Collections.synchronizedMap(new WeakHashMap<>());

    public ImageFitHook(XposedInterface xposed) {
        this.xposed = xposed;
    }

    public void installHooks() {
        hookSetScaleType();
        hookSetImageDrawable();
        hookSetImageBitmap();
    }

    private void hookSetScaleType() {
        try {
            Method setScaleType = ImageView.class.getDeclaredMethod(
                    "setScaleType", ImageView.ScaleType.class);
            xposed.deoptimize(setScaleType);
            xposed.hook(setScaleType).intercept(chain -> {
                Object thisObj = chain.getThisObject();
                List<Object> args = chain.getArgs();
                if (!(thisObj instanceof ImageView) || args == null || args.isEmpty()) {
                    return chain.proceed();
                }

                // Hot-path cheap exit: only intervene on CENTER_CROP.
                Object arg0 = args.get(0);
                if (arg0 != ImageView.ScaleType.CENTER_CROP) {
                    return chain.proceed();
                }

                ImageView iv = (ImageView) thisObj;
                ImageState state = getOrCreate(iv);
                if (state.applying) {
                    return chain.proceed();
                }
                if (state.originalScaleType == null) {
                    state.originalScaleType = ImageView.ScaleType.CENTER_CROP;
                }

                ImageGate.ImageDecision decision = SceneGate.evaluateImage(iv);
                state.lastDecision = decision;

                if (decision == ImageGate.ImageDecision.ALLOW) {
                    ensureRecheckListeners(iv, state);
                    FitLogger.d("ImageFit setScaleType CENTER_CROP -> FIT_CENTER: "
                            + iv.getClass().getSimpleName());
                    return chain.proceed(new Object[] { ImageView.ScaleType.FIT_CENTER });
                }

                if (decision == ImageGate.ImageDecision.DEFER) {
                    ensureRecheckListeners(iv, state);
                }

                return chain.proceed();
            });
            FitLogger.d("ImageFit hooked ImageView.setScaleType");
        } catch (Throwable t) {
            FitLogger.e("Failed to hook ImageView.setScaleType", t);
        }
    }

    private void hookSetImageDrawable() {
        try {
            Method m = ImageView.class.getDeclaredMethod("setImageDrawable", Drawable.class);
            xposed.deoptimize(m);
            xposed.hook(m).intercept(chain -> {
                Object result = chain.proceed();
                Object thisObj = chain.getThisObject();
                if (thisObj instanceof ImageView) {
                    recheckTracked((ImageView) thisObj);
                }
                return result;
            });
            FitLogger.d("ImageFit hooked ImageView.setImageDrawable");
        } catch (Throwable t) {
            FitLogger.e("Failed to hook ImageView.setImageDrawable", t);
        }
    }

    private void hookSetImageBitmap() {
        try {
            Method m = ImageView.class.getDeclaredMethod("setImageBitmap", Bitmap.class);
            xposed.deoptimize(m);
            xposed.hook(m).intercept(chain -> {
                Object result = chain.proceed();
                Object thisObj = chain.getThisObject();
                if (thisObj instanceof ImageView) {
                    recheckTracked((ImageView) thisObj);
                }
                return result;
            });
            FitLogger.d("ImageFit hooked ImageView.setImageBitmap");
        } catch (Throwable t) {
            FitLogger.e("Failed to hook ImageView.setImageBitmap", t);
        }
    }

    private void recheckTracked(ImageView iv) {
        ImageState state = states.get(iv);
        if (state == null || state.applying) {
            return;
        }
        if (iv.getScaleType() != ImageView.ScaleType.CENTER_CROP) {
            return;
        }
        applyIfAllowed(iv, state);
    }

    private void ensureRecheckListeners(ImageView iv, ImageState state) {
        if (state.listenerAttached) {
            return;
        }
        state.listenerAttached = true;

        iv.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (r - l <= 0 || b - t <= 0) {
                return;
            }
            if (!(v instanceof ImageView)) {
                return;
            }
            ImageView target = (ImageView) v;
            if (target.getScaleType() != ImageView.ScaleType.CENTER_CROP) {
                return;
            }
            applyIfAllowed(target, state);
        });

        iv.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(View v) {
                if (v instanceof ImageView) {
                    ImageView target = (ImageView) v;
                    if (target.getScaleType() == ImageView.ScaleType.CENTER_CROP) {
                        applyIfAllowed(target, state);
                    }
                }
            }

            @Override
            public void onViewDetachedFromWindow(View v) {
                // No-op; WeakHashMap releases state when view is GC'd.
            }
        });
    }

    private void applyIfAllowed(ImageView iv, ImageState state) {
        if (state.applying) {
            return;
        }
        ImageGate.ImageDecision decision = SceneGate.evaluateImage(iv);
        state.lastDecision = decision;
        if (decision != ImageGate.ImageDecision.ALLOW) {
            return;
        }
        state.applying = true;
        try {
            if (iv.getScaleType() == ImageView.ScaleType.CENTER_CROP) {
                iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
                FitLogger.d("ImageFit deferred -> FIT_CENTER: "
                        + iv.getClass().getSimpleName()
                        + " (" + iv.getWidth() + "x" + iv.getHeight() + ")");
            }
        } finally {
            state.applying = false;
        }
    }

    private ImageState getOrCreate(ImageView iv) {
        synchronized (states) {
            ImageState state = states.get(iv);
            if (state == null) {
                state = new ImageState();
                states.put(iv, state);
            }
            return state;
        }
    }
}
