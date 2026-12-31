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

    enum Reason {
        NO_VIEW(ImageDecision.DENY), GONE(ImageDecision.DEFER),
        BLOCKED_CTX(ImageDecision.DENY), BLOCKED_VIEW(ImageDecision.DENY),
        BLOCKED_ANCESTOR(ImageDecision.DENY), AVATAR_HINT(ImageDecision.DENY),
        SMALL_EFF(null), LOW_WIDTH_RATIO(null), LOW_HEIGHT_OR_AREA(null), NO_CAROUSEL(null),
        NEAR_FULL_WIDTH(ImageDecision.ALLOW), CAROUSEL_ALLOW(ImageDecision.ALLOW),
        NO_SCREEN_DEFER(ImageDecision.DEFER);

        private final ImageDecision fixed;

        Reason(ImageDecision fixed) {
            this.fixed = fixed;
        }

        ImageDecision decision(int viewW, int viewH) {
            return fixed != null ? fixed : sizeMismatch(viewW, viewH);
        }
    }

    public static final class ImageEval {
        public final ImageDecision decision;
        public final String reason;
        public final int effW, effH;

        private ImageEval(Reason reason, int viewW, int viewH, int effW, int effH) {
            this.decision = reason.decision(viewW, viewH);
            this.reason = reason.name();
            this.effW = effW;
            this.effH = effH;
        }
    }

    public static final int LP_MATCH_PARENT = -1;
    public static final int LP_WRAP_CONTENT = -2;

    public static final int MIN_IMAGE_PX = 240;
    public static final float HARD_MIN_WIDTH_RATIO = 0.72f;
    public static final float NEAR_FULL_WIDTH_RATIO = 0.85f;
    public static final float MIN_AREA_RATIO = 0.20f;
    public static final float MIN_HEIGHT_RATIO = 0.25f;

    private static final String[] BLOCKED_KEYWORDS = new String[] {
            "living", "room", "webcast", "comment", "danmaku", "gif",
            "camera", "record", "shoot", "publish", "edit", "studio",
            "stagger", "grid", "waterfall", "double_column", "dual"
    };

    private static final String[] CAROUSEL_KEYWORDS = new String[] {
            "viewpager", "recyclerview", "album", "carousel",
            "photo", "gallery", "pager", "multi_image", "image_album",
            "horizon", "slides", "viewflipper"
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
        return Math.max(0, parentDim);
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
        return sizeReason(effW, effH, screenW, screenH, hasCarouselAncestor).decision(viewW, viewH);
    }

    public static ImageEval evaluateWithDetail(
            int viewW, int viewH, int lpW, int lpH, int parentW, int parentH, int screenW, int screenH,
            boolean hasBlockedContext, boolean hasBlockedAncestor, boolean hasCarouselAncestor, boolean isAvatarHint) {
        int effW = effectiveDimension(viewW, lpW, parentW, screenW);
        int effH = effectiveDimension(viewH, lpH, parentH, screenH);
        Reason reason;
        if (hasBlockedContext) reason = Reason.BLOCKED_CTX;
        else if (hasBlockedAncestor) reason = Reason.BLOCKED_ANCESTOR;
        else if (isAvatarHint) reason = Reason.AVATAR_HINT;
        else reason = sizeReason(effW, effH, screenW, screenH, hasCarouselAncestor);
        return new ImageEval(reason, viewW, viewH, effW, effH);
    }

    static Reason sizeReason(int effW, int effH, int screenW, int screenH, boolean hasCarouselAncestor) {
        // LayoutParams and parent dimensions can still describe a temporary thumbnail.
        if (effW < MIN_IMAGE_PX || effH < MIN_IMAGE_PX) {
            return Reason.SMALL_EFF;
        }

        if (screenW > 0 && screenH > 0) {
            float widthRatio = (float) effW / (float) screenW;
            // Hard exclusion for dual-column search covers / waterfall cards.
            if (widthRatio < HARD_MIN_WIDTH_RATIO) {
                return Reason.LOW_WIDTH_RATIO;
            }

            float heightRatio = (float) effH / (float) screenH;
            float areaRatio = ((float) effW * (float) effH) / ((float) screenW * (float) screenH);

            if (heightRatio < MIN_HEIGHT_RATIO || areaRatio < MIN_AREA_RATIO) {
                return Reason.LOW_HEIGHT_OR_AREA;
            }

            // Near-full-width (>= 0.85) passes directly; [0.72, 0.85) requires carousel ancestor hint.
            if (widthRatio >= NEAR_FULL_WIDTH_RATIO) return Reason.NEAR_FULL_WIDTH;
            return hasCarouselAncestor ? Reason.CAROUSEL_ALLOW : Reason.NO_CAROUSEL;
        }

        // Without screen metrics, allow only large images inside a carousel ancestor.
        return hasCarouselAncestor ? Reason.CAROUSEL_ALLOW : Reason.NO_SCREEN_DEFER;
    }

    private static ImageDecision sizeMismatch(int viewW, int viewH) {
        return viewW > 0 && viewH > 0 ? ImageDecision.DENY : ImageDecision.DEFER;
    }

    static boolean containsBlockedKeyword(String text) {
        return matchedBlockedKeyword(text) != null;
    }

    public static String matchedBlockedKeyword(String text) {
        return text == null || text.isEmpty() ? null : blockedKeyword(text.toLowerCase(Locale.US));
    }

    private static String blockedKeyword(String lower) {
        // Exempt only this occurrence of "live". Other live and restricted tokens still apply.
        for (int i = lower.indexOf("live"); i >= 0; i = lower.indexOf("live", i + 4)) {
            int suffix = i + 4;
            if (lower.startsWith("_", suffix)) {
                suffix++;
            }
            if (!lower.startsWith("photo", suffix) && !lower.startsWith("image", suffix)
                    && !lower.startsWith("pic", suffix)) {
                return "live";
            }
        }
        return firstMatch(lower, BLOCKED_KEYWORDS);
    }

    static boolean isBlockedImageName(String text) {
        return imageNameReason(text) != null;
    }

    static Reason imageNameReason(String text) {
        if (text == null || text.isEmpty()) return null;
        String lower = text.toLowerCase(Locale.US);
        if (firstMatch(lower, AVATAR_KEYWORDS) != null) return Reason.AVATAR_HINT;
        return blockedKeyword(lower) != null ? Reason.BLOCKED_VIEW : null;
    }

    enum AncestorHint { NONE, CAROUSEL, BLOCKED }

    // Normalize each ancestor name once, and keep checking restrictions beyond a carousel.
    static AncestorHint ancestorHint(String text, boolean carouselFound) {
        if (text == null || text.isEmpty()) {
            return AncestorHint.NONE;
        }
        String lower = text.toLowerCase(Locale.US);
        if (blockedKeyword(lower) != null) {
            return AncestorHint.BLOCKED;
        }
        return !carouselFound && carouselKeyword(lower) != null ? AncestorHint.CAROUSEL : AncestorHint.NONE;
    }

    public static boolean containsCarouselKeyword(String text) {
        return matchedCarouselKeyword(text) != null;
    }

    public static String matchedCarouselKeyword(String text) {
        return text == null || text.isEmpty() ? null : carouselKeyword(text.toLowerCase(Locale.US));
    }

    private static String carouselKeyword(String lower) {
        for (String kw : CAROUSEL_KEYWORDS) {
            int match = lower.indexOf(kw);
            while (match >= 0) {
                // HorizontalScrollView alone says nothing about a photo carousel.
                if (!kw.equals("horizon") || !lower.startsWith("horizontal", match)) {
                    return kw;
                }
                match = lower.indexOf(kw, match + kw.length());
            }
        }
        return null;
    }

    public static boolean containsAvatarKeyword(String text) {
        return matchedAvatarKeyword(text) != null;
    }

    public static String matchedAvatarKeyword(String text) {
        return text == null || text.isEmpty() ? null : firstMatch(text.toLowerCase(Locale.US), AVATAR_KEYWORDS);
    }

    private static String firstMatch(String lower, String[] keywords) {
        for (String kw : keywords) {
            if (lower.contains(kw)) {
                return kw;
            }
        }
        return null;
    }
}
