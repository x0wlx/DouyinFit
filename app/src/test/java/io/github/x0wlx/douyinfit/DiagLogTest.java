package io.github.x0wlx.douyinfit;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;

public class DiagLogTest {
    private static final long LIMIT = 2L * 1024 * 1024;

    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private final List<String> mirrored = new ArrayList<>();
    private final CountDownLatch delivered = new CountDownLatch(1);
    private final DiagLog.Core writer = new DiagLog.Core((level, line) -> {
        mirrored.add(level + ":" + line);
        if (line.contains("ASYNC")) delivered.countDown();
    });
    private DiagLog.Core previous;
    private File directory;
    private File current;
    private File backup;

    @Before
    public void prepare() {
        previous = DiagLog.replaceForTest(writer);
        DiagLog.setEnabledForTest(true);
        directory = new File(temporary.getRoot(), "诊断/douyinfit");
        current = new File(directory, "diag.log");
        backup = new File(directory, "diag.prev.log");
    }

    @After
    public void restore() throws IOException {
        DiagLog.replaceForTest(previous);
        FitLogger.refresh();
        writer.close();
    }

    private void open() throws IOException {
        writer.open(directory, "1.2.0", 410701L, 35, 1080, 2400, "com.ss.android.ugc.aweme");
    }

    private List<String> lines() throws IOException {
        return Files.readAllLines(current.toPath());
    }

    @Test
    public void propertyEnablesSilentBuildAndBothFacadesShareTestOverride() throws Exception {
        assertEquals(FitLogger.Mode.OFF, FitLogger.resolveMode(false, "0"));
        assertEquals(FitLogger.Mode.OFF, FitLogger.resolveMode(false, "true"));
        assertEquals(FitLogger.Mode.VERBOSE, FitLogger.resolveMode(false, "1"));
        assertEquals(FitLogger.Mode.DIAG, FitLogger.resolveMode(true, null));
        assertEquals(FitLogger.Mode.VERBOSE, FitLogger.resolveMode(true, "1"));
        FitLogger.refresh();
        assertFalse(DiagLog.DIAG_BUILD_ENABLED);
        assertFalse(DiagLog.isEnabled());
        open();
        DiagLog.setEnabledForTest(false);
        assertFalse(FitLogger.isEnabled());
        DiagLog.event("DISABLED", "count=1");
        DiagLog.eventThrottled("DISABLED", "key", "same", 60000, "count=2");
        DiagLog.milestone("DISABLED", "ready");
        FitLogger.d("DISABLED");
        FitLogger.w("DISABLED");
        FitLogger.e("DISABLED", new Exception());
        FitLogger.setEnabledForTest(true);
        assertTrue(DiagLog.isEnabled());
        DiagLog.eventThrottled("DISABLED", "key", "same", 60000, "count=3");
        writer.flushForTest();
        assertEquals(2, lines().size());
        assertTrue(lines().get(1).endsWith(" DISABLED count=3"));
        assertEquals(1, mirrored.size());
    }

    @Test
    public void selectsAppSpecificDirectoryWithoutConsultingCacheUnlessNeeded() {
        File external = new File(temporary.getRoot(), "external");
        File cache = new File(temporary.getRoot(), "cache");
        assertEquals(new File(external, "douyinfit"), DiagLog.directory(() -> external, () -> {
            throw new AssertionError("unnecessary cache lookup");
        }));
        assertEquals(new File(cache, "douyinfit"), DiagLog.directory(() -> null, () -> cache));
        assertEquals(new File(cache, "douyinfit"), DiagLog.directory(() -> {
            throw new SecurityException();
        }, () -> cache));
        assertNull(DiagLog.directory(() -> null, () -> null));
    }

    @Test
    public void sessionPrecedesEarlyEventsAndAnnouncesExactPathOnce() throws Exception {
        FitLogger.d("MAIN_PROCESS");
        open();
        assertEquals(List.of("I:Diagnostic log: " + current.getAbsolutePath()), mirrored);
        assertEquals(1, lines().size());
        assertTrue(lines().get(0).endsWith(" SESSION versionName=1.2.0 hostVersionCode=410701"
                + " sdk=35 screen=1080x2400 process=com.ss.android.ugc.aweme path=" + current.getAbsolutePath()));
        writer.flushForTest();
        assertTrue(lines().get(1).endsWith(" MAIN_PROCESS"));
        writer.close();
        open();
        assertEquals(3, lines().size());
        assertFalse(backup.exists());
    }

    @Test
    public void helperIdentitiesNeverCallHostMethodsOrExposePackageNames() {
        Object view = new Object() {
            @Override public String toString() { throw new AssertionError(); }
            @Override public int hashCode() { throw new AssertionError(); }
        };
        assertEquals("v@" + Integer.toHexString(System.identityHashCode(view)), DiagLog.viewId(view));
        assertEquals("v@0", DiagLog.viewId(null));
        assertEquals("DiagLogTest", DiagLog.shortClass(DiagLogTest.class));
        assertFalse(DiagLog.shortClass(view.getClass()).contains("."));
        assertEquals("unknown", DiagLog.shortClass(null));
    }

    @Test
    public void tokensFilterThenMaskBeforeTruncatingAtThirtyTwoCharacters() {
        assertEquals("", DiagLog.sanitizeToken(null));
        assertEquals("A_z.9$:-", DiagLog.sanitizeToken("A_文z.9$:- @/\n\t#"));
        assertEquals("n123456_#x#", DiagLog.sanitizeToken("n123456_1234567x123456789012"));
        assertEquals("#", DiagLog.sanitizeToken("123 45/67"));
        assertEquals("a".repeat(32), DiagLog.sanitizeToken("a".repeat(80)));
        assertEquals("x".repeat(29) + "#yz", DiagLog.sanitizeToken("x".repeat(29) + "123456789yz"));
    }

    @Test
    public void milestonesMirrorOnlyApprovedFieldsAndNeverEchoFreeText() throws Exception {
        open();
        DiagLog.event("LAYOUT", "view=v@12345678 target=1080x608 container=1080x2400 visible=true");
        DiagLog.milestone("INSTALL", "ready");
        DiagLog.milestone("GATE", "decision=ALLOW userId=123 uid=12345678 author=private title=private"
                + " comment=private tag=private url=https://private/video bitmap=private drawable=private"
                + " reason=Live123456789 class=ImageView raw\nFORGED private");
        DiagLog.milestone("FORGED\nprivate", "ready");
        FitLogger.d("https://private/video");
        assertEquals(1, mirrored.size());
        writer.flushForTest();
        List<String> output = lines();
        assertEquals(4, output.size());
        assertTrue(output.get(1).endsWith(" LAYOUT view=v@12345678 target=1080x608 container=1080x2400 visible=true"));
        assertTrue(output.get(2).endsWith(" I INSTALL ready"));
        assertTrue(output.get(3).endsWith(" I GATE decision=ALLOW reason=Live# class=ImageView"));
        assertEquals(3, mirrored.size());
        assertEquals("I:" + output.get(2), mirrored.get(1));
        assertEquals("I:" + output.get(3), mirrored.get(2));
    }

    @Test
    public void legacyLevelsKeepGeometryAndExceptionTypeButNoThrowableText() throws Exception {
        open();
        FitLogger.d("L1_APPLY", "target=1080x608 container=1080x2400");
        FitLogger.w("SOURCE_SWITCH", "source=S2");
        FitLogger.e("IMAGE_RECHECK", new IllegalArgumentException("private https://secret/1234567"));
        writer.flushForTest();
        List<String> output = lines();
        assertEquals(4, output.size());
        assertTrue(output.get(1).endsWith(" L1_APPLY target=1080x608 container=1080x2400"));
        assertTrue(output.get(2).endsWith(" W SOURCE_SWITCH source=S2"));
        assertTrue(output.get(3).endsWith(" E IMAGE_RECHECK error=IllegalArgumentException"));
        assertEquals(3, mirrored.size());
        assertEquals("W:" + output.get(2), mirrored.get(1));
        assertEquals("E:" + output.get(3), mirrored.get(2));
    }

    @Test
    public void hookMilestonesPreserveOnlyShortNamesAndFixedMethodTokens() throws Exception {
        open();
        String[] milestones = {
                "HOOK_ENGINE cls=TTVideoEngine method=setVideoEngineSimpleCallback hook=CALLBACK",
                "HOOK_ENGINE cls=TTVideoEngine method=setSurfaceHolderSync hook=OUTPUT",
                "HOOK_L1 cls=View method=setLayoutParams",
                "HOOK_L1 cls=TextureView method=setTransform",
                "HOOK_L2 leaf=VideoSurface owner=Base$Surface method=layout",
                "HOOK_S2 cls=Player method=onVideoSizeChanged",
                "HOOK_IMG cls=ImageView method=setImageBitmap kind=std",
                "HOOK_IMG cls=ImageView method=setImageDrawable kind=std",
                "HOOK_IMG cls=PhotoView method=setScaleType kind=std",
                "HOOK_IMG cls=GenericDraweeHierarchy method=setActualImageScaleType kind=fresco",
                "WATCHDOG source=S2_VIDEO_SIZE_CALLBACK reason=ZERO_HITS",
                "WATCHDOG source=S1_COVER_LP reason=RECOVERY"
        };
        for (String entry : milestones) {
            int separator = entry.indexOf(' ');
            DiagLog.milestone(entry.substring(0, separator), entry.substring(separator + 1));
        }
        writer.flushForTest();
        List<String> output = lines();
        assertEquals(milestones.length + 1, output.size());
        assertEquals(output.size(), mirrored.size());
        for (int index = 0; index < milestones.length; index++) {
            String line = output.get(index + 1);
            assertTrue(line, line.endsWith(" I " + milestones[index]));
            assertEquals("I:" + line, mirrored.get(index + 1));
        }
    }

    @Test
    public void diagnosticWhitelistRetainsGeometryFlagsAndScaleSeparators() throws Exception {
        open();
        String[] events = {
                "ENGINE_BIND v@aa state=CACHED spec=1920x1080 gen=2",
                "ENGINE_PENDING v@0 reason=ENGINE_BINDING spec=1080x1920",
                "S1_TX v@ab src=S1_TX spec=1350x2400 cont=1080x2400 scale=1.25/1.0",
                "S1_HIT v@12345678 lp=4267x2400 cont=1080x2400 spec=4267x2400",
                "S1_PENDING v@a state=EXPIRE lp=1350x2400 cont=1080x2400",
                "S2_BOUND v@a spec=1920x1080 changed=true gen=12",
                "S2_GLOBAL_OFFER v@0 spec=1920x1080 reason=UNBOUND",
                "VIDEO_GATE v@a cls=TextureView lp=-1x-2 cont=1080x2400 reason=BLOCKED_CTX detail=Live#Room",
                "L1_APPLY v@a cls=TextureView src=S2_GLOBAL cont=1080x2400 scale=1.0/1.125 inLp=4267x2400 target=1080x608 snapped=false",
                "L1_NO_TARGET v@a cls=TextureView src=NONE cont=1080x2400 scale=-1.0/0.875 lp=-1x-1 reason=NO_SPEC",
                "TX_PASS v@f reason=NOT_COVER scale=0.0/-1.0",
                "REPARENT v@a oldP=v@12345678 newP=v@b gen=4",
                "ATTACH v@a p=v@0 gen=5",
                "DETACH v@a hadOverride=true gen=6",
                "YIELD_HOST_LP v@a lp=1080x608 cont=1080x2400 prev=1080x1920 hostReq=true",
                "YIELD_HOST_LAYOUT v@a view=1080x608 cont=1080x2400 prev=1080x1920",
                "NON_CONVERGE v@a actual=1080x2400 target=1080x608 fails=2",
                "IMG_FIT v@b cls=PhotoView kind=std dec=ALLOW reason=NEAR_FULL_WIDTH view=1080x1440 lp=-1x-1 parent=1080x2400",
                "IMG_RESTORE v@b cls=PhotoView kind=fresco dec=DENY reason=AVATAR_HINT detail=head_icon",
                "IMG_SKIP v@b cls=PhotoView kind=fresco dec=DEFER reason=SMALL_EFF detail=none view=0x0 lp=-1x-2 parent=0x0 screen=1080x2400 carousel=true"
        };
        for (String entry : events) {
            int separator = entry.indexOf(' ');
            DiagLog.event(entry.substring(0, separator), entry.substring(separator + 1));
        }
        writer.flushForTest();
        List<String> output = lines();
        assertEquals(events.length + 1, output.size());
        for (int index = 0; index < events.length; index++) {
            String line = output.get(index + 1);
            assertEquals(events[index], line.substring(line.indexOf(' ') + 1));
        }
        assertEquals(1, mirrored.size());
    }

    @Test
    public void newFieldNamesDoNotAdmitUrlsLongIdsOrFreeText() throws Exception {
        open();
        DiagLog.milestone("HOOK_IMG", "cls=private.package.Name leaf=Leaf123456789 owner=Owner123456789"
                + " detail=https://private.invalid/video cls=Class123456789 kind=private userId=123456789"
                + " src=private text=secret tag=private drawable=private title=private comment=private"
                + " gen=123456789 v@123456789 oldP=v@123456789 newP=v@123456789"
                + " scale=123456789/1.0 view=123456789x1 dec=private reason=ERROR");
        DiagLog.event("VIDEO_GATE", "detail=comment_987654321_container detail=private\nFORGED");
        writer.flushForTest();
        List<String> output = lines();
        assertEquals(3, output.size());
        assertTrue(output.get(1).endsWith(" I HOOK_IMG leaf=Leaf# owner=Owner# cls=Class# reason=ERROR"));
        assertEquals("I:" + output.get(1), mirrored.get(1));
        assertTrue(output.get(2).endsWith(" VIDEO_GATE detail=comment_#_container"));
    }

    @Test
    public void sharedThrottleKeepsRapidFitRestoreFitTransitionsButSuppressesRepeats() throws Exception {
        open();
        for (String category : new String[]{"IMG_FIT", "IMG_FIT", "IMG_RESTORE", "IMG_RESTORE", "IMG_FIT"}) {
            DiagLog.eventThrottled(category, "IMG_STATE", "v@astd", category, 60_000L, "v@a kind=std");
        }
        writer.flushForTest();
        List<String> output = lines();
        assertEquals(4, output.size());
        assertTrue(output.get(1).endsWith(" IMG_FIT v@a kind=std"));
        assertTrue(output.get(2).endsWith(" IMG_RESTORE v@a kind=std"));
        assertTrue(output.get(3).endsWith(" IMG_FIT v@a kind=std"));
    }

    @Test
    public void longHookDetailsRemainThrottledButChangedDecisionsAreImmediate() throws Exception {
        open();
        String fields = "v@a cls=SmartImageView kind=fresco dec=DEFER reason=SMALL_EFF " + "view=0x0 ".repeat(24);
        assertTrue(fields.length() > 256);
        DiagLog.eventThrottled("IMG_SKIP", "v@afresco", fields, 60000, fields);
        DiagLog.eventThrottled("IMG_SKIP", "v@afresco", fields, 60000, fields);
        DiagLog.eventThrottled("IMG_SKIP", "v@astd", fields, 60000, "v@a kind=std dec=DEFER");
        DiagLog.eventThrottled("IMG_SKIP", "v@afresco", "DENY", 60000, "v@a kind=fresco dec=DENY");
        writer.flushForTest();
        List<String> output = lines();
        assertEquals(4, output.size());
        assertTrue(output.get(2).endsWith(" IMG_SKIP v@a kind=std dec=DEFER"));
        assertTrue(output.get(3).endsWith(" IMG_SKIP v@a kind=fresco dec=DENY"));
    }

    @Test
    public void throttleUsesLastEmissionAndSeparatesCategoryKeyAndSignature() {
        DiagLog.Throttle throttle = new DiagLog.Throttle();
        assertTrue(throttle.allow("LAYOUT", "one", "A", 100, 10));
        assertFalse(throttle.allow("LAYOUT", "one", "A", 100, 109));
        assertTrue(throttle.allow("LAYOUT", "one", "A", 100, 110));
        assertTrue(throttle.allow("LAYOUT", "one", "B", 100, 111));
        assertTrue(throttle.allow("LAYOUT", "two", "B", 100, 111));
        assertTrue(throttle.allow("IMAGE", "one", "B", 100, 111));
        assertFalse(throttle.allow("LAYOUT", "one", "B", 100, 112));
        assertTrue(throttle.allow("LAYOUT", "one", "B", 0, 112));
    }

    @Test
    public void hashCollisionsDoNotSuppressOrEvictUnrelatedKeys() {
        DiagLog.Throttle throttle = new DiagLog.Throttle();
        assertEquals("Aa".hashCode(), "BB".hashCode());
        assertTrue(throttle.allow("IMAGE", "Aa", "same", 100, 10));
        assertTrue(throttle.allow("IMAGE", "BB", "same", 100, 11));
        assertFalse(throttle.allow("IMAGE", "Aa", "same", 100, 12));
        assertFalse(throttle.allow("IMAGE", "BB", "same", 100, 13));
    }

    @Test
    public void simultaneousDuplicatesProduceOneLineWithoutKeyOrSignature() throws Exception {
        open();
        int workers = 8;
        CyclicBarrier barrier = new CyclicBarrier(workers);
        ExecutorService pool = Executors.newFixedThreadPool(workers);
        try {
            List<Future<?>> pending = new ArrayList<>();
            for (int index = 0; index < workers; index++) {
                pending.add(pool.submit(() -> {
                    barrier.await(5, TimeUnit.SECONDS);
                    DiagLog.eventThrottled("IMAGE", "private-key", "private-signature", 60000, "count=1");
                    return null;
                }));
            }
            for (Future<?> task : pending) task.get(10, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }
        writer.flushForTest();
        assertEquals(2, lines().size());
        assertTrue(lines().get(1).matches("[0-9]+ IMAGE count=1"));
    }

    @Test(timeout = 5000)
    public void fullQueueDropsNewestReportsOnceAndRecoversInOrder() throws Exception {
        open();
        for (int index = 0; index < 1041; index++) DiagLog.event("ITEM", "count=" + index);
        assertEquals(1, lines().size());
        writer.flushForTest();
        DiagLog.event("RECOVER", "count=1");
        writer.flushForTest();
        writer.flushForTest();
        List<String> output = lines();
        assertEquals(1027, output.size());
        assertTrue(output.get(65).endsWith(" DROPPED count=17"));
        assertTrue(output.get(1026).endsWith(" RECOVER count=1"));
        output.remove(65);
        for (int index = 0; index < 1024; index++) {
            assertTrue(output.get(index + 1).endsWith(" ITEM count=" + index));
        }
    }

    @Test
    public void exactByteLimitFitsThenNextLineReplacesBackupWithoutSplitting() throws Exception {
        open();
        long headerBytes = current.length();
        writer.close();
        try (RandomAccessFile existing = new RandomAccessFile(current, "rw")) {
            existing.setLength(LIMIT - headerBytes);
        }
        Files.writeString(backup.toPath(), "old backup");
        open();
        assertEquals(LIMIT, current.length());
        assertEquals("old backup", Files.readString(backup.toPath()));
        DiagLog.event("NEXT", "count=1");
        DiagLog.event("NEXT", "count=2");
        writer.flushForTest();
        assertEquals(LIMIT, backup.length());
        assertEquals(2, lines().size());
        assertTrue(lines().get(0).endsWith(" NEXT count=1"));
        assertTrue(lines().get(1).endsWith(" NEXT count=2"));
    }

    @Test
    public void failedRotationDoesNotTruncateCurrentOrSilenceMilestones() throws Exception {
        assertTrue(directory.mkdirs());
        try (RandomAccessFile existing = new RandomAccessFile(current, "rw")) {
            existing.writeUTF("keep");
            existing.setLength(LIMIT);
        }
        assertTrue(backup.mkdir());
        assertThrows(IOException.class, this::open);
        DiagLog.milestone("FALLBACK", "ok");
        writer.flushForTest();
        assertEquals(LIMIT, current.length());
        try (RandomAccessFile existing = new RandomAccessFile(current, "r")) {
            assertEquals("keep", existing.readUTF());
        }
        assertTrue(mirrored.get(0).endsWith(" I FALLBACK ok"));
    }

    @Test
    public void singleLowPriorityDaemonConsumesEarlyEventsAndClosesOnInterrupt() throws Exception {
        DiagLog.milestone("ASYNC", "ready");
        Thread worker = writer.start(this::open);
        assertNotNull(worker);
        try {
            assertTrue(worker.isDaemon());
            assertEquals(Thread.MIN_PRIORITY, worker.getPriority());
            assertNull(writer.start(this::open));
            assertTrue(delivered.await(5, TimeUnit.SECONDS));
        } finally {
            worker.interrupt();
            worker.join(5000);
        }
        assertFalse(worker.isAlive());
        assertEquals(2, lines().size());
        assertEquals("I:" + lines().get(1), mirrored.get(1));
    }
}
