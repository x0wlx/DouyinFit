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

    private static final float MIN_COVER_AXIS_SCALE = 0.98f;
    private static final float SKEW_TOLERANCE = 1e-3f;

    private FitMath() {}

    public static final class FitResult {
        public final int width;
        public final int height;
        public final boolean snapped;
        public final float videoAspect;
        public final float containerAspect;
        final VideoSpec sourceSpec;

        public FitResult(int width, int height, boolean snapped, float videoAspect, float containerAspect) {
            this(width, height, snapped, videoAspect, containerAspect, null);
        }

        private FitResult(int width, int height, boolean snapped, float videoAspect, float containerAspect,
                          VideoSpec sourceSpec) {
            this.width = width;
            this.height = height;
            this.snapped = snapped;
            this.videoAspect = videoAspect;
            this.containerAspect = containerAspect;
            this.sourceSpec = sourceSpec;
        }
    }

    public static final class VideoSpec {
        public final int width;
        public final int height;
        public final int rotationDegrees;
        public final float sar;
        private final float coverAspect;

        public VideoSpec(int width, int height) {
            this(width, height, 0, 1.0f);
        }

        public VideoSpec(int width, int height, int rotationDegrees, float sar) {
            this(width, height, rotationDegrees, sar, 0f);
        }

        private VideoSpec(int width, int height, int rotationDegrees, float sar, float coverAspect) {
            this.width = width;
            this.height = height;
            this.rotationDegrees = rotationDegrees;
            this.sar = sar > 0f ? sar : 1.0f;
            this.coverAspect = coverAspect;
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
        if (spec.coverAspect > 0f) return spec.coverAspect;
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
            return new FitResult(containerW, containerH, true, videoAspect, containerAspect, spec);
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
        return new FitResult(targetW, targetH, false, videoAspect, containerAspect, spec);
    }

    /**
     * Checks whether current view dimensions have converged to the target dimensions.
     */
    public static boolean isConverged(int currentW, int currentH, int targetW, int targetH) {
        return Math.abs(currentW - targetW) <= CONVERGENCE_TOLERANCE_PX
                && Math.abs(currentH - targetH) <= CONVERGENCE_TOLERANCE_PX;
    }

    public static boolean fitsContainer(int targetW, int targetH, int containerW, int containerH) {
        return targetW > 0 && targetH > 0 && targetW <= containerW && targetH <= containerH;
    }

    public static boolean isHostInBoundsFit(int lpW, int lpH, int containerW, int containerH) {
        return fitsContainer(lpW, lpH, containerW, containerH)
                && (lpW < containerW || lpH < containerH);
    }

    private static boolean isCoverScale(float scaleX, float scaleY) {
        return scaleX >= MIN_COVER_AXIS_SCALE && scaleY >= MIN_COVER_AXIS_SCALE
                && (scaleX > S1_OVERSIZE_RATIO || scaleY > S1_OVERSIZE_RATIO);
    }

    public static boolean isFullContainerLayout(int lpW, int lpH, int containerW, int containerH) {
        return containerW > 0 && containerH > 0
                && (lpW == -1 || lpW > 0 && Math.abs(lpW - containerW) <= CONVERGENCE_TOLERANCE_PX)
                && (lpH == -1 || lpH > 0 && Math.abs(lpH - containerH) <= CONVERGENCE_TOLERANCE_PX);
    }

    public static VideoSpec inferFromTextureCoverTransform(float[] matrix, int containerW, int containerH) {
        if (containerW <= 0 || containerH <= 0 || !shouldResetTextureTransform(matrix)
                || matrix[1] != 0f || matrix[3] != 0f) return null;
        double width = (double) containerW * matrix[0];
        double height = (double) containerH * matrix[4];
        if (width > Integer.MAX_VALUE || height > Integer.MAX_VALUE
                || Math.abs(matrix[2] + (width - containerW) / 2) > CONVERGENCE_TOLERANCE_PX
                || Math.abs(matrix[5] + (height - containerH) / 2) > CONVERGENCE_TOLERANCE_PX) return null;
        float aspect = (float) (width / height);
        if (aspect < 0.2f || aspect > 5f) return null;
        return new VideoSpec((int) Math.round(width), (int) Math.round(height), 0, 1f, aspect);
    }

    public static boolean shouldResetTextureTransform(float[] matrixValues) {
        if (matrixValues == null || matrixValues.length != 9) {
            return false;
        }
        for (float value : matrixValues) {
            if (!Float.isFinite(value)) {
                return false;
            }
        }
        return isCoverScale(matrixValues[0], matrixValues[4])
                && Math.abs(matrixValues[1]) < SKEW_TOLERANCE
                && Math.abs(matrixValues[3]) < SKEW_TOLERANCE
                && matrixValues[6] == 0f && matrixValues[7] == 0f && matrixValues[8] == 1f;
    }

    /** Only undo a second fill of the known fit rectangle, never an arbitrary host zoom or pan. */
    public static boolean shouldResetTextureTransform(float[] m, int targetW, int targetH,
                                                       int containerW, int containerH) {
        if (!isHostInBoundsFit(targetW, targetH, containerW, containerH)
                || !shouldResetTextureTransform(m) || m[1] != 0f || m[3] != 0f) {
            return false;
        }
        float scaledW = m[0] * targetW;
        float scaledH = m[4] * targetH;
        boolean fillsWidth = Math.abs(scaledW - containerW) <= CONVERGENCE_TOLERANCE_PX;
        boolean fillsHeight = Math.abs(scaledH - containerH) <= CONVERGENCE_TOLERANCE_PX;
        boolean uniformCover = m[0] == m[4] && (targetW < containerW ? fillsWidth : fillsHeight);
        if (!uniformCover && !(fillsWidth && fillsHeight)) return false;
        return (m[2] == 0f && m[5] == 0f)
                || (Math.abs(m[2] + (scaledW - targetW) / 2f) <= CONVERGENCE_TOLERANCE_PX
                && Math.abs(m[5] + (scaledH - targetH) / 2f) <= CONVERGENCE_TOLERANCE_PX);
    }

    /** S1 infers the display aspect only when the host layout covers both container axes. */
    public static VideoSpec inferFromHostCoverLayoutParams(int lpW, int lpH, int containerW, int containerH) {
        if (lpW <= 0 || lpH <= 0 || containerW <= 0 || containerH <= 0) {
            return null;
        }
        if (!isCoverScale((float) lpW / containerW, (float) lpH / containerH)) {
            return null;
        }
        // Reject absurd aspect ratios (e.g. > 5:1 or < 1:5)
        float aspect = (float) lpW / (float) lpH;
        if (aspect < 0.2f || aspect > 5.0f) {
            return null;
        }
        // A rounded Cover edge (4266.67 -> 4267) can turn a 607.5px fit into 607.45px.
        // Recover 16:9 only within half a source pixel. Keep the raw LP for pending rechecks.
        if (Math.abs(9L * lpW - 16L * lpH) <= 4L) {
            aspect = 16f / 9f;
        } else if (Math.abs(9L * lpH - 16L * lpW) <= 4L) {
            aspect = 9f / 16f;
        }
        return new VideoSpec(lpW, lpH, 0, 1.0f, aspect);
    }
}
