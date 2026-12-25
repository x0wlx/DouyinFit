package io.github.x0wlx.douyinfit;

import org.junit.Test;

import static org.junit.Assert.*;

public class FitMathTest {

    @Test
    public void testPortraitVideoFitWidthLetterbox() {
        // 9:16 video (1080x1920) on 20:9 screen (1080x2400) -> fit-width 1080x1920
        FitMath.VideoSpec spec = new FitMath.VideoSpec(1080, 1920);
        FitMath.FitResult res = FitMath.computeTargetSize(1080, 2400, spec);
        assertNotNull(res);
        assertFalse(res.snapped);
        assertEquals(1080, res.width);
        assertEquals(1920, res.height);
    }

    @Test
    public void testLandscapeVideoInPortraitContainerFitWidth() {
        // 16:9 video (1920x1080) in portrait container (1080x2400) -> fit-width 1080x608
        FitMath.VideoSpec spec = new FitMath.VideoSpec(1920, 1080);
        FitMath.FitResult res = FitMath.computeTargetSize(1080, 2400, spec);
        assertNotNull(res);
        assertFalse(res.snapped);
        assertEquals(1080, res.width);
        assertEquals(608, res.height);
    }

    @Test
    public void testLandscapeVideoInLandscapeFullscreenFitHeightForSubtitles() {
        // 16:9 video (1920x1080) in 20:9 landscape fullscreen (2400x1080) -> fit-height 1920x1080
        FitMath.VideoSpec spec = new FitMath.VideoSpec(1920, 1080);
        FitMath.FitResult res = FitMath.computeTargetSize(2400, 1080, spec);
        assertNotNull(res);
        assertFalse(res.snapped);
        assertEquals(1920, res.width);
        assertEquals(1080, res.height);
    }

    @Test
    public void testMicroDifferenceSnapWithin1_5Percent() {
        // Container 1080x1920 (aspect 0.5625), video 1080x1940 (aspect ~0.5567, diff ~1.03% <= 1.5%)
        FitMath.VideoSpec spec = new FitMath.VideoSpec(1080, 1940);
        FitMath.FitResult res = FitMath.computeTargetSize(1080, 1920, spec);
        assertNotNull(res);
        assertTrue(res.snapped);
        assertEquals(1080, res.width);
        assertEquals(1920, res.height);
    }

    @Test
    public void testRotationAndSarCorrection() {
        // 1920x1080 rotated 90 degrees -> portrait 1080x1920
        FitMath.VideoSpec rotated = new FitMath.VideoSpec(1920, 1080, 90, 1.0f);
        assertEquals(1080f / 1920f, FitMath.computeDisplayAspect(rotated), 0.001f);

        // SAR 4:3 on 720x720 -> effective 960x720 (4:3)
        FitMath.VideoSpec sarSpec = new FitMath.VideoSpec(720, 720, 0, 4f / 3f);
        assertEquals(4f / 3f, FitMath.computeDisplayAspect(sarSpec), 0.001f);
    }

    @Test
    public void testS1OversizeCoverInference() {
        // Host sets 1350x2400 in 1080x2400 container -> S1 infers 1350x2400 (9:16)
        FitMath.VideoSpec inferred = FitMath.inferFromHostCoverLayoutParams(1350, 2400, 1080, 2400);
        assertNotNull(inferred);
        assertEquals(1350, inferred.width);
        assertEquals(2400, inferred.height);

        // Normal matching size should not trigger S1 oversize inference
        assertNull(FitMath.inferFromHostCoverLayoutParams(1080, 2400, 1080, 2400));
    }

    @Test
    public void testConvergenceIdempotency() {
        assertTrue(FitMath.isConverged(1080, 1920, 1080, 1922));
        assertFalse(FitMath.isConverged(1080, 1920, 1080, 1925));
    }
}
