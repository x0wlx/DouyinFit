package io.github.x0wlx.douyinfit;

/** Video state for one render view. Timestamps use elapsed time, including device sleep. */
public class VideoBinding {
    public static final long GLOBAL_SPEC_TTL_MS = 2500L;
    public static final long PENDING_S1_TTL_MS = 3000L;
    public static final String S2_GLOBAL = "S2_GLOBAL";
    public static final String S1_TX = "S1_TX";

    public volatile FitMath.VideoSpec videoSpec;
    public String sizeSource;
    public long videoSpecTimestampMs;
    public FitMath.VideoSpec pendingS1Spec;
    public long pendingS1TimestampMs;
    public volatile long bindingGeneration;
    private long rejectGlobalThroughMs;

    public int lastTargetW;
    public int lastTargetH;
    public int lastContainerW;
    public int lastContainerH;
    public boolean activeCoverOverride;
    public long lastApplyTimeMs;
    private FitMath.VideoSpec appliedSpec;

    public void setVideoSpec(FitMath.VideoSpec spec, String source, long timestampMs) {
        sizeSource = source;
        videoSpecTimestampMs = timestampMs;
        videoSpec = spec;
    }

    public boolean sameVideoSize(FitMath.VideoSpec next) {
        FitMath.VideoSpec current = videoSpec;
        return current != null && next != null && current.width == next.width && current.height == next.height
                && current.rotationDegrees == next.rotationDegrees && current.sar == next.sar;
    }

    public boolean acceptsBoundCallback(long generation, FitMath.VideoSpec previous, long receivedMs) {
        if (bindingGeneration != generation) return false;
        // A nested host call may have delivered a new Cover or a newer bound callback.
        return !("S1".equals(sizeSource) || S1_TX.equals(sizeSource) || "S2".equals(sizeSource))
                || (videoSpec == previous && videoSpecTimestampMs <= receivedMs);
    }

    public boolean isCurrentCallback(long generation, FitMath.VideoSpec spec) {
        return bindingGeneration == generation && videoSpec == spec;
    }

    public boolean commitBoundSize(FitMath.VideoSpec spec, long receivedMs) {
        boolean changed = !sameVideoSize(spec);
        clearPending();
        setVideoSpec(changed ? spec : videoSpec, "S2", receivedMs);
        return changed;
    }

    public void clearPending() {
        pendingS1Spec = null;
        pendingS1TimestampMs = 0L;
    }

    public FitMath.VideoSpec takePending(int containerW, int containerH, long nowMs) {
        FitMath.VideoSpec pending = pendingS1Spec;
        if (pending == null) return null;
        long timestamp = pendingS1TimestampMs;
        clearPending();
        if (!isFresh(timestamp, nowMs, PENDING_S1_TTL_MS)) return null;
        return FitMath.inferFromHostCoverLayoutParams(pending.width, pending.height, containerW, containerH);
    }

    public void clearActiveOverride() {
        lastTargetW = lastTargetH = lastContainerW = lastContainerH = 0;
        lastApplyTimeMs = 0L;
        appliedSpec = null;
        activeCoverOverride = false;
    }

    public void reset(long nowMs) {
        setVideoSpec(null, null, 0L);
        clearPending();
        clearActiveOverride();
        rejectGlobalThroughMs = nowMs;
        bindingGeneration++;
    }

    public void releaseEngine() {
        setVideoSpec(null, null, 0L);
        clearPending();
        appliedSpec = null;
        bindingGeneration++;
    }

    public boolean ownsTarget(int width, int height) {
        // The 2px convergence tolerance is for measuring layouts, not identifying their author.
        return activeCoverOverride && width == lastTargetW && height == lastTargetH;
    }

    public boolean shouldYieldToHost(int width, int height, int containerW, int containerH,
                                     boolean hostRequest) {
        if (!hostRequest && S1_TX.equals(sizeSource) && !activeCoverOverride
                && FitMath.isFullContainerLayout(width, height, containerW, containerH)) return false;
        return FitMath.isHostInBoundsFit(width, height, containerW, containerH)
                && (hostRequest || !ownsTarget(width, height));
    }

    public boolean yieldsToLayout(int width, int height, int containerW, int containerH) {
        return activeCoverOverride && lastContainerW == containerW && lastContainerH == containerH
                && FitMath.isHostInBoundsFit(width, height, containerW, containerH)
                && !FitMath.isConverged(width, height, lastTargetW, lastTargetH);
    }

    public boolean recordTarget(FitMath.FitResult target, int containerW, int containerH, long nowMs) {
        // A newer S2 callback can arrive between the geometry calculation and the LP write.
        if (target.sourceSpec == null || target.sourceSpec != videoSpec) return false;
        lastTargetW = target.width;
        lastTargetH = target.height;
        lastContainerW = containerW;
        lastContainerH = containerH;
        lastApplyTimeMs = nowMs;
        appliedSpec = target.sourceSpec;
        activeCoverOverride = true;
        return true;
    }

    public boolean hasCurrentTarget(int containerW, int containerH) {
        return activeCoverOverride && appliedSpec != null && appliedSpec == videoSpec
                && lastContainerW == containerW && lastContainerH == containerH
                && FitMath.fitsContainer(lastTargetW, lastTargetH, containerW, containerH);
    }

    public static boolean isFresh(long timestampMs, long nowMs, long ttlMs) {
        return ttlMs > 0L && timestampMs > 0L && nowMs >= timestampMs && nowMs - timestampMs <= ttlMs;
    }

    public boolean isSpecFresh(long nowMs, long ttlMs) {
        FitMath.VideoSpec spec = videoSpec;
        return spec != null && spec.isValid() && isFresh(videoSpecTimestampMs, nowMs, ttlMs);
    }

    boolean acceptGlobal(FitMath.VideoSpec spec, long receivedMs, long nowMs) {
        if (videoSpec != null || spec == null || !spec.isValid() || receivedMs <= rejectGlobalThroughMs
                || !isFresh(receivedMs, nowMs, GLOBAL_SPEC_TTL_MS)) return false;
        setVideoSpec(spec, S2_GLOBAL, receivedMs);
        return true;
    }

    public boolean expireGlobal(long nowMs) {
        if (!S2_GLOBAL.equals(sizeSource) || isSpecFresh(nowMs, GLOBAL_SPEC_TTL_MS)) return false;
        reset(nowMs);
        return true;
    }

    /** Accessed under the store lock. One unbound callback can supply at most one render view. */
    public static final class GlobalHint {
        private FitMath.VideoSpec latest;
        private long receivedMs;

        public boolean offer(FitMath.VideoSpec spec, long timestampMs) {
            if (spec != null && spec.isValid() && timestampMs > 0L && timestampMs >= receivedMs) {
                latest = spec;
                receivedMs = timestampMs;
                return true;
            }
            return false;
        }

        public boolean isEmpty() {
            return latest == null;
        }

        public FitMath.VideoSpec claim(VideoBinding binding, long nowMs) {
            if (latest == null) return null;
            if (!binding.acceptGlobal(latest, receivedMs, nowMs)) {
                if (!isFresh(receivedMs, nowMs, GLOBAL_SPEC_TTL_MS)) latest = null;
                return null;
            }
            latest = null;
            return binding.videoSpec;
        }
    }
}
