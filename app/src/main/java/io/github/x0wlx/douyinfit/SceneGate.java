package io.github.x0wlx.douyinfit;

import android.content.Context;
import android.content.res.Resources;
import android.util.DisplayMetrics;
import android.view.SurfaceView;
import android.view.TextureView;
import android.view.View;
import android.view.ViewParent;

import java.util.Locale;

/**
 * Five-dimensional scene gate that isolates live rooms, comment GIFs/videos,
 * dual-column search feeds, camera/record pages, and non-visible views.
 */
public final class SceneGate {

    private static final int MIN_CONTAINER_PX = 240;
    private static final float MIN_WIDTH_SCREEN_RATIO = 0.72f;
    private static final float MIN_AREA_SCREEN_RATIO = 0.20f;
    private static final int MAX_ANCESTOR_DEPTH = 10;

    private static final String[] BLOCKED_KEYWORDS = new String[] {
            "live", "living", "room", "webcast",
            "comment", "danmaku", "gif",
            "camera", "record", "shoot", "publish", "edit", "studio",
            "stagger", "grid", "waterfall", "double_column", "dual"
    };

    private SceneGate() {}

    public static boolean isRenderView(View view) {
        return view instanceof SurfaceView || view instanceof TextureView;
    }

    /**
     * Evaluates all 5 dimensions to decide whether the view should be managed by DouyinFit.
     */
    public static boolean shouldApply(View view, int containerW, int containerH) {
        if (view == null || !isRenderView(view)) {
            return false;
        }

        // Dimension 1: Lifecycle & visibility
        if (!view.isAttachedToWindow() || view.getVisibility() != View.VISIBLE) {
            return false;
        }

        // Dimension 2: Container minimum size & area ratio (filters comment GIFs / thumbnails)
        if (containerW < MIN_CONTAINER_PX || containerH < MIN_CONTAINER_PX) {
            return false;
        }
        Context ctx = view.getContext();
        DisplayMetrics dm = ctx != null && ctx.getResources() != null
                ? ctx.getResources().getDisplayMetrics() : null;
        if (dm != null && dm.widthPixels > 0 && dm.heightPixels > 0) {
            // Dimension 3: Container width vs screen width (filters dual-column search/waterfall)
            float widthRatio = (float) containerW / (float) dm.widthPixels;
            if (widthRatio < MIN_WIDTH_SCREEN_RATIO) {
                return false;
            }
            float areaRatio = ((float) containerW * (float) containerH)
                    / ((float) dm.widthPixels * (float) dm.heightPixels);
            if (areaRatio < MIN_AREA_SCREEN_RATIO) {
                return false;
            }
        }

        // Dimension 4: Activity / Context class name check (filters camera/live/editor pages)
        if (ctx != null && containsBlockedKeyword(ctx.getClass().getName())) {
            return false;
        }

        // Dimension 5: View hierarchy ancestor class & resource id check
        if (hasBlockedAncestor(view)) {
            return false;
        }

        return true;
    }

    private static boolean hasBlockedAncestor(View view) {
        ViewParent parent = view.getParent();
        int depth = 0;
        Resources res = view.getResources();
        while (parent instanceof View && depth < MAX_ANCESTOR_DEPTH) {
            View pv = (View) parent;
            if (containsBlockedKeyword(pv.getClass().getName())) {
                return true;
            }
            int id = pv.getId();
            if (id != View.NO_ID && res != null) {
                try {
                    String entryName = res.getResourceEntryName(id);
                    if (containsBlockedKeyword(entryName)) {
                        return true;
                    }
                } catch (Throwable ignored) {
                }
            }
            parent = pv.getParent();
            depth++;
        }
        return false;
    }

    static boolean containsBlockedKeyword(String text) {
        if (text == null || text.isEmpty()) {
            return false;
        }
        String lower = text.toLowerCase(Locale.US);
        for (String kw : BLOCKED_KEYWORDS) {
            if (lower.contains(kw)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Evaluates whether an ImageView (including Fresco SimpleDraweeView / PhotoView subclasses)
     * belongs to a fullscreen Feed image post / carousel and should avoid CENTER_CROP.
     * Handles pre-layout views (width/height == 0) by consulting LayoutParams/parent or returning DEFER.
     */
    public static ImageGate.ImageDecision evaluateImage(View view) {
        if (view == null) {
            return ImageGate.ImageDecision.DENY;
        }
        if (view.getVisibility() == View.GONE) {
            return ImageGate.ImageDecision.DEFER;
        }

        Context ctx = view.getContext();
        boolean blockedContext = ctx != null && containsBlockedKeyword(ctx.getClass().getName());
        if (blockedContext) {
            return ImageGate.ImageDecision.DENY;
        }

        String viewClassName = view.getClass().getName();
        boolean avatarHint = ImageGate.containsAvatarKeyword(viewClassName);
        if (!avatarHint && view.getId() != View.NO_ID) {
            try {
                Resources res = view.getResources();
                if (res != null) {
                    String entry = res.getResourceEntryName(view.getId());
                    if (containsBlockedKeyword(entry) || ImageGate.containsAvatarKeyword(entry)) {
                        return ImageGate.ImageDecision.DENY;
                    }
                }
            } catch (Throwable ignored) {
            }
        }

        DisplayMetrics dm = ctx != null && ctx.getResources() != null
                ? ctx.getResources().getDisplayMetrics() : null;
        int screenW = dm != null ? dm.widthPixels : 0;
        int screenH = dm != null ? dm.heightPixels : 0;

        android.view.ViewGroup.LayoutParams lp = view.getLayoutParams();
        int lpW = lp != null ? lp.width : 0;
        int lpH = lp != null ? lp.height : 0;

        ViewParent directParent = view.getParent();
        int parentW = directParent instanceof View ? ((View) directParent).getWidth() : 0;
        int parentH = directParent instanceof View ? ((View) directParent).getHeight() : 0;

        boolean blockedAncestor = false;
        boolean carouselAncestor = false;
        ViewParent parent = directParent;
        int depth = 0;
        Resources res = view.getResources();
        while (parent instanceof View && depth < MAX_ANCESTOR_DEPTH) {
            View pv = (View) parent;
            String pClass = pv.getClass().getName();
            if (containsBlockedKeyword(pClass)) {
                blockedAncestor = true;
                break;
            }
            if (!carouselAncestor && ImageGate.containsCarouselKeyword(pClass)) {
                carouselAncestor = true;
            }
            int id = pv.getId();
            if (id != View.NO_ID && res != null) {
                try {
                    String entryName = res.getResourceEntryName(id);
                    if (containsBlockedKeyword(entryName)) {
                        blockedAncestor = true;
                        break;
                    }
                    if (!carouselAncestor && ImageGate.containsCarouselKeyword(entryName)) {
                        carouselAncestor = true;
                    }
                } catch (Throwable ignored) {
                }
            }
            parent = pv.getParent();
            depth++;
        }

        return ImageGate.evaluate(
                view.getWidth(), view.getHeight(),
                lpW, lpH,
                parentW, parentH,
                screenW, screenH,
                false,
                blockedAncestor,
                carouselAncestor,
                avatarHint
        );
    }
}
