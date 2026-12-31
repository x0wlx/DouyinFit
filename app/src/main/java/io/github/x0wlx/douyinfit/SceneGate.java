package io.github.x0wlx.douyinfit;

import android.content.Context;
import android.content.res.Resources;
import android.util.DisplayMetrics;
import android.view.SurfaceView;
import android.view.TextureView;
import android.view.View;
import android.view.ViewParent;

/**
 * Five-dimensional scene gate that isolates live rooms, comment GIFs/videos,
 * dual-column search feeds, camera/record pages, and non-visible views.
 */
public final class SceneGate {

    private static final int MIN_CONTAINER_PX = 240;
    private static final float MIN_WIDTH_SCREEN_RATIO = 0.72f;
    private static final float MIN_AREA_SCREEN_RATIO = 0.20f;
    private static final int MAX_ANCESTOR_DEPTH = 16;

    private SceneGate() {}

    public static final class VideoGateResult {
        public final boolean allowed;
        public final String reason;
        public final String detail;

        private static final VideoGateResult ALLOW = new VideoGateResult("ALLOW", "");
        private static final VideoGateResult NOT_RENDER_VIEW = new VideoGateResult("NOT_RENDER_VIEW", "");
        private static final VideoGateResult NOT_ATTACHED = new VideoGateResult("NOT_ATTACHED", "");
        private static final VideoGateResult NOT_VISIBLE = new VideoGateResult("NOT_VISIBLE", "");
        private static final VideoGateResult SMALL_CONTAINER = new VideoGateResult("SMALL_CONTAINER", "");
        private static final VideoGateResult LOW_WIDTH_RATIO = new VideoGateResult("LOW_WIDTH_RATIO", "");
        private static final VideoGateResult LOW_AREA_RATIO = new VideoGateResult("LOW_AREA_RATIO", "");
        private static final VideoGateResult BLOCKED_CTX = new VideoGateResult("BLOCKED_CTX", "");
        private static final VideoGateResult BLOCKED_ANCESTOR = new VideoGateResult("BLOCKED_ANCESTOR", "");

        private VideoGateResult(String reason, String detail) {
            this.allowed = "ALLOW".equals(reason);
            this.reason = reason;
            this.detail = detail;
        }

        static VideoGateResult precheck(boolean render, boolean attached, boolean visible, int width, int height) {
            if (!render) return NOT_RENDER_VIEW;
            if (!attached) return NOT_ATTACHED;
            if (!visible) return NOT_VISIBLE;
            return width < MIN_CONTAINER_PX || height < MIN_CONTAINER_PX ? SMALL_CONTAINER : ALLOW;
        }

        static VideoGateResult ratios(int width, int height, int screenW, int screenH) {
            if (screenW <= 0 || screenH <= 0) return ALLOW;
            if ((float) width / screenW < MIN_WIDTH_SCREEN_RATIO) return LOW_WIDTH_RATIO;
            float areaRatio = ((float) width * height) / ((float) screenW * screenH);
            return areaRatio < MIN_AREA_SCREEN_RATIO ? LOW_AREA_RATIO : ALLOW;
        }

        static VideoGateResult blockedClass(Class<?> type, boolean context, boolean detailed) {
            VideoGateResult blocked = context ? BLOCKED_CTX : BLOCKED_ANCESTOR;
            return detailed ? new VideoGateResult(blocked.reason, DiagLog.shortClass(type)) : blocked;
        }

        static VideoGateResult blockedResource(String entryName, boolean detailed) {
            return detailed ? new VideoGateResult(BLOCKED_ANCESTOR.reason, resourceDetail(entryName)) : BLOCKED_ANCESTOR;
        }
    }

    public static final class ImageGateDetail {
        public ImageGate.ImageDecision decision;
        public String reason;
        public int viewW, viewH, lpW, lpH, parentW, parentH, screenW, screenH, effW, effH;
        public boolean carousel;
        public String detail = "";

        ImageGateDetail() {}

        ImageGate.ImageDecision resolve(ImageGate.Reason excluded, boolean carousel,
                                        int viewW, int viewH, int lpW, int lpH,
                                        int parentW, int parentH, int screenW, int screenH) {
            this.carousel = carousel;
            this.viewW = viewW;
            this.viewH = viewH;
            this.lpW = lpW;
            this.lpH = lpH;
            this.parentW = parentW;
            this.parentH = parentH;
            this.screenW = screenW;
            this.screenH = screenH;
            effW = ImageGate.effectiveDimension(viewW, lpW, parentW, screenW);
            effH = ImageGate.effectiveDimension(viewH, lpH, parentH, screenH);
            return finish(excluded != null ? excluded : ImageGate.sizeReason(effW, effH, screenW, screenH, carousel));
        }

        private ImageGate.ImageDecision finish(ImageGate.Reason result) {
            reason = result.name();
            decision = result.decision(viewW, viewH);
            return decision;
        }
    }

    static String resourceDetail(String entryName) {
        if (entryName == null) return "";
        for (int index = 0; index < entryName.length(); index++) {
            char next = entryName.charAt(index);
            if (!(next >= 'a' && next <= 'z') && !(next >= 'A' && next <= 'Z')
                    && !(next >= '0' && next <= '9') && "_.$-".indexOf(next) < 0) return "";
        }
        return DiagLog.sanitizeToken(entryName);
    }

    public static boolean isRenderView(View view) {
        return view instanceof SurfaceView || view instanceof TextureView;
    }

    /**
     * Evaluates all 5 dimensions to decide whether the view should be managed by DouyinFit.
     */
    public static boolean shouldApply(View view, int containerW, int containerH) {
        return checkVideo(view, containerW, containerH, false).allowed;
    }

    public static VideoGateResult evaluateVideo(View view, int containerW, int containerH) {
        return checkVideo(view, containerW, containerH, true);
    }

    private static VideoGateResult checkVideo(View view, int containerW, int containerH, boolean detailed) {
        boolean render = isRenderView(view);
        boolean attached = render && view.isAttachedToWindow();
        VideoGateResult state = VideoGateResult.precheck(render, attached,
                attached && view.getVisibility() == View.VISIBLE, containerW, containerH);
        if (!state.allowed) return state;

        Context ctx = view.getContext();
        DisplayMetrics dm = ctx != null && ctx.getResources() != null
                ? ctx.getResources().getDisplayMetrics() : null;
        if (dm != null) {
            VideoGateResult ratios = VideoGateResult.ratios(containerW, containerH, dm.widthPixels, dm.heightPixels);
            if (!ratios.allowed) return ratios;
        }

        // Dimension 4: Activity / Context class name check (filters camera/live/editor pages)
        if (ctx != null && containsBlockedKeyword(ctx.getClass().getName())) {
            return VideoGateResult.blockedClass(ctx.getClass(), true, detailed);
        }

        // Dimension 5: View hierarchy ancestor class & resource id check
        ViewParent parent = view.getParent();
        int depth = 0;
        Resources res = view.getResources();
        while (parent instanceof View && depth < MAX_ANCESTOR_DEPTH) {
            View pv = (View) parent;
            if (containsBlockedKeyword(pv.getClass().getName())) {
                return VideoGateResult.blockedClass(pv.getClass(), false, detailed);
            }
            int id = pv.getId();
            if (id != View.NO_ID && res != null) {
                try {
                    String entryName = res.getResourceEntryName(id);
                    if (containsBlockedKeyword(entryName)) {
                        return VideoGateResult.blockedResource(entryName, detailed);
                    }
                } catch (Throwable ignored) {
                }
            }
            parent = pv.getParent();
            depth++;
        }
        return VideoGateResult.ALLOW;
    }

    static boolean containsBlockedKeyword(String text) {
        return ImageGate.containsBlockedKeyword(text);
    }

    /**
     * Evaluates whether an ImageView (including Fresco SimpleDraweeView / PhotoView subclasses)
     * belongs to a fullscreen Feed image post / carousel and should avoid CENTER_CROP.
     * Handles pre-layout views (width/height == 0) by consulting LayoutParams/parent or returning DEFER.
     */
    public static ImageGate.ImageDecision evaluateImage(View view) {
        return checkImage(view, null);
    }

    public static ImageGateDetail evaluateImageWithDetail(View view) {
        ImageGateDetail detail = new ImageGateDetail();
        checkImage(view, detail);
        return detail;
    }

    private static ImageGate.ImageDecision checkImage(View view, ImageGateDetail out) {
        if (view == null) {
            return out == null ? ImageGate.ImageDecision.DENY : out.finish(ImageGate.Reason.NO_VIEW);
        }
        boolean gone = view.getVisibility() == View.GONE;
        if (gone && out == null) return ImageGate.ImageDecision.DEFER;

        Context ctx = view.getContext();
        ImageGate.Reason excluded;
        if (gone) {
            excluded = ImageGate.Reason.GONE;
        } else if (ctx != null && containsBlockedKeyword(ctx.getClass().getName())) {
            excluded = ImageGate.Reason.BLOCKED_CTX;
            if (out != null) out.detail = DiagLog.shortClass(ctx.getClass());
        } else {
            excluded = ImageGate.imageNameReason(view.getClass().getName());
            if (excluded != null && out != null) out.detail = DiagLog.shortClass(view.getClass());
        }

        Resources res = excluded == null ? view.getResources() : null;
        int viewId = excluded == null ? view.getId() : View.NO_ID;
        if (viewId != View.NO_ID && res != null) {
            try {
                String entryName = res.getResourceEntryName(viewId);
                excluded = ImageGate.imageNameReason(entryName);
                if (excluded != null && out != null) out.detail = resourceDetail(entryName);
            } catch (Throwable ignored) {
            }
        }
        if (excluded != null && out == null) return ImageGate.ImageDecision.DENY;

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

        boolean carouselAncestor = false;
        ViewParent parent = excluded == null ? directParent : null;
        int depth = 0;
        while (parent instanceof View && depth < MAX_ANCESTOR_DEPTH) {
            View pv = (View) parent;
            ImageGate.AncestorHint hint = ImageGate.ancestorHint(pv.getClass().getName(), carouselAncestor);
            if (out != null && hint != ImageGate.AncestorHint.NONE) out.detail = DiagLog.shortClass(pv.getClass());
            if (hint == ImageGate.AncestorHint.BLOCKED) {
                excluded = ImageGate.Reason.BLOCKED_ANCESTOR;
                break;
            }
            carouselAncestor |= hint == ImageGate.AncestorHint.CAROUSEL;
            int id = pv.getId();
            if (id != View.NO_ID && res != null) {
                try {
                    String entryName = res.getResourceEntryName(id);
                    hint = ImageGate.ancestorHint(entryName, carouselAncestor);
                    if (out != null && hint != ImageGate.AncestorHint.NONE) out.detail = resourceDetail(entryName);
                    if (hint == ImageGate.AncestorHint.BLOCKED) {
                        excluded = ImageGate.Reason.BLOCKED_ANCESTOR;
                        break;
                    }
                    carouselAncestor |= hint == ImageGate.AncestorHint.CAROUSEL;
                } catch (Throwable ignored) {
                }
            }
            parent = pv.getParent();
            depth++;
        }

        if (out != null) {
            return out.resolve(excluded, carouselAncestor, view.getWidth(), view.getHeight(),
                    lpW, lpH, parentW, parentH, screenW, screenH);
        }
        if (excluded != null) return ImageGate.ImageDecision.DENY;
        return ImageGate.evaluate(
                view.getWidth(), view.getHeight(),
                lpW, lpH,
                parentW, parentH,
                screenW, screenH,
                false, false, carouselAncestor, false
        );
    }
}
