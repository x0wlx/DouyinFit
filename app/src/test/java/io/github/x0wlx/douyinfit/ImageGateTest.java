package io.github.x0wlx.douyinfit;

import org.junit.Test;

import io.github.x0wlx.douyinfit.ImageGate.ImageDecision;
import io.github.x0wlx.douyinfit.ImageGate.ImageEval;
import io.github.x0wlx.douyinfit.SceneGate.VideoGateResult;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

public class ImageGateTest {

    private static final int SW = 1080;
    private static final int SH = 2400;

    @Test
    public void allowFullscreenCarouselPhoto() {
        ImageGate.ImageDecision d = ImageGate.evaluate(
                1080, 1440,
                ImageGate.LP_MATCH_PARENT, ImageGate.LP_MATCH_PARENT,
                1080, 2400,
                SW, SH,
                false, false, true, false
        );
        assertEquals(ImageGate.ImageDecision.ALLOW, d);
    }

    @Test
    public void allowPreLayoutMatchParentPhoto() {
        // setScaleType often fires before first layout (viewW=0, viewH=0).
        ImageGate.ImageDecision d = ImageGate.evaluate(
                0, 0,
                ImageGate.LP_MATCH_PARENT, ImageGate.LP_MATCH_PARENT,
                1080, 1920,
                SW, SH,
                false, false, true, false
        );
        assertEquals(ImageGate.ImageDecision.ALLOW, d);
    }

    @Test
    public void matchParentWaitsForRealBoundsInsteadOfUsingScreen() {
        for (boolean carousel : new boolean[]{false, true}) {
            ImageEval initial = ImageGate.evaluateWithDetail(0, 0, -1, -1, 0, 0, 1080, 2312,
                    false, false, carousel, false);
            assertEquals(0, initial.effW);
            assertEquals(0, initial.effH);
            assertEquals("SMALL_EFF", initial.reason);
            assertEquals(ImageDecision.DEFER, initial.decision);
            assertEquals(ImageDecision.DEFER, ImageGate.evaluate(0, 0, -1, -1, 1080, 0, 1080, 2312,
                    false, false, carousel, false));
            assertEquals(ImageDecision.DENY, ImageGate.evaluate(90, 90, -1, -1, 90, 90, 1080, 2312,
                    false, false, carousel, false));
            assertEquals(ImageDecision.DENY, ImageGate.evaluate(1080, 138, -1, -1, 1080, 138, 1080, 2312,
                    false, false, carousel, false));
            assertEquals(ImageDecision.ALLOW, ImageGate.evaluate(0, 0, -1, -1, 1080, 1440, 1080, 2312,
                    false, false, carousel, false));
        }
        assertEquals(0, ImageGate.effectiveDimension(-1, -1, -1, 1080));
        assertEquals(120, ImageGate.effectiveDimension(0, 120, 0, 1080));
    }

    @Test
    public void deferPreLayoutWithZeroDimensions() {
        ImageGate.ImageDecision d = ImageGate.evaluate(
                0, 0,
                ImageGate.LP_WRAP_CONTENT, ImageGate.LP_WRAP_CONTENT,
                0, 0,
                SW, SH,
                false, false, true, false
        );
        assertEquals(ImageGate.ImageDecision.DEFER, d);
    }

    @Test
    public void temporaryThumbnailDefersUntilActualSizeIsKnown() {
        assertEquals(ImageGate.ImageDecision.DEFER, ImageGate.evaluate(
                0, 0, 96, 96, SW, SH, SW, SH,
                false, false, true, false));
        assertEquals(ImageGate.ImageDecision.ALLOW, ImageGate.evaluate(
                SW, 1440, 96, 96, SW, SH, SW, SH,
                false, false, true, false));
        assertEquals(ImageGate.ImageDecision.DENY, ImageGate.evaluate(
                96, 96, SW, SH, SW, SH, SW, SH,
                false, false, true, false));
    }

    @Test
    public void deferEvenWhenOnlyOneDimensionIsMissing() {
        assertEquals(ImageGate.ImageDecision.DEFER, ImageGate.evaluate(
                0, 1440, ImageGate.LP_MATCH_PARENT, 1440, 540, SH, SW, SH,
                false, false, true, false));
        assertEquals(ImageGate.ImageDecision.DEFER, ImageGate.evaluate(
                SW, 0, SW, ImageGate.LP_WRAP_CONTENT, SW, 96, SW, SH,
                false, false, true, false));
        assertEquals(ImageGate.ImageDecision.DEFER, ImageGate.evaluate(
                540, 0, SW, 1440, SW, SH, SW, SH,
                false, false, false, false));
    }

    @Test
    public void heightAreaAndMidWidthFailuresDeferOnlyBeforeLayout() {
        assertDefersThenDenies(1080, 480, true); // Height below 25%, area exactly 20%.
        assertDefersThenDenies(800, 600, true);  // Height exactly 25%, area below 20%.
        assertDefersThenDenies(864, 1200, false); // Mid-width without a carousel hint.
    }

    private static void assertDefersThenDenies(int w, int h, boolean carousel) {
        assertEquals(ImageGate.ImageDecision.DEFER, ImageGate.evaluate(
                0, 0, w, h, SW, SH, SW, SH,
                false, false, carousel, false));
        assertEquals(ImageGate.ImageDecision.DENY, ImageGate.evaluate(
                w, h, w, h, SW, SH, SW, SH,
                false, false, carousel, false));
    }

    @Test
    public void blockedScenesAndAvatarsDenyBeforeSizeChecks() {
        assertEquals(ImageGate.ImageDecision.DENY, ImageGate.evaluate(
                0, 0, 0, 0, 0, 0, SW, SH,
                true, false, true, false));
        assertEquals(ImageGate.ImageDecision.DENY, ImageGate.evaluate(
                0, 0, 540, 720, SW, SH, SW, SH,
                false, true, true, false));
        assertEquals(ImageGate.ImageDecision.DENY, ImageGate.evaluate(
                0, 0, 96, 96, SW, SH, SW, SH,
                false, false, true, true));
    }

    @Test
    public void denySmallAvatar() {
        ImageGate.ImageDecision d = ImageGate.evaluate(
                96, 96,
                96, 96,
                1080, 2400,
                SW, SH,
                false, false, true, false
        );
        assertEquals(ImageGate.ImageDecision.DENY, d);
    }

    @Test
    public void denyAvatarHintEvenIfLarge() {
        ImageGate.ImageDecision d = ImageGate.evaluate(
                1080, 1080,
                1080, 1080,
                1080, 2400,
                SW, SH,
                false, false, true, true
        );
        assertEquals(ImageGate.ImageDecision.DENY, d);
    }

    @Test
    public void denyDualColumnSearchCover() {
        // 540px is 0.50 of 1080px (< 0.72 hard floor).
        ImageGate.ImageDecision d = ImageGate.evaluate(
                540, 720,
                540, 720,
                540, 900,
                SW, SH,
                false, false, true, false
        );
        assertEquals(ImageGate.ImageDecision.DENY, d);
    }

    @Test
    public void denyBlockedContextOrAncestor() {
        assertEquals(ImageGate.ImageDecision.DENY, ImageGate.evaluate(
                1080, 1440, 1080, 1440, 1080, 2400, SW, SH,
                true, false, true, false
        ));
        assertEquals(ImageGate.ImageDecision.DENY, ImageGate.evaluate(
                1080, 1440, 1080, 1440, 1080, 2400, SW, SH,
                false, true, true, false
        ));
    }

    @Test
    public void allowMidWidthOnlyWithCarouselHint() {
        // 0.80 screen width (864px)
        assertEquals(ImageGate.ImageDecision.ALLOW, ImageGate.evaluate(
                864, 1200, 864, 1200, 1080, 2400, SW, SH,
                false, false, true, false
        ));
        assertEquals(ImageGate.ImageDecision.DENY, ImageGate.evaluate(
                864, 1200, 864, 1200, 1080, 2400, SW, SH,
                false, false, false, false
        ));
    }

    @Test
    public void keywordHelpers() {
        assertTrue(ImageGate.containsCarouselKeyword("androidx.viewpager.widget.ViewPager"));
        assertTrue(ImageGate.containsCarouselKeyword("com.example.image_album_container"));
        assertFalse(ImageGate.containsCarouselKeyword("android.widget.LinearLayout"));
        assertTrue(ImageGate.containsAvatarKeyword("com.example.UserAvatarImageView"));
        assertFalse(ImageGate.containsAvatarKeyword("com.facebook.drawee.view.SimpleDraweeView"));
    }

    @Test
    public void livePhotoMarkersAreAllowedInViewAndAncestorNames() {
        String[] names = {
                "LivePhotoPlayer", "LivePhotoCardPlayer", "live_photo_container", "livephoto",
                "live_image", "livepic", "LiveImageView", "live_pic", "livephoto.LivePhotoCardPlayer"
        };
        for (String name : names) {
            assertFalse(name, ImageGate.containsBlockedKeyword(name));
            assertFalse(name, ImageGate.isBlockedImageName(name));
            assertNotEquals(name, ImageGate.AncestorHint.BLOCKED, ImageGate.ancestorHint(name, false));
        }
    }

    @Test
    public void livePhotoDoesNotExemptOtherRestrictedTerms() {
        String[] names = {
                "live_photo_comment", "live_photo_camera", "RecordLivePhotoPlayer",
                "webcast.livephoto", "livepic_live_room", "LiveImageLivingView",
                "LivePlayActivity.LivePhotoPlayer", "live_photo_live", "livephoto.LivePlayActivity",
                "live_image_grid", "livepic_danmaku"
        };
        for (String name : names) {
            assertTrue(name, ImageGate.containsBlockedKeyword(name));
            assertTrue(name, ImageGate.isBlockedImageName(name));
            assertEquals(name, ImageGate.AncestorHint.BLOCKED, ImageGate.ancestorHint(name, false));
        }
        assertTrue(ImageGate.isBlockedImageName("LivePhotoAvatarView"));
    }

    @Test
    public void genuineLiveScenesStayBlocked() {
        String[] names = {"LivePlayActivity", "live_room", "LiveRoom", "webcast", "living", "live"};
        for (String name : names) {
            assertTrue(name, ImageGate.containsBlockedKeyword(name));
        }
        assertFalse(ImageGate.containsBlockedKeyword(null));
        assertFalse(ImageGate.containsBlockedKeyword(""));
        assertFalse(ImageGate.containsBlockedKeyword("com.example.FeedActivity"));
    }

    @Test
    public void carouselHintsDistinguishHorizonFromHorizontalScrolling() {
        assertTrue(ImageGate.containsCarouselKeyword("HorizonViewPager"));
        assertTrue(ImageGate.containsCarouselKeyword("com.example.horizon.Container"));
        assertTrue(ImageGate.containsCarouselKeyword("horizontal_horizon_container"));
        assertTrue(ImageGate.containsCarouselKeyword("feed_slides"));
        assertTrue(ImageGate.containsCarouselKeyword("android.widget.ViewFlipper"));
        assertFalse(ImageGate.containsCarouselKeyword("android.widget.HorizontalScrollView"));
        assertFalse(ImageGate.containsCarouselKeyword("horizontal_list"));
        assertFalse(ImageGate.containsCarouselKeyword("slide_button"));
    }

    @Test
    public void blockedAncestorsStillWinAfterFindingCarousel() {
        assertEquals(ImageGate.AncestorHint.CAROUSEL, ImageGate.ancestorHint("HorizonContainer", false));
        assertEquals(ImageGate.AncestorHint.BLOCKED, ImageGate.ancestorHint("LivePhotoComment", true));
        assertEquals(ImageGate.AncestorHint.BLOCKED, ImageGate.ancestorHint("webcast", true));
        assertEquals(ImageGate.AncestorHint.NONE, ImageGate.ancestorHint("HorizontalScrollView", false));
    }

    @Test
    public void diagnosticExclusionsHavePriorityAndStillResolveBothDimensions() {
        for (int flags = 1; flags < 8; flags++) {
            boolean context = (flags & 1) != 0;
            boolean ancestor = (flags & 2) != 0;
            boolean avatar = (flags & 4) != 0;
            ImageEval result = ImageGate.evaluateWithDetail(0, 0, -1, -2, 0, 96, SW, SH,
                    context, ancestor, true, avatar);
            assertEquals(context ? "BLOCKED_CTX" : ancestor ? "BLOCKED_ANCESTOR" : "AVATAR_HINT", result.reason);
            assertEquals(ImageDecision.DENY, result.decision);
            assertEquals(0, result.effW);
            assertEquals(96, result.effH);
        }
    }

    @Test
    public void diagnosticSizeThresholdsDistinguishEachFailureBeforeAndAfterLayout() {
        assertMismatch(239, 1000, true, "SMALL_EFF");
        assertMismatch(1000, 239, true, "SMALL_EFF");
        assertMismatch(240, 1000, true, "LOW_WIDTH_RATIO");
        assertMismatch(719, 1000, true, "LOW_WIDTH_RATIO");
        assertMismatch(1000, 249, false, "LOW_HEIGHT_OR_AREA");
        assertMismatch(799, 250, true, "LOW_HEIGHT_OR_AREA");
        assertMismatch(720, 1000, false, "NO_CAROUSEL");
        assertMismatch(849, 1000, false, "NO_CAROUSEL");
    }

    private static void assertMismatch(int width, int height, boolean carousel, String reason) {
        for (int viewW : new int[]{0, width}) {
            for (int viewH : new int[]{0, height}) {
                ImageEval result = ImageGate.evaluateWithDetail(viewW, viewH, width, height,
                        SW, SH, 1000, 1000, false, false, carousel, false);
                assertEquals(reason, result.reason);
                assertEquals(viewW > 0 && viewH > 0 ? ImageDecision.DENY : ImageDecision.DEFER, result.decision);
                assertEquals(width, result.effW);
                assertEquals(height, result.effH);
            }
        }
    }

    @Test
    public void inclusiveThresholdsAndMissingScreenChooseSpecificAllowOrDeferReasons() {
        assertSizeReason(720, 1000, 1000, 1000, true, "CAROUSEL_ALLOW", ImageDecision.ALLOW);
        assertSizeReason(800, 250, 1000, 1000, true, "CAROUSEL_ALLOW", ImageDecision.ALLOW);
        assertSizeReason(850, 250, 1000, 1000, true, "NEAR_FULL_WIDTH", ImageDecision.ALLOW);
        assertSizeReason(850, 250, 1000, 1000, false, "NEAR_FULL_WIDTH", ImageDecision.ALLOW);
        assertSizeReason(240, 240, 0, SH, true, "CAROUSEL_ALLOW", ImageDecision.ALLOW);
        assertSizeReason(240, 240, SW, 0, false, "NO_SCREEN_DEFER", ImageDecision.DEFER);
        assertSizeReason(SW, SH, -1, -1, false, "NO_SCREEN_DEFER", ImageDecision.DEFER);
        assertSizeReason(SW, 239, 0, 0, true, "SMALL_EFF", ImageDecision.DENY);
    }

    private static void assertSizeReason(int width, int height, int screenW, int screenH, boolean carousel,
                                         String reason, ImageDecision decision) {
        ImageEval result = ImageGate.evaluateWithDetail(width, height, 10, 10, 20, 20,
                screenW, screenH, false, false, carousel, false);
        assertEquals(reason, result.reason);
        assertEquals(decision, result.decision);
        assertEquals(width, result.effW);
        assertEquals(height, result.effH);
    }

    @Test
    public void detailedAndFastDecisionsAgreeAcrossGeometryAndFlagCombinations() {
        int[] widths = {-1, 0, 96, 239, 240, 719, 720, 800, 849, 850, 1000};
        int[] heights = {0, 239, 240, 249, 250, 500, 1000};
        for (int width : widths) {
            for (int height : heights) {
                for (int screen : new int[]{0, 1000}) {
                    for (int flags = 0; flags < 16; flags++) {
                        boolean context = (flags & 1) != 0;
                        boolean ancestor = (flags & 2) != 0;
                        boolean carousel = (flags & 4) != 0;
                        boolean avatar = (flags & 8) != 0;
                        ImageEval result = ImageGate.evaluateWithDetail(width, height, -1, -2, 0, 500,
                                screen, screen, context, ancestor, carousel, avatar);
                        assertEquals(ImageGate.evaluate(width, height, -1, -2, 0, 500,
                                screen, screen, context, ancestor, carousel, avatar), result.decision);
                    }
                }
            }
        }
    }

    @Test
    public void matchHelpersReturnRulesNotTheOriginalInput() {
        assertEquals("comment", ImageGate.matchedBlockedKeyword("private12345678.LivePhotoCOMMENT"));
        assertEquals("live", ImageGate.matchedBlockedKeyword("LiveImageView_live_room"));
        assertEquals("horizon", ImageGate.matchedCarouselKeyword("private_horizontal_Horizon_container"));
        assertEquals("user_icon", ImageGate.matchedAvatarKeyword("private_user_icon_1234567"));
        assertNull(ImageGate.matchedBlockedKeyword("Live_Photo_LiveImage_LivePic"));
        assertNull(ImageGate.matchedCarouselKeyword("HorizontalScrollView"));
        assertNull(ImageGate.matchedAvatarKeyword(null));
        assertNull(ImageGate.matchedBlockedKeyword(""));
        assertEquals(ImageGate.Reason.AVATAR_HINT, ImageGate.imageNameReason("comment_avatar"));
        assertEquals(ImageGate.Reason.BLOCKED_VIEW, ImageGate.imageNameReason("live_photo_editor"));
        assertEquals(ImageDecision.DENY, ImageGate.Reason.BLOCKED_VIEW.decision(0, 0));
        assertNull(ImageGate.imageNameReason("LivePhotoPlayer"));
    }

    @Test
    public void videoPrecheckPreservesShortCircuitPriorityAndMinimumSize() {
        assertVideo("NOT_RENDER_VIEW", VideoGateResult.precheck(false, false, false, 0, 0));
        assertVideo("NOT_ATTACHED", VideoGateResult.precheck(true, false, false, 0, 0));
        assertVideo("NOT_VISIBLE", VideoGateResult.precheck(true, true, false, 0, 0));
        assertVideo("SMALL_CONTAINER", VideoGateResult.precheck(true, true, true, 239, SH));
        assertVideo("SMALL_CONTAINER", VideoGateResult.precheck(true, true, true, SW, 239));
        assertVideo("ALLOW", VideoGateResult.precheck(true, true, true, 240, 240));
    }

    @Test
    public void videoScreenThresholdsUseWidthBeforeAreaAndIgnoreUnknownMetrics() {
        assertVideo("LOW_WIDTH_RATIO", VideoGateResult.ratios(719, 240, 1000, 1000));
        assertVideo("LOW_AREA_RATIO", VideoGateResult.ratios(720, 240, 1000, 1000));
        assertVideo("LOW_AREA_RATIO", VideoGateResult.ratios(799, 250, 1000, 1000));
        assertVideo("ALLOW", VideoGateResult.ratios(800, 250, 1000, 1000));
        assertVideo("ALLOW", VideoGateResult.ratios(720, 1000, 1000, 1000));
        assertVideo("ALLOW", VideoGateResult.ratios(240, 240, 0, SH));
        assertVideo("ALLOW", VideoGateResult.ratios(240, 240, SW, -1));
    }

    private static void assertVideo(String reason, VideoGateResult result) {
        assertEquals(reason, result.reason);
        assertEquals("ALLOW".equals(reason), result.allowed);
    }

    @Test
    public void videoDetailsAreBoundedAndDisabledPathReusesDecisions() {
        VideoGateResult context = VideoGateResult.blockedClass(getClass(), true, true);
        assertVideo("BLOCKED_CTX", context);
        assertEquals("ImageGateTest", context.detail);
        VideoGateResult ancestor = VideoGateResult.blockedClass(String.class, false, true);
        assertVideo("BLOCKED_ANCESTOR", ancestor);
        assertEquals("String", ancestor.detail);
        VideoGateResult resource = VideoGateResult.blockedResource("comment_123456789_container", true);
        assertVideo("BLOCKED_ANCESTOR", resource);
        assertEquals("comment_#_container", resource.detail);
        assertEquals("", VideoGateResult.blockedResource("https://private/comment", true).detail);
        assertEquals("", VideoGateResult.blockedResource("comment\nprivate", true).detail);
        assertEquals(32, VideoGateResult.blockedResource("comment_" + "x".repeat(60), true).detail.length());
        VideoGateResult fast = VideoGateResult.blockedClass(getClass(), false, false);
        assertEquals("", fast.detail);
        assertSame(fast, VideoGateResult.blockedResource("comment_12345678", false));
    }

    @Test
    public void imageSnapshotRetainsRawAndEffectiveSizesAndAncestorsOverrideCarousel() {
        SceneGate.ImageGateDetail image = new SceneGate.ImageGateDetail();
        image.resolve(null, true, 0, 1200, -1, -2, 864, 1800, SW, SH);
        assertEquals(0, image.viewW);
        assertEquals(1200, image.viewH);
        assertEquals(-1, image.lpW);
        assertEquals(-2, image.lpH);
        assertEquals(864, image.parentW);
        assertEquals(1800, image.parentH);
        assertEquals(SW, image.screenW);
        assertEquals(SH, image.screenH);
        assertEquals(864, image.effW);
        assertEquals(1200, image.effH);
        assertTrue(image.carousel);
        assertEquals("CAROUSEL_ALLOW", image.reason);
        assertEquals(ImageDecision.ALLOW, image.decision);

        SceneGate.ImageGateDetail blocked = new SceneGate.ImageGateDetail();
        blocked.resolve(ImageGate.Reason.BLOCKED_ANCESTOR, true, 0, 1200, -1, -2, 864, 1800, SW, SH);
        assertTrue(blocked.carousel);
        assertEquals("BLOCKED_ANCESTOR", blocked.reason);
        assertEquals(ImageDecision.DENY, blocked.decision);
    }

    @Test
    public void missingViewAndGoneImageNeverProduceAnAllowDecision() {
        assertFalse(SceneGate.shouldApply(null, SW, SH));
        assertVideo("NOT_RENDER_VIEW", SceneGate.evaluateVideo(null, SW, SH));
        SceneGate.ImageGateDetail image = SceneGate.evaluateImageWithDetail(null);
        assertEquals("NO_VIEW", image.reason);
        assertEquals(ImageDecision.DENY, image.decision);
        assertEquals(SceneGate.evaluateImage(null), image.decision);
        assertEquals("", image.detail);
        assertFalse(image.carousel);
        SceneGate.ImageGateDetail gone = new SceneGate.ImageGateDetail();
        gone.resolve(ImageGate.Reason.GONE, false, SW, SH, 0, 0, 0, 0, SW, SH);
        assertEquals("GONE", gone.reason);
        assertEquals(ImageDecision.DEFER, gone.decision);
    }
}
