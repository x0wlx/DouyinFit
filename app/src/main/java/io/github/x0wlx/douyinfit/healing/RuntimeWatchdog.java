package io.github.x0wlx.douyinfit.healing;

/**
 * Runtime self-healing watchdog:
 * - Switches active size source (S1 -> S2 -> S3) after 3 consecutive zero-hit observations.
 * - Returns to S1 after 2 consecutive Cover inferences.
 * - Activates L2 (dynamic leaf subclass layout correction) after 2 consecutive non-convergences.
 */
public final class RuntimeWatchdog {

    public static final int ZERO_HIT_SWITCH_THRESHOLD = 3;
    public static final int S1_RECOVERY_THRESHOLD = 2;
    public static final int NON_CONVERGENCE_L2_THRESHOLD = 2;

    public enum SizeSource {
        S1_COVER_LP,
        S2_VIDEO_SIZE_CALLBACK,
        S3_CONTROLLER_STRUCT;

        public SizeSource next() {
            switch (this) {
                case S1_COVER_LP:
                    return S2_VIDEO_SIZE_CALLBACK;
                case S2_VIDEO_SIZE_CALLBACK:
                    return S3_CONTROLLER_STRUCT;
                case S3_CONTROLLER_STRUCT:
                default:
                    return S3_CONTROLLER_STRUCT;
            }
        }
    }

    private SizeSource activeSource = SizeSource.S1_COVER_LP;
    private int consecutiveZeroHits = 0;
    private int consecutiveS1Hits = 0;
    private int consecutiveNonConvergence = 0;
    private boolean l2Activated = false;

    public synchronized SizeSource getActiveSource() {
        return activeSource;
    }

    public synchronized void setActiveSource(SizeSource source) {
        if (source != null) {
            this.activeSource = source;
            this.consecutiveZeroHits = 0;
            this.consecutiveS1Hits = 0;
        }
    }

    public synchronized boolean recordS1Hit() {
        consecutiveZeroHits = 0;
        if (activeSource == SizeSource.S1_COVER_LP) {
            return false;
        }
        consecutiveS1Hits++;
        if (consecutiveS1Hits < S1_RECOVERY_THRESHOLD) {
            return false;
        }
        activeSource = SizeSource.S1_COVER_LP;
        consecutiveS1Hits = 0;
        return true;
    }

    /**
     * Records a size-source observation.
     * @param hit true if a valid video size was obtained, false if zero-hit.
     * @return true if the active size source switched on this observation.
     */
    public synchronized boolean recordSizeObservation(boolean hit) {
        consecutiveS1Hits = 0;
        if (hit) {
            consecutiveZeroHits = 0;
            return false;
        }
        consecutiveZeroHits++;
        if (consecutiveZeroHits >= ZERO_HIT_SWITCH_THRESHOLD) {
            SizeSource next = activeSource.next();
            consecutiveZeroHits = 0;
            if (next != activeSource) {
                activeSource = next;
                return true;
            }
        }
        return false;
    }

    /**
     * Records whether L1 layout application converged.
     * @param converged true if actual layout matched target within tolerance.
     * @return true if L2 was newly activated on this observation.
     */
    public synchronized boolean recordLayoutConvergence(boolean converged) {
        if (converged) {
            consecutiveNonConvergence = 0;
            return false;
        }
        consecutiveNonConvergence++;
        if (!l2Activated && consecutiveNonConvergence >= NON_CONVERGENCE_L2_THRESHOLD) {
            l2Activated = true;
            return true;
        }
        return false;
    }

    public synchronized boolean isL2Activated() {
        return l2Activated;
    }

    public synchronized int getConsecutiveZeroHits() {
        return consecutiveZeroHits;
    }

    public synchronized int getConsecutiveNonConvergence() {
        return consecutiveNonConvergence;
    }
}
