package io.github.x0wlx.douyinfit;

import io.github.x0wlx.douyinfit.healing.FingerprintCache;
import io.github.x0wlx.douyinfit.healing.RuntimeWatchdog;
import io.github.x0wlx.douyinfit.healing.StructureMatcher;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.*;

public class HealingTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void repeatedS1HitsRecoverFromEitherFallbackAndKeepS1Healthy() {
        for (RuntimeWatchdog.SizeSource source : new RuntimeWatchdog.SizeSource[]{
                RuntimeWatchdog.SizeSource.S2_VIDEO_SIZE_CALLBACK, RuntimeWatchdog.SizeSource.S3_CONTROLLER_STRUCT}) {
            RuntimeWatchdog watchdog = new RuntimeWatchdog();
            watchdog.setActiveSource(source);
            assertFalse(watchdog.recordS1Hit());
            assertEquals(source, watchdog.getActiveSource());
            assertTrue(watchdog.recordS1Hit());
            for (int i = 0; i < 100; i++) {
                assertFalse(watchdog.recordSizeObservation(false));
                assertFalse(watchdog.recordSizeObservation(false));
                assertFalse(watchdog.recordS1Hit());
                assertEquals(0, watchdog.getConsecutiveZeroHits());
                assertEquals(RuntimeWatchdog.SizeSource.S1_COVER_LP, watchdog.getActiveSource());
            }
        }
    }

    @Test
    public void s1RecoveryNeedsConsecutiveEvidence() {
        RuntimeWatchdog watchdog = new RuntimeWatchdog();
        watchdog.setActiveSource(RuntimeWatchdog.SizeSource.S3_CONTROLLER_STRUCT);
        assertFalse(watchdog.recordS1Hit());
        assertFalse(watchdog.recordSizeObservation(false));
        assertFalse(watchdog.recordS1Hit());
        assertEquals(RuntimeWatchdog.SizeSource.S3_CONTROLLER_STRUCT, watchdog.getActiveSource());
        assertTrue(watchdog.recordS1Hit());
        assertEquals(RuntimeWatchdog.SizeSource.S1_COVER_LP, watchdog.getActiveSource());
    }

    @Test
    public void testWatchdogSwitchesSizeSourceAfterThreeZeroHits() {
        RuntimeWatchdog watchdog = new RuntimeWatchdog();
        assertEquals(RuntimeWatchdog.SizeSource.S1_COVER_LP, watchdog.getActiveSource());

        assertFalse(watchdog.recordSizeObservation(false));
        assertFalse(watchdog.recordSizeObservation(false));
        assertTrue(watchdog.recordSizeObservation(false));
        assertEquals(RuntimeWatchdog.SizeSource.S2_VIDEO_SIZE_CALLBACK, watchdog.getActiveSource());

        // Hit resets counter
        assertFalse(watchdog.recordSizeObservation(false));
        assertFalse(watchdog.recordSizeObservation(true));
        assertEquals(0, watchdog.getConsecutiveZeroHits());

        // 3 more zero hits switch S2 -> S3
        assertFalse(watchdog.recordSizeObservation(false));
        assertFalse(watchdog.recordSizeObservation(false));
        assertTrue(watchdog.recordSizeObservation(false));
        assertEquals(RuntimeWatchdog.SizeSource.S3_CONTROLLER_STRUCT, watchdog.getActiveSource());
    }

    @Test
    public void testWatchdogActivatesL2AfterTwoNonConvergences() {
        RuntimeWatchdog watchdog = new RuntimeWatchdog();
        assertFalse(watchdog.isL2Activated());

        assertFalse(watchdog.recordLayoutConvergence(false));
        assertFalse(watchdog.isL2Activated());

        assertTrue(watchdog.recordLayoutConvergence(false));
        assertTrue(watchdog.isL2Activated());

        // Subsequent non-convergence does not re-trigger activation
        assertFalse(watchdog.recordLayoutConvergence(false));
    }

    @Test
    public void hookCacheUpdatesAreImmediateInMemoryAndCoalescedBeforeDiskWrite() throws Exception {
        File directory = tempFolder.newFolder("async_cache");
        List<Runnable> tasks = new ArrayList<>();
        FingerprintCache cache = new FingerprintCache(directory, "host", tasks::add);
        cache.setPreferredSource("S2_VIDEO_SIZE_CALLBACK");
        cache.setL2LeafClass("example.Surface");
        cache.setPreferredSource("S1_COVER_LP");
        assertEquals("S1_COVER_LP", cache.getPreferredSource());
        assertEquals(1, tasks.size());
        assertNull(new FingerprintCache(directory, "host").getPreferredSource());
        tasks.remove(0).run();
        FingerprintCache restored = new FingerprintCache(directory, "host");
        assertEquals("S1_COVER_LP", restored.getPreferredSource());
        assertEquals("example.Surface", restored.getL2LeafClass());
        cache.setL2LeafClass(null);
        assertEquals(1, tasks.size());
        tasks.remove(0).run();
        assertNull(new FingerprintCache(directory, "host").getL2LeafClass());
    }

    @Test
    public void testFingerprintCachePersistenceAndUpgradeInvalidation() throws Exception {
        File cacheDir = tempFolder.newFolder("code_cache");
        FingerprintCache cacheV1 = new FingerprintCache(cacheDir, "300001_1700000000");
        assertFalse(cacheV1.wasInvalidatedOnUpgrade());
        cacheV1.setPreferredSource("S2_VIDEO_SIZE_CALLBACK");
        cacheV1.setL2LeafClass("com.example.CustomSurfaceView");

        // Same version reads persisted data
        FingerprintCache cacheV1Reload = new FingerprintCache(cacheDir, "300001_1700000000");
        assertFalse(cacheV1Reload.wasInvalidatedOnUpgrade());
        assertEquals("S2_VIDEO_SIZE_CALLBACK", cacheV1Reload.getPreferredSource());
        assertEquals("com.example.CustomSurfaceView", cacheV1Reload.getL2LeafClass());

        // Upgraded version invalidates cache automatically
        FingerprintCache cacheV2 = new FingerprintCache(cacheDir, "300002_1700099999");
        assertTrue(cacheV2.wasInvalidatedOnUpgrade());
        assertNull(cacheV2.getPreferredSource());
        assertNull(cacheV2.getL2LeafClass());
    }

    @SuppressWarnings("unused")
    private static final class FakePlayerCallback {
        private final String boundToken = "render-view-token";

        public void onVideoSizeChanged(Object mp, int width, int height, int sarNum, int sarDen) {}
        public int getVideoWidth() { return 1080; }
        public int getVideoHeight() { return 1920; }
    }

    @Test
    public void testStructureMatcherFindsMethodsTopologyAndControllerSize() {
        List<Method> methods = StructureMatcher.findVideoSizeChangedMethods(FakePlayerCallback.class);
        assertEquals(1, methods.size());

        FitMath.VideoSpec spec = StructureMatcher.extractVideoSpecFromArgs(
                new Object[] { new Object(), 1080, 1920, 1, 1 });
        assertNotNull(spec);
        assertEquals(1080, spec.width);
        assertEquals(1920, spec.height);

        FakePlayerCallback cb = new FakePlayerCallback();
        assertEquals("render-view-token", StructureMatcher.findFieldByType(cb, String.class));

        FitMath.VideoSpec controllerSpec = StructureMatcher.probeControllerVideoSize(cb);
        assertNotNull(controllerSpec);
        assertEquals(1080, controllerSpec.width);
        assertEquals(1920, controllerSpec.height);
    }
}
