package io.github.x0wlx.douyinfit;

import java.util.Locale;

/**
 * Pure JVM scene-gating logic for fullscreen feed image posts (multi-image / album / carousel).
 * Keeps zero Android dependencies so it can be thoroughly unit-tested with JUnit.
 */
public final class ImageGate {

    public enum ImageDecision {
        ALLOW,
        DEFER,
        DENY
    }

    public static final int LP_MATCH_PARENT = -1;
    public static final int LP_WRAP_CONTENT = -2;

    public static final int MIN_IMAGE_PX = 240;
    public static final float HARD_MIN_WIDTH_RATIO = 0.72f;
    public static final float NEAR_FULL_WIDTH_RATIO = 0.85f;
    public static final float MIN_AREA_RATIO = 0.20f;
    public static final float MIN_HEIGHT_RATIO = 0.25f;

    private static final String[] CAROUSEL_KEYWORDS = new String[] {
            "viewpager", "recyclerview", "album", "carousel",
            "photo", "gallery", "pager", "multi_image", "image_album"
    };

    private static final String[] AVATAR_KEYWORDS = new String[] {
            "avatar", "portrait", "head_icon", "user_icon", "circle", "round_avatar"
    };

    private ImageGate() {}

    /**
     * Resolves an effective dimension when the view has not been laid out yet (dim &lt;= 0).
     */
    public static int effectiveDimension(int viewDim, int lpDim, int parentDim, int screenDim) {
        if (viewDim > 0) {
            return viewDim;
        }
        if (lpDim > 0) {
            return lpDim;
        }
        if (lpDim == LP_MATCH_PARENT) {
            if (parentDim > 0) {
                return parentDim;
            }
            if (screenDim > 0) {
                return screenDim;
            }
        }
        if (parentDim > 0) {
            return parentDim;
        }
        return 0;
    }

    /**
     * Evaluates whether an ImageView (or subclass such as SimpleDraweeView / PhotoView)
     * should have CENTER_CROP converted to FIT_CENTER.
     */
    public static ImageDecision evaluate(
            int viewW, int viewH,
            int lpW, int lpH,
            int parentW, int parentH,
            int screenW, int screenH,
            boolean hasBlockedContext,
            boolean hasBlockedAncestor,
            boolean hasCarouselAncestor,
            boolean isAvatarHint) {

        if (hasBlockedContext || hasBlockedAncestor || isAvatarHint) {
            return ImageDecision.DENY;
        }

        int effW = effectiveDimension(viewW, lpW, parentW, screenW);
        int effH = effectiveDimension(viewH, lpH, parentH, screenH);

        // If dimensions are not known yet (not laid out, no usable LayoutParams/parent), defer.
        if (effW <= 0 || effH <= 0) {
            return ImageDecision.DEFER;
        }

        // Filter small thumbnails / icons / avatars by absolute size.
        if (effW < MIN_IMAGE_PX || effH < MIN_IMAGE_PX) {
            return ImageDecision.DENY;
        }

        if (screenW > 0 && screenH > 0) {
            float widthRatio = (float) effW / (float) screenW;
            // Hard exclusion for dual-column search covers / waterfall cards.
            if (widthRatio < HARD_MIN_WIDTH_RATIO) {
                return ImageDecision.DENY;
            }

            float heightRatio = (float) effH / (float) screenH;
            float areaRatio = ((float) effW * (float) effH) / ((float) screenW * (float) screenH);

            if (heightRatio < MIN_HEIGHT_RATIO || areaRatio < MIN_AREA_RATIO) {
                // If we only guessed from partial info and view isn't laid out yet, defer once.
                if (viewW <= 0 || viewH <= 0) {
                    return ImageDecision.DEFER;
                }
                return ImageDecision.DENY;
            }

            // Near-full-width (>= 0.85) passes directly; [0.72, 0.85) requires carousel ancestor hint.
            if (widthRatio >= NEAR_FULL_WIDTH_RATIO || hasCarouselAncestor) {
                return ImageDecision.ALLOW;
            }

            // Between 0.72 and 0.85 without carousel hint: defer if not laid out, else deny.
            if (viewW <= 0 || viewH <= 0) {
                return ImageDecision.DEFER;
            }
            return ImageDecision.DENY;
        }

        // Without screen metrics, allow only large images inside a carousel ancestor.
        return hasCarouselAncestor ? ImageDecision.ALLOW : ImageDecision.DEFER;
    }

    public static boolean containsCarouselKeyword(String text) {
        if (text == null || text.isEmpty()) {
            return false;
        }
        String lower = text.toLowerCase(Locale.US);
        for (String kw : CAROUSEL_KEYWORDS) {
            if (lower.contains(kw)) {
                return true;
            }
        }
        return false;
    }

    public static boolean containsAvatarKeyword(String text) {
        if (text == null || text.isEmpty()) {
            return false;
        }
        String lower = text.toLowerCase(Locale.US);
        for (String kw : AVATAR_KEYWORDS) {
            if (lower.contains(kw)) {
                return true;
            }
        }
        return false;
    }
}
