package io.github.x0wlx.douyinfit;

import io.github.x0wlx.douyinfit.DouyinFitModule.CacheRestore;
import io.github.x0wlx.douyinfit.DouyinFitModule.InstallGuard;
import io.github.x0wlx.douyinfit.DouyinFitModule.InstallGuard.Outcome;
import io.github.x0wlx.douyinfit.healing.FingerprintCache;
import io.github.x0wlx.douyinfit.healing.RuntimeWatchdog;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static io.github.x0wlx.douyinfit.DouyinFitModule.TARGET_PACKAGE;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

public class DouyinFitModuleTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private static final String HOST = TARGET_PACKAGE + ".app.host.AwemeHostApplication";
    private static final String PLUGIN = TARGET_PACKAGE + ".live.plugin.LivePluginApplication";
    private static final String SAFE_MODE = "com.bytedance.safemode.boot.SafeModeApplication";

    @Test
    public void acceptsHostWithoutPinningItsClassName() {
        assertTrue(InstallGuard.isMainHostApplication(TARGET_PACKAGE, HOST));
        assertTrue(InstallGuard.isMainHostApplication(TARGET_PACKAGE, "example.RenamedApplication"));
    }

    @Test
    public void rejectsPluginSafeModeAndSubProcessInTargetPackage() {
        assertFalse(InstallGuard.isMainHostApplication(TARGET_PACKAGE, PLUGIN));
        assertFalse(InstallGuard.isMainHostApplication(TARGET_PACKAGE, SAFE_MODE));
        assertFalse(InstallGuard.isMainHostApplication(TARGET_PACKAGE, "example.SubProcessApplication"));
        assertFalse(InstallGuard.isMainHostApplication(TARGET_PACKAGE, "example.SafeModeBootstrap"));
        assertFalse(InstallGuard.isMainHostApplication(TARGET_PACKAGE, "example.SubprocessApp"));
    }

    @Test
    public void requiresExactPackageAndKnownClassName() {
        assertFalse(InstallGuard.isMainHostApplication("example.other", HOST));
        assertFalse(InstallGuard.isMainHostApplication(TARGET_PACKAGE + ".plugin", HOST));
        assertFalse(InstallGuard.isMainHostApplication(null, HOST));
        assertFalse(InstallGuard.isMainHostApplication(TARGET_PACKAGE, null));
        assertFalse(InstallGuard.isMainHostApplication(TARGET_PACKAGE, ""));
    }

    @Test
    public void rejectedAttachesLeaveInstallationAvailableForFirstHostOnly() {
        InstallGuard guard = new InstallGuard();
        assertFalse(guard.tryClaimHost(TARGET_PACKAGE, PLUGIN, HOST));
        assertFalse(guard.tryClaimHost(TARGET_PACKAGE, SAFE_MODE, HOST));
        assertFalse(guard.tryClaimHost("example.other", HOST, HOST));
        assertFalse(guard.isClaimed());

        assertTrue(guard.tryClaimHost(TARGET_PACKAGE, HOST, HOST));
        assertTrue(guard.isClaimed());
        assertFalse(guard.tryClaimHost(TARGET_PACKAGE, HOST, HOST));
        assertFalse(guard.tryClaimHost(TARGET_PACKAGE, "example.AnotherApplication", HOST));
        assertFalse(guard.tryClaim());
    }

    @Test
    public void declaredHostExcludesOtherSamePackageApplicationsBeforeClaiming() {
        InstallGuard guard = new InstallGuard();
        assertFalse(guard.tryClaimHost(TARGET_PACKAGE, TARGET_PACKAGE + ".app.host.BadgerVivoIsolatedApplication", HOST));
        assertFalse(guard.tryClaimHost(TARGET_PACKAGE, "example.UnityDelegateApplication", HOST));
        assertFalse(guard.isClaimed());
        assertTrue(guard.tryClaimHost(TARGET_PACKAGE, HOST, HOST));
    }

    @Test
    public void absentHostDeclarationKeepsKeywordChecksAndAllowsRenamedHost() {
        for (String declaration : new String[]{null, ""}) {
            InstallGuard guard = new InstallGuard();
            assertFalse(guard.tryClaimHost(TARGET_PACKAGE, PLUGIN, declaration));
            assertFalse(guard.tryClaimHost(TARGET_PACKAGE, SAFE_MODE, declaration));
            assertTrue(guard.tryClaimHost(TARGET_PACKAGE, "example.RenamedApplication", declaration));
        }
    }

    @Test
    public void directFallbackAlsoPreventsLaterHostInstallation() {
        InstallGuard guard = new InstallGuard();
        assertTrue(guard.tryClaim());
        assertFalse(guard.tryClaimHost(TARGET_PACKAGE, HOST, HOST));
        assertFalse(guard.tryClaim());
    }

    @Test
    public void concurrentHostAttachesClaimInstallationOnce() throws Exception {
        InstallGuard guard = new InstallGuard();
        int workers = 8;
        CyclicBarrier start = new CyclicBarrier(workers);
        ExecutorService pool = Executors.newFixedThreadPool(workers);
        try {
            List<Future<Outcome>> claims = new ArrayList<>();
            for (int i = 0; i < workers; i++) {
                claims.add(pool.submit(() -> {
                    start.await(5, TimeUnit.SECONDS);
                    return guard.claimHost(TARGET_PACKAGE, HOST, HOST);
                }));
            }
            int winners = 0;
            for (Future<Outcome> claim : claims) {
                Outcome outcome = claim.get(10, TimeUnit.SECONDS);
                if (outcome == Outcome.CLAIMED) {
                    winners++;
                } else {
                    assertEquals(Outcome.ALREADY_CLAIMED, outcome);
                }
            }
            assertEquals(1, winners);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    public void rejectionReasonsDoNotConsumeTheHostClaim() {
        InstallGuard guard = new InstallGuard();
        assertEquals(Outcome.DECLARED_MISMATCH, guard.claimHost(TARGET_PACKAGE, PLUGIN, HOST));
        assertEquals(Outcome.WRONG_PACKAGE, guard.claimHost("other", HOST, HOST));
        assertEquals(Outcome.MISSING_CLASS, guard.claimHost(TARGET_PACKAGE, "", null));
        assertEquals(Outcome.MISSING_CLASS, guard.claimHost(TARGET_PACKAGE, null, ""));
        assertEquals(Outcome.PLUGIN, guard.claimHost(TARGET_PACKAGE, PLUGIN, PLUGIN));
        assertEquals(Outcome.SAFE_MODE, guard.claimHost(TARGET_PACKAGE, SAFE_MODE, null));
        assertEquals(Outcome.SUBPROCESS, guard.claimHost(TARGET_PACKAGE, "example.SubProcessApp", ""));
        assertFalse(guard.isClaimed());
        assertEquals(Outcome.CLAIMED, guard.claimHost(TARGET_PACKAGE, HOST, HOST));
        assertEquals(Outcome.ALREADY_CLAIMED, guard.claimHost(TARGET_PACKAGE, PLUGIN, HOST));
        assertEquals(Outcome.ALREADY_CLAIMED, guard.claimHost(TARGET_PACKAGE, HOST, HOST));
    }

    @Test
    public void attachMilestonesShowActualShortClassAndDeclarationStatusOnly() {
        List<String> lines = collectMilestones(() -> {
            InstallGuard.report(String.class, "private.plugin.UnrelatedApplication", Outcome.DECLARED_MISMATCH);
            InstallGuard.report(getClass(), getClass().getName(), Outcome.CLAIMED);
            InstallGuard.report(String.class, null, Outcome.ALREADY_CLAIMED);
            InstallGuard.report(String.class, "", Outcome.IDENTIFY_FAILED);
        });
        assertEquals(List.of(
                "HOST_ATTACH result=SKIP reason=DECLARED_MISMATCH class=String declared=MISMATCH",
                "HOST_ATTACH result=INSTALL reason=CLAIMED class=DouyinFitModuleTest declared=MATCH",
                "HOST_ATTACH result=SKIP reason=ALREADY_CLAIMED class=String declared=ABSENT",
                "HOST_ATTACH result=SKIP reason=IDENTIFY_FAILED class=String declared=ABSENT"), lines);
    }

    @Test
    public void cacheUpgradeAndPreferredSourceReportsNeverEchoStoredText() {
        RuntimeWatchdog watchdog = new RuntimeWatchdog();
        FingerprintCache cache = new FingerprintCache(temporary.getRoot(), "private-old-fingerprint");
        List<String> lines = collectMilestones(() -> {
            CacheRestore.reportCache(null);
            CacheRestore.restorePreferredSource(null, watchdog);
            CacheRestore.reportCache(cache);
            CacheRestore.restorePreferredSource(cache, watchdog);
            cache.setPreferredSource("S2_VIDEO_SIZE_CALLBACK");
            CacheRestore.restorePreferredSource(cache, watchdog);
            assertEquals(RuntimeWatchdog.SizeSource.S2_VIDEO_SIZE_CALLBACK, watchdog.getActiveSource());
            cache.setPreferredSource("private data source=FORGED");
            CacheRestore.restorePreferredSource(cache, watchdog);
            assertEquals(RuntimeWatchdog.SizeSource.S2_VIDEO_SIZE_CALLBACK, watchdog.getActiveSource());
            FingerprintCache upgraded = new FingerprintCache(temporary.getRoot(), "private-new-fingerprint");
            CacheRestore.reportCache(upgraded);
            CacheRestore.restorePreferredSource(upgraded, new RuntimeWatchdog());
        });
        assertEquals(List.of(
                "FINGERPRINT_CACHE state=UNAVAILABLE",
                "PREFERRED_SOURCE result=NO_CACHE source=S1_COVER_LP",
                "FINGERPRINT_CACHE state=READY",
                "PREFERRED_SOURCE result=EMPTY source=S1_COVER_LP",
                "PREFERRED_SOURCE result=RESTORED source=S2_VIDEO_SIZE_CALLBACK",
                "PREFERRED_SOURCE result=INVALID source=S2_VIDEO_SIZE_CALLBACK",
                "FINGERPRINT_CACHE state=INVALIDATED",
                "PREFERRED_SOURCE result=EMPTY source=S1_COVER_LP"), lines);
    }

    @Test
    public void l2RestoreDoesNotReportAClassLoadAsASuccessfulHook() {
        FingerprintCache cache = new FingerprintCache(temporary.getRoot(), "host");
        ClassLoader loader = getClass().getClassLoader();
        List<String> lines = collectMilestones(() -> {
            assertNull(CacheRestore.loadLeaf(null, loader));
            assertNull(CacheRestore.loadLeaf(cache, loader));
            cache.setL2LeafClass("private.Missing123456789");
            assertNull(CacheRestore.loadLeaf(cache, null));
            assertNull(CacheRestore.loadLeaf(cache, loader));
            cache.setL2LeafClass(String.class.getName());
            Class<?> leaf = CacheRestore.loadLeaf(cache, loader);
            assertSame(String.class, leaf);
            CacheRestore.reportLeaf(leaf, false);
            CacheRestore.reportLeaf(leaf, true);
        });
        assertEquals(List.of("L2_RESTORE result=NO_CACHE", "L2_RESTORE result=EMPTY",
                "L2_RESTORE result=NO_LOADER", "L2_RESTORE result=FAILED error=ClassNotFoundException",
                "L2_RESTORE result=INACTIVE class=String", "L2_RESTORE result=RESTORED class=String"), lines);
    }

    @Test
    public void disabledDiagnosticsDoNotChangeGuardOrSourceRestoration() {
        FingerprintCache cache = new FingerprintCache(temporary.getRoot(), "host");
        cache.setPreferredSource("S3_CONTROLLER_STRUCT");
        RuntimeWatchdog watchdog = new RuntimeWatchdog();
        List<String> lines = collectMilestones(() -> {
            DiagLog.setEnabledForTest(false);
            Outcome outcome = new InstallGuard().claimHost(TARGET_PACKAGE, HOST, HOST);
            assertEquals(Outcome.CLAIMED, outcome);
            InstallGuard.report(getClass(), HOST, outcome);
            CacheRestore.reportCache(cache);
            CacheRestore.restorePreferredSource(cache, watchdog);
            CacheRestore.loadLeaf(cache, null);
            CacheRestore.reportLeaf(getClass(), true);
        });
        assertTrue(lines.isEmpty());
        assertEquals(RuntimeWatchdog.SizeSource.S3_CONTROLLER_STRUCT, watchdog.getActiveSource());
    }

    private static List<String> collectMilestones(Runnable action) {
        List<String> lines = new ArrayList<>();
        DiagLog.Core writer = new DiagLog.Core((level, line) -> {
            assertEquals('I', level);
            assertTrue(line.matches("[0-9]+ I .+"));
            lines.add(line.substring(line.indexOf(" I ") + 3));
        });
        DiagLog.Core previous = DiagLog.replaceForTest(writer);
        try {
            DiagLog.setEnabledForTest(true);
            action.run();
            writer.flushForTest();
            return lines;
        } finally {
            DiagLog.replaceForTest(previous);
            FitLogger.refresh();
        }
    }
}
