package io.github.x0wlx.douyinfit;

import io.github.x0wlx.douyinfit.healing.FingerprintCache;
import io.github.x0wlx.douyinfit.healing.RuntimeWatchdog;
import io.github.x0wlx.douyinfit.healing.StructureMatcher;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.lang.reflect.Method;
import java.util.List;

import static org.junit.Assert.*;

public class HealingTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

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
