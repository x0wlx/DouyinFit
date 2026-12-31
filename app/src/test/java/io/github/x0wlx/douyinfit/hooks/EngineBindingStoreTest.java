package io.github.x0wlx.douyinfit.hooks;

import io.github.x0wlx.douyinfit.FitMath;
import io.github.x0wlx.douyinfit.FitMath.VideoSpec;
import io.github.x0wlx.douyinfit.VideoBinding;
import io.github.x0wlx.douyinfit.healing.StructureMatcher;
import io.github.x0wlx.douyinfit.healing.StructureMatcher.EngineMethod;
import io.github.x0wlx.douyinfit.hooks.EngineBindingStore.Route;

import org.junit.Test;

import java.lang.ref.Reference;
import java.lang.ref.WeakReference;
import java.lang.reflect.Method;

import static org.junit.Assert.*;

public class EngineBindingStoreTest {
    private static final VideoSpec WIDE = new VideoSpec(1920, 1080);
    private static final VideoSpec TALL = new VideoSpec(1080, 1920);

    private final EngineBindingStore<VideoBinding> store = new EngineBindingStore<>(VideoBinding::releaseEngine);
    private final VideoBinding first = new VideoBinding();
    private final VideoBinding second = new VideoBinding();
    private final Object holder = new Object();
    private final Object surface = new Object();
    private final Object engine = new Object();

    @Test
    public void preRenderIsPrivateUntilEitherSurfaceAliasBinds() {
        assertTrue(store.record(engine, WIDE, 1000));
        assertEquals(Route.PENDING, store.route(engine, true, null, null, WIDE));
        assertNull(store.register(first, holder, surface));
        assertNull(store.engineFor(first));
        assertSame(first, store.bindSurface(engine, surface));
        assertSame(engine, store.engineFor(first));
        assertSame(first, store.viewFor(engine));
        assertSame(WIDE, store.latest(engine).spec);
        assertEquals(1000, store.latest(engine).receivedMs);
        EngineBindingStore.Sample sample = store.latest(engine);
        assertTrue(first.commitBoundSize(EngineBindingStore.bindingSize(engine, sample), sample.receivedMs));
        assertEquals("S2", first.sizeSource);
        assertEquals(1000L, first.videoSpecTimestampMs);
        assertEquals(608, FitMath.computeTargetSize(1080, 2408, first.videoSpec).height);
        assertSame(first, store.bindSurface(engine, holder));
        assertEquals(0, first.bindingGeneration);
        assertSame(WIDE, store.latest(engine).spec);
        assertNull(store.engineFor(second));
        assertEquals(Route.BOUND, store.route(engine, true, first, first, WIDE));
    }

    @Test
    public void directViewCanProbeBeforeFirstCallbackAndCacheTakesPrecedenceThereafter() {
        Object controller = new Object() {
            public int getVideoWidth() { return 720; }
            public int getVideoHeight() { return 1280; }
        };
        store.bindView(controller, first);
        Object bound = store.engineFor(first);
        VideoSpec probed = EngineBindingStore.bindingSize(bound, store.latest(bound));
        assertEquals(720, probed.width);
        assertEquals(1280, probed.height);
        assertTrue(first.commitBoundSize(probed, 900));
        first.pendingS1Spec = TALL;
        store.record(controller, WIDE, 1000);
        assertSame(WIDE, EngineBindingStore.bindingSize(bound, store.latest(bound)));
        assertTrue(first.commitBoundSize(WIDE, 1000));
        assertNull(first.pendingS1Spec);
        assertFalse(first.commitBoundSize(new VideoSpec(1920, 1080), 1010));
        assertTrue(first.isCurrentCallback(0, WIDE));
        assertNull(EngineBindingStore.bindingSize(engine, null));
    }

    @Test
    public void surfaceBeforeLayoutConnectsOnceAndOnlyToMostRecentOutput() {
        Object obsolete = new Object();
        assertNull(store.bindSurface(engine, obsolete));
        assertNull(store.bindSurface(engine, surface));
        assertTrue(store.record(engine, TALL, 1000));
        assertNull(store.register(second, null, obsolete));
        assertSame(engine, store.register(first, holder, surface));
        assertNull(store.register(first, holder, surface));
        assertSame(TALL, store.latest(engine).spec);
        assertSame(first, store.viewFor(engine));
        assertNull(store.engineFor(second));
    }

    @Test
    public void competingPendingHolderAndSurfaceCannotReattachAnOlderPlayer() {
        Object newer = new Object();
        store.bindSurface(engine, holder);
        store.bindSurface(newer, surface);
        assertSame(newer, store.register(first, holder, surface));
        assertNull(store.register(first, holder, surface));
        assertNull(store.viewFor(engine));
        assertSame(newer, store.engineFor(first));
        store.bindSurface(engine, new Object());
        store.bindView(newer, second);
        assertNull(store.engineFor(first));
        assertSame(newer, store.engineFor(second));
    }

    @Test
    public void rebindingEitherSideRevokesOldPostsSamplesAndReverseLookups() {
        store.bindView(engine, first);
        store.record(engine, WIDE, 1100);
        first.setVideoSpec(WIDE, "S2", 1100);
        long original = first.bindingGeneration;
        assertTrue(first.recordTarget(FitMath.computeTargetSize(1080, 2408, WIDE), 1080, 2408, 1101));
        Object replacement = new Object();
        store.record(replacement, TALL, 1120);
        store.bindView(replacement, first);
        assertNull(store.viewFor(engine));
        assertNull(store.latest(engine));
        assertNull(first.videoSpec);
        assertFalse(first.isCurrentCallback(original, WIDE));
        assertFalse(first.hasCurrentTarget(1080, 2408));
        assertTrue(first.ownsTarget(1080, 608));
        assertSame(TALL, store.latest(replacement).spec);
        assertSame(replacement, store.engineFor(first));
        assertEquals(Route.STALE, store.route(engine, true, first, first, WIDE));
        store.record(engine, WIDE, 1150);
        assertEquals(Route.STALE, store.route(engine, true, null, first, WIDE));
        store.bindView(replacement, second);
        assertNull(store.engineFor(first));
        assertNull(store.latest(replacement));
        assertSame(second, store.viewFor(replacement));
        assertSame(replacement, store.engineFor(second));
    }

    @Test
    public void newPlayerDoesNotInheritPendingOrTextureEvidenceFromRecycledView() {
        store.bindView(engine, first);
        first.setVideoSpec(TALL, VideoBinding.S1_TX, 1500);
        first.pendingS1Spec = TALL;
        first.pendingS1TimestampMs = 1500;
        long generation = first.bindingGeneration;
        Object next = new Object();
        store.record(next, WIDE, 1400);
        store.bindView(next, first);
        assertNull(first.pendingS1Spec);
        assertNull(first.videoSpec);
        assertFalse(first.isCurrentCallback(generation, TALL));
        EngineBindingStore.Sample sample = store.latest(next);
        assertTrue(first.acceptsBoundCallback(first.bindingGeneration, null, sample.receivedMs));
        assertTrue(first.commitBoundSize(sample.spec, sample.receivedMs));
        assertSame(WIDE, first.videoSpec);
        assertTrue(first.shouldYieldToHost(1080, 691, 1080, 2408, true));
    }

    @Test
    public void nestedCallbacksCannotOverrideNewerGeometryOrFeedTheGlobalHint() {
        store.bindView(engine, first);
        assertTrue(store.record(engine, TALL, 2000));
        assertFalse(store.record(engine, WIDE, 1999));
        assertTrue(store.record(engine, WIDE, 2000));
        assertEquals(Route.STALE, store.route(engine, true, first, first, TALL));
        assertEquals(Route.BOUND, store.route(engine, true, first, first, WIDE));
        store.bindSurface(engine, null);
        assertNull(store.latest(engine));
        assertNull(store.engineFor(first));
        assertEquals(Route.STALE, store.route(engine, true, first, first, WIDE));
        assertTrue(store.record(engine, TALL, 2200));
        assertEquals(Route.PENDING, store.route(engine, true, null, null, TALL));
        assertEquals(Route.BOUND, store.route(engine, true, null, second, TALL));
        assertEquals(Route.GLOBAL, store.route(engine, false, null, null, TALL));
        assertEquals(Route.GLOBAL, store.route(null, false, null, null, WIDE));
    }

    @Test
    public void changingSurfaceAndDetachingRemoveOldAliasesAndPendingClaims() {
        store.register(first, holder, surface);
        store.bindSurface(engine, surface);
        Object replacement = new Object();
        store.register(first, holder, replacement);
        assertNull(store.viewFor(engine));
        assertNull(store.bindSurface(engine, surface));
        assertSame(first, store.bindSurface(engine, replacement));
        store.detach(first);
        assertNull(store.viewFor(engine));
        assertNull(store.engineFor(first));
        assertNull(store.bindSurface(engine, holder));
        assertNull(store.bindSurface(engine, replacement));
        store.bindSurface(engine, null);
        assertNull(store.register(second, holder, replacement));
        assertNull(store.engineFor(second));
    }

    @Test
    public void keysUseIdentityNotHostHashCodeOrEquality() {
        Object equalSurface = new String("same");
        Object otherSurface = new String("same");
        Object player = new Object() {
            @Override public int hashCode() { throw new AssertionError(); }
            @Override public boolean equals(Object other) { throw new AssertionError(); }
            @Override public String toString() { throw new AssertionError(); }
        };
        store.register(first, null, equalSurface);
        store.register(second, null, otherSurface);
        assertSame(first, store.bindSurface(player, equalSurface));
        assertSame(second, store.bindSurface(engine, otherSurface));
        assertSame(first, store.viewFor(player));
    }

    @Test
    public void weakIndexesDoNotKeepHostObjectsAlive() throws InterruptedException {
        WeakReference<?>[] references = populateTransientBindings();
        for (int attempt = 0; attempt < 50; attempt++) {
            System.gc();
            Thread.sleep(10);
            if (cleared(references)) break;
        }
        for (WeakReference<?> reference : references) assertNull(reference.get());
        assertNull(store.viewFor(engine));
        assertNull(store.engineFor(first));
        Reference.reachabilityFence(store);
    }

    private WeakReference<?>[] populateTransientBindings() {
        Object temporaryEngine = new Object();
        Object temporarySurface = new Object();
        VideoBinding temporaryView = new VideoBinding();
        store.register(temporaryView, holder, temporarySurface);
        store.bindSurface(engine, temporarySurface);
        store.bindView(temporaryEngine, first);
        store.record(temporaryEngine, TALL, 1000);
        return new WeakReference<?>[]{new WeakReference<>(temporaryEngine), new WeakReference<>(temporarySurface),
                new WeakReference<>(temporaryView)};
    }

    private static boolean cleared(WeakReference<?>[] references) {
        for (WeakReference<?> reference : references) if (reference.get() != null) return false;
        return true;
    }

    private abstract static class TestEngine {
        public void setVideoEngineCallback(Object callback) {}
        public void addVideoEngineCallback(Object callback) {}
        public void setListener(Object callback) {}
        public void setVideoEngineSimpleCallback(Object callback) {}
        public void setSurface(Object output) {}
        public void setPlayerSurface(Object output) {}
        public void setSurfaceHolder(Object output) {}
        public void setSurfaceHolderSync(Object output) {}
        public void setDisplayMode(Object output, int mode) {}
        public abstract void setSurface(String output);
        public static void setListener(String callback) {}
        public void setListener() {}
        public void setSomethingElse(Object value) {}
    }

    @Test
    public void onlyConcreteSdkRegistrationAndOutputMethodsAreSelected() {
        int callbacks = 0;
        int outputs = 0;
        for (Method method : TestEngine.class.getDeclaredMethods()) {
            EngineMethod kind = StructureMatcher.engineMethod(method);
            if (kind == EngineMethod.CALLBACK) callbacks++;
            if (kind == EngineMethod.OUTPUT) outputs++;
        }
        assertEquals(4, callbacks);
        assertEquals(5, outputs);
    }

    @Test
    public void ownerExtractionDoesNotTreatBoxedExoPlayerWidthAsAnEngine() {
        assertSame(engine, StructureMatcher.videoSizeOwner(new Object[]{engine, 1920, 1080}));
        assertSame(engine, StructureMatcher.videoSizeOwner(new Object[]{engine, 1920, 1080, 1, 1}));
        assertNull(StructureMatcher.videoSizeOwner(new Object[]{null, 1920, 1080}));
        assertNull(StructureMatcher.videoSizeOwner(new Object[]{1920, 1080}));
        assertNull(StructureMatcher.videoSizeOwner(new Object[]{1920, 1080, 90, 1f}));
    }
}
