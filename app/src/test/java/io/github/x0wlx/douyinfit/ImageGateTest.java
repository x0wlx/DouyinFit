package io.github.x0wlx.douyinfit;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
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
}
