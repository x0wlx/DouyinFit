package io.github.x0wlx.douyinfit;

import org.junit.Test;

import static org.junit.Assert.*;

public class VideoBindingTest {
    private static final FitMath.VideoSpec WIDE = new FitMath.VideoSpec(1920, 1080);
    private static final FitMath.VideoSpec PORTRAIT = new FitMath.VideoSpec(1080, 1920);

    private static VideoBinding portraitBinding() {
        VideoBinding state = new VideoBinding();
        state.setVideoSpec(PORTRAIT, "S1", 1000L);
        state.recordTarget(FitMath.computeTargetSize(1080, 2400, PORTRAIT), 1080, 2400, 1010L);
        return state;
    }

    @Test
    public void hostLandscapeFitEndsPortraitBindingBeforeAnyLaterCallback() {
        VideoBinding state = portraitBinding();
        state.pendingS1Spec = new FitMath.VideoSpec(1350, 2400);
        state.pendingS1TimestampMs = 1020L;
        long oldGeneration = state.bindingGeneration;
        assertTrue(state.hasCurrentTarget(1080, 2400));
        assertTrue(state.shouldYieldToHost(1080, 608, 1080, 2400, true));
        assertTrue(state.shouldYieldToHost(1080, 608, 1080, 2400, false));
        assertTrue(state.yieldsToLayout(1080, 608, 1080, 2400));
        state.reset(1100L);
        assertFalse(state.activeCoverOverride);
        assertFalse(state.hasCurrentTarget(1080, 2400));
        assertEquals(0, state.lastTargetW);
        assertEquals(0, state.lastTargetH);
        assertEquals(0, state.lastContainerW);
        assertEquals(0, state.lastContainerH);
        assertEquals(0L, state.lastApplyTimeMs);
        assertNull(state.videoSpec);
        assertNull(state.sizeSource);
        assertNull(state.pendingS1Spec);
        assertEquals(0L, state.videoSpecTimestampMs);
        assertEquals(0L, state.pendingS1TimestampMs);
        assertEquals(oldGeneration + 1, state.bindingGeneration);
        assertFalse(state.acceptGlobal(PORTRAIT, 1099L, 1110L));
        assertFalse(state.acceptGlobal(PORTRAIT, 1100L, 1110L));
        assertNull(FitMath.computeTargetSize(1080, 2400, state.videoSpec));
    }

    @Test
    public void hostRequestAndInternalLayoutEchoHaveDifferentOwnership() {
        VideoBinding state = portraitBinding();
        assertFalse(state.shouldYieldToHost(1080, 1920, 1080, 2400, false));
        assertTrue(state.shouldYieldToHost(1080, 1920, 1080, 2400, true));
        assertTrue(state.shouldYieldToHost(1080, 1919, 1080, 2400, false));
        assertFalse(state.yieldsToLayout(1080, 1919, 1080, 2400));
        assertFalse(state.yieldsToLayout(1080, 2400, 1080, 2400));
        assertFalse(state.yieldsToLayout(608, 1080, 2400, 1080));
    }

    @Test
    public void newSourceOrContainerInvalidatesOldTransformAndLeafLayoutTarget() {
        VideoBinding state = portraitBinding();
        assertFalse(state.hasCurrentTarget(2400, 1080));
        assertFalse(state.sameVideoSize(WIDE));
        state.setVideoSpec(WIDE, "S2", 1050L);
        assertFalse(state.hasCurrentTarget(1080, 2400));
        assertTrue(state.ownsTarget(1080, 1920));
        state.recordTarget(FitMath.computeTargetSize(1080, 2400, WIDE), 1080, 2400, 1060L);
        assertTrue(state.hasCurrentTarget(1080, 2400));
        assertEquals(608, state.lastTargetH);
        assertTrue(state.sameVideoSize(new FitMath.VideoSpec(1920, 1080)));
        assertFalse(state.sameVideoSize(new FitMath.VideoSpec(1920, 1080, 90, 1f)));
        assertFalse(state.sameVideoSize(new FitMath.VideoSpec(1920, 1080, 0, 1.2f)));
        assertFalse(state.acceptGlobal(PORTRAIT, 1070L, 1080L));
        assertSame(WIDE, state.videoSpec);
    }

    @Test
    public void lateBoundCallbackAndQueuedRecheckCannotResurrectPreviousVideo() {
        VideoBinding state = portraitBinding();
        long generation = state.bindingGeneration;
        assertTrue(state.acceptsBoundCallback(generation, PORTRAIT, 1100L));
        state.setVideoSpec(WIDE, "S2", 1120L);
        assertFalse(state.acceptsBoundCallback(generation, PORTRAIT, 1100L));
        assertFalse(state.acceptsBoundCallback(generation, WIDE, 1119L));
        assertTrue(state.isCurrentCallback(generation, WIDE));
        state.setVideoSpec(PORTRAIT, "S1", 1150L);
        assertFalse(state.isCurrentCallback(generation, WIDE));
        state.reset(1200L);
        assertFalse(state.acceptsBoundCallback(generation, PORTRAIT, 1100L));
        assertFalse(state.isCurrentCallback(generation, WIDE));
    }

    @Test
    public void textureEvidenceRejectsOlderCallbacksButNeverOverridesHostLandscapeFit() {
        VideoBinding binding = new VideoBinding();
        binding.setVideoSpec(WIDE, VideoBinding.S1_TX, 1000L);
        long generation = binding.bindingGeneration;
        assertFalse(binding.acceptsBoundCallback(generation, null, 999L));
        assertTrue(binding.acceptsBoundCallback(generation, WIDE, 1001L));
        assertFalse(binding.shouldYieldToHost(1079, 2408, 1080, 2408, false));
        assertTrue(binding.shouldYieldToHost(1079, 2408, 1080, 2408, true));
        assertTrue(binding.shouldYieldToHost(1080, 691, 1080, 2408, true));
        assertTrue(binding.shouldYieldToHost(1080, 691, 1080, 2408, false));
        binding.reset(1002L);
        assertFalse(binding.isCurrentCallback(generation, WIDE));
    }

    @Test
    public void oldGeometryCannotCommitAfterNewSizeArrives() {
        VideoBinding state = portraitBinding();
        FitMath.FitResult oldTarget = FitMath.computeTargetSize(2400, 1080, state.videoSpec);
        state.setVideoSpec(WIDE, "S2", 1100L);
        assertFalse(state.recordTarget(oldTarget, 2400, 1080, 1101L));
        assertFalse(state.hasCurrentTarget(2400, 1080));
        assertTrue(state.recordTarget(FitMath.computeTargetSize(2400, 1080, WIDE), 2400, 1080, 1102L));
        assertEquals(1920, state.lastTargetW);
        assertEquals(1080, state.lastTargetH);
    }

    @Test
    public void globalOfferSignalRejectsInvalidAndOutOfOrderSamplesWithoutLosingLatest() {
        VideoBinding.GlobalHint hint = new VideoBinding.GlobalHint();
        assertFalse(hint.offer(null, 1000L));
        assertFalse(hint.offer(new FitMath.VideoSpec(0, 1), 1000L));
        assertFalse(hint.offer(WIDE, 0L));
        assertTrue(hint.isEmpty());
        assertTrue(hint.offer(WIDE, 1000L));
        assertFalse(hint.offer(PORTRAIT, 999L));
        assertSame(WIDE, hint.claim(new VideoBinding(), 1100L));
        assertFalse(hint.offer(WIDE, 990L));
        assertTrue(hint.offer(PORTRAIT, 1000L));
        assertSame(PORTRAIT, hint.claim(new VideoBinding(), 1101L));
    }

    @Test
    public void rejectedClaimAndUnboundExpiryHaveDistinctOutcomes() {
        VideoBinding.GlobalHint hint = new VideoBinding.GlobalHint();
        VideoBinding binding = new VideoBinding();
        binding.reset(1050L);
        assertTrue(hint.offer(WIDE, 1000L));
        assertNull(hint.claim(binding, 1100L));
        assertFalse(hint.isEmpty());
        assertNull(hint.claim(binding, 3500L));
        assertFalse(hint.isEmpty());
        assertNull(hint.claim(binding, 3501L));
        assertTrue(hint.isEmpty());
        assertNull(binding.videoSpec);
    }

    @Test
    public void oneGlobalCallbackCannotLeakToTwoRenderViews() {
        VideoBinding.GlobalHint hint = new VideoBinding.GlobalHint();
        VideoBinding first = new VideoBinding();
        VideoBinding second = new VideoBinding();
        hint.offer(WIDE, 2000L);
        hint.offer(PORTRAIT, 1900L); // Older callback returned late.
        assertNull(hint.claim(portraitBinding(), 2050L));
        assertFalse(hint.isEmpty());
        assertSame(WIDE, hint.claim(first, 2100L));
        assertEquals(2000L, first.videoSpecTimestampMs);
        assertTrue(hint.isEmpty());
        assertNull(hint.claim(second, 2101L));
        assertNull(second.videoSpec);
        hint.offer(PORTRAIT, 1800L);
        assertTrue(hint.isEmpty());
        hint.offer(PORTRAIT, 2200L);
        assertNull(hint.claim(second, 4701L));
        assertTrue(hint.isEmpty());
    }

    @Test
    public void globalTtlStartsAtCallbackAndExpiresEvenWithoutAnotherSizeLookup() {
        VideoBinding state = new VideoBinding();
        assertTrue(state.acceptGlobal(WIDE, 1000L, 3400L));
        state.recordTarget(FitMath.computeTargetSize(1080, 2400, WIDE), 1080, 2400, 3400L);
        assertFalse(state.expireGlobal(3500L));
        assertTrue(state.hasCurrentTarget(1080, 2400));
        assertFalse(state.acceptGlobal(PORTRAIT, 3499L, 3500L));
        assertTrue(state.expireGlobal(3501L));
        assertFalse(state.hasCurrentTarget(1080, 2400));
        assertNull(state.videoSpec);
        assertFalse(state.acceptGlobal(PORTRAIT, 3499L, 3502L));
        assertTrue(state.acceptGlobal(PORTRAIT, 3503L, 3504L));
        state.setVideoSpec(WIDE, "S2", 3600L);
        assertFalse(state.expireGlobal(100000L));
        assertSame(WIDE, state.videoSpec);
    }

    @Test
    public void globalHintsRejectFutureInvalidAndStaleSamples() {
        VideoBinding state = new VideoBinding();
        assertFalse(state.acceptGlobal(null, 1000L, 1001L));
        assertFalse(state.acceptGlobal(new FitMath.VideoSpec(0, 1080), 1000L, 1001L));
        assertFalse(state.acceptGlobal(WIDE, 0L, 1000L));
        assertFalse(state.acceptGlobal(WIDE, 1100L, 1000L));
        assertFalse(state.acceptGlobal(WIDE, 1000L, 3501L));
        assertFalse(VideoBinding.isFresh(1000L, 1000L, 0L));
        assertNull(state.videoSpec);
    }

    @Test
    public void pendingCoverIsSingleUseAndRevalidatedAfterRotation() {
        VideoBinding state = new VideoBinding();
        state.pendingS1Spec = new FitMath.VideoSpec(4267, 2400);
        state.pendingS1TimestampMs = 1000L;
        FitMath.VideoSpec spec = state.takePending(1080, 2400, 4000L);
        assertEquals(608, FitMath.computeTargetSize(1080, 2400, spec).height);
        assertNull(state.takePending(1080, 2400, 4000L));
        state.pendingS1Spec = new FitMath.VideoSpec(1350, 2400);
        state.pendingS1TimestampMs = 1000L;
        assertNull(state.takePending(2400, 1080, 2000L));
        state.pendingS1Spec = new FitMath.VideoSpec(1350, 2400);
        state.pendingS1TimestampMs = 1000L;
        assertNull(state.takePending(1080, 2400, 4001L));
        assertEquals(0L, state.pendingS1TimestampMs);
    }
}
