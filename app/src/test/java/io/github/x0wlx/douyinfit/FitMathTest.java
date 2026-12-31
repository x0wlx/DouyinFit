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

    @Test
    public void testHostFitProtectsLetterboxedAndPillarboxedSizes() {
        assertTrue(FitMath.isHostInBoundsFit(1080, 608, 1080, 2400));
        assertTrue(FitMath.isHostInBoundsFit(1920, 1080, 2400, 1080));
        assertTrue(FitMath.isHostInBoundsFit(608, 1080, 2400, 1080));
        assertTrue(FitMath.isHostInBoundsFit(960, 540, 1080, 2400));
        assertNull(FitMath.inferFromHostCoverLayoutParams(1080, 608, 1080, 2400));
    }

    @Test
    public void testHostFitRequiresExplicitInBoundsDimensionsAndSomeFreeSpace() {
        assertFalse(FitMath.isHostInBoundsFit(1080, 2400, 1080, 2400));
        assertFalse(FitMath.isHostInBoundsFit(1081, 608, 1080, 2400));
        assertFalse(FitMath.isHostInBoundsFit(608, 2401, 1080, 2400));
        assertFalse(FitMath.isHostInBoundsFit(-1, 608, 1080, 2400));
        assertFalse(FitMath.isHostInBoundsFit(1080, -2, 1080, 2400));
        assertFalse(FitMath.isHostInBoundsFit(0, 608, 1080, 2400));
        assertFalse(FitMath.isHostInBoundsFit(1080, 608, 1080, 0));
    }

    @Test
    public void testContainerBoundsAfterOrientationChange() {
        assertTrue(FitMath.fitsContainer(1080, 2400, 1080, 2400));
        assertTrue(FitMath.fitsContainer(1080, 608, 1080, 2400));
        assertTrue(FitMath.fitsContainer(608, 1080, 2400, 1080));
        assertFalse(FitMath.fitsContainer(1080, 1920, 2400, 1080));
        assertFalse(FitMath.fitsContainer(1920, 1080, 1080, 2400));
        assertFalse(FitMath.fitsContainer(1080, 0, 1080, 2400));
        assertFalse(FitMath.fitsContainer(1080, 608, -1, 2400));
    }

    @Test
    public void testS1RejectsTransitionalLayoutsOnEitherAxis() {
        assertNull(FitMath.inferFromHostCoverLayoutParams(1350, 1200, 1080, 2400));
        assertNull(FitMath.inferFromHostCoverLayoutParams(720, 2700, 1080, 2400));
        assertNull(FitMath.inferFromHostCoverLayoutParams(1080, 1920, 2400, 1080));
        assertNull(FitMath.inferFromHostCoverLayoutParams(1920, 1080, 1080, 2400));
    }

    @Test
    public void testS1CoverScaleBoundaries() {
        assertNull(FitMath.inferFromHostCoverLayoutParams(1030, 1000, 1000, 1000));
        assertNotNull(FitMath.inferFromHostCoverLayoutParams(1031, 980, 1000, 1000));
        assertNotNull(FitMath.inferFromHostCoverLayoutParams(980, 1031, 1000, 1000));
        assertNull(FitMath.inferFromHostCoverLayoutParams(1031, 979, 1000, 1000));
        assertNull(FitMath.inferFromHostCoverLayoutParams(979, 1031, 1000, 1000));
    }

    @Test
    public void testS1RejectsInvalidDimensionsAndExtremeAspects() {
        assertNull(FitMath.inferFromHostCoverLayoutParams(1350, 2400, 0, 2400));
        assertNull(FitMath.inferFromHostCoverLayoutParams(-1, 2700, 1080, 2400));
        assertNull(FitMath.inferFromHostCoverLayoutParams(5001, 1000, 1000, 1000));
        assertNull(FitMath.inferFromHostCoverLayoutParams(1000, 5001, 1000, 1000));
    }

    @Test
    public void testResetCoverScaleWithOrWithoutCenteringTranslation() {
        assertTrue(FitMath.shouldResetTextureTransform(scaleMatrix(1.25f, 1f)));
        assertTrue(FitMath.shouldResetTextureTransform(scaleMatrix(1f, 1.25f)));
        assertTrue(FitMath.shouldResetTextureTransform(new float[] {
                1.25f, 0f, -135f,
                0f, 1.25f, -300f,
                0f, 0f, 1f
        }));
    }

    @Test
    public void testPreserveIdentityTranslationAndLetterbox() {
        assertFalse(FitMath.shouldResetTextureTransform(scaleMatrix(1f, 1f)));
        float[] translation = scaleMatrix(1f, 1f);
        translation[2] = 100f;
        assertFalse(FitMath.shouldResetTextureTransform(translation));
        assertFalse(FitMath.shouldResetTextureTransform(scaleMatrix(1f, 0.5625f)));
        assertFalse(FitMath.shouldResetTextureTransform(scaleMatrix(1.25f, 0.97f)));
        assertFalse(FitMath.shouldResetTextureTransform(scaleMatrix(0.97f, 1.25f)));
        assertFalse(FitMath.shouldResetTextureTransform(scaleMatrix(1.03f, 1f)));
        assertTrue(FitMath.shouldResetTextureTransform(scaleMatrix(0.98f, 1.031f)));
    }

    @Test
    public void testPreserveQuarterTurnsAndMirroring() {
        assertFalse(FitMath.shouldResetTextureTransform(new float[] {
                0f, -1f, 1080f,
                1f, 0f, 0f,
                0f, 0f, 1f
        }));
        assertFalse(FitMath.shouldResetTextureTransform(new float[] {
                0f, 1f, 0f,
                -1f, 0f, 1920f,
                0f, 0f, 1f
        }));
        assertFalse(FitMath.shouldResetTextureTransform(scaleMatrix(-1f, 1.25f)));
        assertFalse(FitMath.shouldResetTextureTransform(scaleMatrix(1.25f, -1f)));
        assertFalse(FitMath.shouldResetTextureTransform(scaleMatrix(-1.25f, -1.25f)));
    }

    @Test
    public void testSkewToleranceOnBothAxes() {
        float[] matrix = scaleMatrix(1.25f, 1f);
        matrix[1] = 0.0009f;
        matrix[3] = -0.0009f;
        assertTrue(FitMath.shouldResetTextureTransform(matrix));
        matrix[1] = -0.001f;
        assertFalse(FitMath.shouldResetTextureTransform(matrix));
        matrix[1] = 0f;
        matrix[3] = 0.001f;
        assertFalse(FitMath.shouldResetTextureTransform(matrix));
    }

    @Test
    public void testPreservePerspectiveEvenWithCoverScale() {
        float[] matrix = scaleMatrix(1.25f, 1f);
        matrix[6] = 0.0001f;
        assertFalse(FitMath.shouldResetTextureTransform(matrix));
        matrix[6] = 0f;
        matrix[7] = -0.0001f;
        assertFalse(FitMath.shouldResetTextureTransform(matrix));
        matrix[7] = 0f;
        matrix[8] = 2f;
        assertFalse(FitMath.shouldResetTextureTransform(matrix));
    }

    @Test
    public void testPreserveMalformedAndNonFiniteMatrices() {
        assertFalse(FitMath.shouldResetTextureTransform(null));
        assertFalse(FitMath.shouldResetTextureTransform(new float[8]));
        assertFalse(FitMath.shouldResetTextureTransform(new float[10]));
        for (int index = 0; index < 9; index++) {
            float[] matrix = scaleMatrix(1.25f, 1.25f);
            matrix[index] = Float.NaN;
            assertFalse(FitMath.shouldResetTextureTransform(matrix));
            matrix[index] = Float.POSITIVE_INFINITY;
            assertFalse(FitMath.shouldResetTextureTransform(matrix));
        }
    }

    @Test
    public void landscapeFullscreenFitsBothCoverAxesAndNativeSizes() {
        assertCoverAndNativeFit(2400, 1080, 2400, 1350, 1920, 1080, 1920, 1080);
        assertCoverAndNativeFit(2400, 1080, 2520, 1080, 2520, 1080, 2400, 1029);
        assertCoverAndNativeFit(2400, 1080, 2400, 1800, 1440, 1080, 1440, 1080);
        assertCoverAndNativeFit(2400, 1080, 2400, 4267, 1080, 1920, 608, 1080);
    }

    @Test
    public void portraitPlaybackDoesNotDoubleRoundWideCover() {
        assertCoverAndNativeFit(1080, 2400, 4267, 2400, 1920, 1080, 1080, 608);
        assertCoverAndNativeFit(1080, 2400, 5600, 2400, 2520, 1080, 1080, 463);
        // An off-ratio source outside the integer rounding interval retains its own aspect.
        FitMath.VideoSpec other = FitMath.inferFromHostCoverLayoutParams(4268, 2400, 1080, 2400);
        assertEquals(4268f / 2400f, FitMath.computeDisplayAspect(other), 0f);
    }

    private static void assertCoverAndNativeFit(int cw, int ch, int coverW, int coverH,
                                                int nativeW, int nativeH, int expectedW, int expectedH) {
        FitMath.VideoSpec cover = FitMath.inferFromHostCoverLayoutParams(coverW, coverH, cw, ch);
        assertNotNull(cover);
        assertEquals(coverW, cover.width);
        assertEquals(coverH, cover.height);
        for (FitMath.VideoSpec spec : new FitMath.VideoSpec[]{cover, new FitMath.VideoSpec(nativeW, nativeH)}) {
            FitMath.FitResult target = FitMath.computeTargetSize(cw, ch, spec);
            assertEquals(expectedW, target.width);
            assertEquals(expectedH, target.height);
            assertFalse(target.snapped);
            assertTrue(FitMath.isHostInBoundsFit(target.width, target.height, cw, ch));
            assertNull(FitMath.inferFromHostCoverLayoutParams(target.width, target.height, cw, ch));
            assertTrue(Math.abs((long) target.width * nativeH - (long) target.height * nativeW)
                    <= Math.max(nativeW, nativeH) / 2L);
        }
    }

    @Test
    public void fullContainerDimensionsAloneDoNotProveVideoAspect() {
        assertNull(FitMath.inferFromHostCoverLayoutParams(2400, 1080, 2400, 1080));
        assertNull(FitMath.computeTargetSize(2400, 1080, null));
        assertTrue(FitMath.computeTargetSize(2400, 1080, new FitMath.VideoSpec(2400, 1080)).snapped);
    }

    @Test
    public void quarterTurnMetadataAndSarUseDisplayAxes() {
        for (int rotation : new int[]{90, 270, -90, 450}) {
            FitMath.VideoSpec rotated = new FitMath.VideoSpec(1920, 1080, rotation, 1f);
            FitMath.FitResult target = FitMath.computeTargetSize(2400, 1080, rotated);
            assertEquals(608, target.width);
            assertEquals(1080, target.height);
            FitMath.VideoSpec anamorphic = new FitMath.VideoSpec(720, 720, rotation, 4f / 3f);
            assertEquals(810, FitMath.computeTargetSize(2400, 1080, anamorphic).width);
        }
    }

    @Test
    public void resetOnlyScalesThatFillTheCurrentFitRectangle() {
        assertTrue(FitMath.shouldResetTextureTransform(scaleMatrix(1.25f, 1f), 1920, 1080, 2400, 1080));
        assertTrue(FitMath.shouldResetTextureTransform(scaleMatrix(1f, 2400f / 608f), 1080, 608, 1080, 2400));
        float[] centered = scaleMatrix(1.25f, 1.25f);
        centered[2] = -240f;
        centered[5] = -135f;
        assertTrue(FitMath.shouldResetTextureTransform(centered, 1920, 1080, 2400, 1080));
        centered[2] += 80f;
        assertFalse(FitMath.shouldResetTextureTransform(centered, 1920, 1080, 2400, 1080));
        assertFalse(FitMath.shouldResetTextureTransform(scaleMatrix(1.25f, 1.12f), 1920, 1080, 2400, 1080));
        assertFalse(FitMath.shouldResetTextureTransform(scaleMatrix(1.5f, 1.5f), 1920, 1080, 2400, 1080));
        assertFalse(FitMath.shouldResetTextureTransform(scaleMatrix(1.25f, 1f), 2400, 1080, 2400, 1080));
        assertFalse(FitMath.shouldResetTextureTransform(scaleMatrix(1.25f, 1f), 1080, 1920, 2400, 1080));
    }

    @Test
    public void preserveRotationsAndCenteredFitEvenWithActiveOverride() {
        for (float sign : new float[]{-1f, 1f}) {
            float[] quarterTurn = {0, sign * 1.25f, 540, -sign * 1.25f, 0, 960, 0, 0, 1};
            assertFalse(FitMath.shouldResetTextureTransform(quarterTurn, 1920, 1080, 2400, 1080));
            float[] slightRotation = scaleMatrix(1.25f, 1.25f);
            slightRotation[1] = sign * 0.0001f;
            slightRotation[3] = -slightRotation[1];
            assertFalse(FitMath.shouldResetTextureTransform(slightRotation, 1920, 1080, 2400, 1080));
        }
        float[] centeredFit = {0.8f, 0, 240, 0, 1, 0, 0, 0, 1};
        assertFalse(FitMath.shouldResetTextureTransform(centeredFit, 1920, 1080, 2400, 1080));
    }

    @Test
    public void centeredTextureCoverRecoversWideAndTallAspectWithoutAnLpSource() {
        float[] wide = centered(2408f * 16f / 9f / 1080f, 1f, 1080, 2408);
        FitMath.VideoSpec video = FitMath.inferFromTextureCoverTransform(wide, 1080, 2408);
        assertNotNull(video);
        assertEquals(16f / 9f, FitMath.computeDisplayAspect(video), 0.00001f);
        FitMath.FitResult target = FitMath.computeTargetSize(1080, 2408, video);
        assertEquals(1080, target.width);
        assertEquals(608, target.height);
        FitMath.VideoSpec tall = FitMath.inferFromTextureCoverTransform(centered(1f, 1.25f, 1080, 2400), 1080, 2400);
        assertEquals(1080, tall.width);
        assertEquals(3000, tall.height);
        assertEquals(864, FitMath.computeTargetSize(1080, 2400, tall).width);
        FitMath.VideoSpec both = FitMath.inferFromTextureCoverTransform(centered(1.5f, 1.25f, 1000, 1000), 1000, 1000);
        assertEquals(1.2f, FitMath.computeDisplayAspect(both), 0.00001f);
    }

    @Test
    public void textureCoverRequiresFiniteStrictlyAxisAlignedAndCenteredTransform() {
        assertNull(FitMath.inferFromTextureCoverTransform(null, 1080, 2408));
        assertNull(FitMath.inferFromTextureCoverTransform(new float[8], 1080, 2408));
        float[] base = centered(1.25f, 1f, 1080, 2408);
        assertNull(FitMath.inferFromTextureCoverTransform(base, 0, 2408));
        assertNull(FitMath.inferFromTextureCoverTransform(base, 1080, -1));
        for (int index = 0; index < 9; index++) {
            float[] invalid = base.clone();
            invalid[index] = Float.NaN;
            assertNull(FitMath.inferFromTextureCoverTransform(invalid, 1080, 2408));
            invalid[index] = Float.POSITIVE_INFINITY;
            assertNull(FitMath.inferFromTextureCoverTransform(invalid, 1080, 2408));
        }
        for (int index : new int[]{1, 3, 6, 7, 8}) {
            float[] invalid = base.clone();
            invalid[index] += 0.0001f;
            assertNull(FitMath.inferFromTextureCoverTransform(invalid, 1080, 2408));
        }
        for (int index : new int[]{2, 5}) {
            float[] shifted = base.clone();
            shifted[index] += 2f;
            assertNotNull(FitMath.inferFromTextureCoverTransform(shifted, 1080, 2408));
            shifted[index] += 1f;
            assertNull(FitMath.inferFromTextureCoverTransform(shifted, 1080, 2408));
        }
        assertNull(FitMath.inferFromTextureCoverTransform(scaleMatrix(1.25f, 1f), 1080, 2408));
        assertNull(FitMath.inferFromTextureCoverTransform(centered(-1.25f, 1f, 1080, 2408), 1080, 2408));
    }

    @Test
    public void textureInferenceChecksContinuousScaleAndAspectBeforePixelRounding() {
        for (float[] matrix : new float[][]{centered(1.031f, 0.98f, 1000, 1000), centered(0.98f, 1.031f, 1000, 1000),
                centered(5f, 1f, 1000, 1000), centered(1f, 5f, 1000, 1000)}) {
            assertNotNull(FitMath.inferFromTextureCoverTransform(matrix, 1000, 1000));
        }
        for (float[] matrix : new float[][]{centered(1.03f, 1f, 1000, 1000), centered(1f, 1.03f, 1000, 1000),
                centered(1.1f, 0.979f, 1000, 1000), centered(0.979f, 1.1f, 1000, 1000),
                centered(5.0001f, 1f, 1000, 1000), centered(1f, 5.0001f, 1000, 1000)}) {
            assertNull(FitMath.inferFromTextureCoverTransform(matrix, 1000, 1000));
        }
    }

    @Test
    public void textureFallbackRequiresFullLayoutAndProtectsHostLandscapeFit() {
        assertTrue(FitMath.isFullContainerLayout(-1, -1, 1080, 2408));
        assertTrue(FitMath.isFullContainerLayout(-1, 2408, 1080, 2408));
        assertTrue(FitMath.isFullContainerLayout(1078, 2410, 1080, 2408));
        assertFalse(FitMath.isFullContainerLayout(1080, 2405, 1080, 2408));
        assertFalse(FitMath.isFullContainerLayout(1080, 691, 1080, 2408));
        assertFalse(FitMath.isFullContainerLayout(-2, -1, 1080, 2408));
        assertFalse(FitMath.isFullContainerLayout(-1, -1, 0, 2408));
        assertTrue(FitMath.isHostInBoundsFit(1080, 691, 1080, 2408));
    }

    private static float[] centered(float scaleX, float scaleY, int width, int height) {
        float[] values = scaleMatrix(scaleX, scaleY);
        values[2] = (1f - scaleX) * width / 2f;
        values[5] = (1f - scaleY) * height / 2f;
        return values;
    }

    private static float[] scaleMatrix(float scaleX, float scaleY) {
        return new float[] {
                scaleX, 0f, 0f,
                0f, scaleY, 0f,
                0f, 0f, 1f
        };
    }
}
