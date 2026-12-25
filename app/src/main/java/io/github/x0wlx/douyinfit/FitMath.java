package io.github.x0wlx.douyinfit;

/**
 * Pure geometric math engine for Route A (idempotent LayoutParams inward-shrink).
 * No Android runtime dependency so it can be thoroughly unit-tested on JVM.
 */
public final class FitMath {

    /** 1.5% aspect-ratio delta snap threshold to avoid hairline letterboxing. */
    public static final float SNAP_TOLERANCE = 0.015f;

    /** Pixel tolerance for idempotency and convergence checks. */
    public static final int CONVERGENCE_TOLERANCE_PX = 2;

    /** Minimum oversize ratio to infer video aspect from host Cover LayoutParams (S1). */
    public static final float S1_OVERSIZE_RATIO = 1.03f;

    private FitMath() {}

    public static final class FitResult {
        public final int width;
        public final int height;
        public final boolean snapped;
        public final float videoAspect;
        public final float containerAspect;

        public FitResult(int width, int height, boolean snapped, float videoAspect, float containerAspect) {
            this.width = width;
            this.height = height;
            this.snapped = snapped;
            this.videoAspect = videoAspect;
            this.containerAspect = containerAspect;
        }
    }

    public static final class VideoSpec {
        public final int width;
        public final int height;
        public final int rotationDegrees;
        public final float sar;

        public VideoSpec(int width, int height) {
            this(width, height, 0, 1.0f);
        }

        public VideoSpec(int width, int height, int rotationDegrees, float sar) {
            this.width = width;
            this.height = height;
            this.rotationDegrees = rotationDegrees;
            this.sar = sar > 0f ? sar : 1.0f;
        }

        public boolean isValid() {
            return width > 0 && height > 0 && sar > 0f && Float.isFinite(sar);
        }
    }

    /**
     * Computes effective display aspect ratio after applying SAR and rotation.
     */
    public static float computeDisplayAspect(VideoSpec spec) {
        if (spec == null || !spec.isValid()) {
            return 0f;
        }
        float effectiveW = spec.width * spec.sar;
        float effectiveH = spec.height;
        int normalizedRot = ((spec.rotationDegrees % 360) + 360) % 360;
        if (normalizedRot == 90 || normalizedRot == 270) {
            float tmp = effectiveW;
            effectiveW = effectiveH;
            effectiveH = tmp;
        }
        return effectiveW / effectiveH;
    }

    /**
     * Computes target inward-shrunk dimensions inside (containerW, containerH)
     * so that the render view matches the video aspect ratio with zero Native Cover cropping.
     *
     * Rules:
     * - 1.5% micro-difference snaps to full container dimensions.
     * - Portrait video (aspect <= 1.0): fit-width (left/right aligned) with top/bottom letterbox;
     *   if height exceeds container, shrink by height to guarantee zero crop.
     * - Landscape video (aspect > 1.0) in portrait container: fit-width (left/right aligned).
     * - Landscape video (aspect > 1.0) in landscape fullscreen container (containerW >= containerH):
     *   fit-height to preserve subtitles, shrinking by width only if needed to avoid crop.
     */
    public static FitResult computeTargetSize(int containerW, int containerH, VideoSpec spec) {
        if (containerW <= 0 || containerH <= 0 || spec == null || !spec.isValid()) {
            return null;
        }
        float videoAspect = computeDisplayAspect(spec);
        if (videoAspect <= 0f || !Float.isFinite(videoAspect)) {
            return null;
        }
        float containerAspect = (float) containerW / (float) containerH;
        float relativeDiff = Math.abs(videoAspect - containerAspect) / containerAspect;
        if (relativeDiff <= SNAP_TOLERANCE) {
            return new FitResult(containerW, containerH, true, videoAspect, containerAspect);
        }

        int targetW;
        int targetH;
        boolean isLandscapeVideo = videoAspect > 1.0f;
        boolean isLandscapeContainer = containerW >= containerH;

        if (isLandscapeVideo && isLandscapeContainer) {
            // Landscape fullscreen: prioritize fit-height to preserve bottom subtitles.
            targetH = containerH;
            targetW = Math.round(containerH * videoAspect);
            if (targetW > containerW) {
                targetW = containerW;
                targetH = Math.round(containerW / videoAspect);
            }
        } else {
            // Portrait video or landscape video in portrait container: prioritize fit-width.
            targetW = containerW;
            targetH = Math.round(containerW / videoAspect);
            if (targetH > containerH) {
                targetH = containerH;
                targetW = Math.round(containerH * videoAspect);
            }
        }

        targetW = Math.max(1, Math.min(targetW, containerW));
        targetH = Math.max(1, Math.min(targetH, containerH));
        return new FitResult(targetW, targetH, false, videoAspect, containerAspect);
    }

    /**
     * Checks whether current view dimensions have converged to the target dimensions.
     */
    public static boolean isConverged(int currentW, int currentH, int targetW, int targetH) {
        return Math.abs(currentW - targetW) <= CONVERGENCE_TOLERANCE_PX
                && Math.abs(currentH - targetH) <= CONVERGENCE_TOLERANCE_PX;
    }

    /**
     * S1 geometric self-inference:
     * When the host sets a Cover-mode LayoutParams whose width or height exceeds the parent container,
     * infer the underlying video spec directly from the oversized LayoutParams aspect ratio.
     */
    public static VideoSpec inferFromHostCoverLayoutParams(int lpW, int lpH, int containerW, int containerH) {
        if (lpW <= 0 || lpH <= 0 || containerW <= 0 || containerH <= 0) {
            return null;
        }
        boolean widthOversized = lpW > Math.round(containerW * S1_OVERSIZE_RATIO);
        boolean heightOversized = lpH > Math.round(containerH * S1_OVERSIZE_RATIO);
        if (!widthOversized && !heightOversized) {
            return null;
        }
        // Reject absurd aspect ratios (e.g. > 5:1 or < 1:5)
        float aspect = (float) lpW / (float) lpH;
        if (aspect < 0.2f || aspect > 5.0f) {
            return null;
        }
        return new VideoSpec(lpW, lpH, 0, 1.0f);
    }
}
