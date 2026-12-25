package com.shaft.gui.internal.mobile;

import org.testng.Assert;
import org.testng.annotations.Test;

import java.awt.image.BufferedImage;
import java.util.List;

public class AndroidVirtualDisplayDoctorTest {
    @Test
    public void detectsOrphansNegotiatesApi35FlagsAndClassifiesFlagSecure() {
        String displayDump = """
                mDisplayId=0 Built-in Screen
                mDisplayId=42 type=VIRTUAL name=shaft-vd-1
                mDisplayId=43 type=VIRTUAL name=shaft-vd-2
                """;
        Assert.assertEquals(AndroidVirtualDisplayDoctor.findOrphanVirtualDisplays(displayDump), List.of(42, 43));

        AndroidVirtualDisplayDoctor.DisplayFlagPlan api35 = AndroidVirtualDisplayDoctor.negotiateFlags(35);
        Assert.assertFalse(api35.usePublicFlag());
        Assert.assertTrue(api35.requireTrustedDisplay());

        AndroidVirtualDisplayDoctor.DisplayFlagPlan api33 = AndroidVirtualDisplayDoctor.negotiateFlags(33);
        Assert.assertTrue(api33.usePublicFlag());

        BufferedImage black = new BufferedImage(64, 64, BufferedImage.TYPE_INT_RGB);
        Assert.assertTrue(AndroidVirtualDisplayDoctor.isFlagSecureBlackFrame(black, "fl=FLAG_SECURE"));
        FlagSecureSurfaceException secureEx = Assert.expectThrows(
                FlagSecureSurfaceException.class,
                () -> AndroidVirtualDisplayDoctor.assertNotFlagSecure(black, "fl=FLAG_SECURE"));
        Assert.assertTrue(secureEx.getMessage().contains("FLAG_SECURE"));
        AndroidVirtualDisplayDoctor.assertNotFlagSecure(black, "fl=KEEP_SCREEN_ON");
        Assert.assertFalse(AndroidVirtualDisplayDoctor.isFlagSecureBlackFrame(black, "fl=KEEP_SCREEN_ON"));
        black.setRGB(0, 0, 0xFFFFFF);
        Assert.assertFalse(AndroidVirtualDisplayDoctor.isFlagSecureBlackFrame(black, "fl=FLAG_SECURE"));
        Assert.assertTrue(AndroidVirtualDisplayDoctor.findOrphanVirtualDisplays(null).isEmpty());
        Assert.assertTrue(AndroidVirtualDisplayDoctor.findOrphanVirtualDisplays(" ").isEmpty());
        Assert.assertFalse(AndroidVirtualDisplayDoctor.isFlagSecureBlackFrame(null, "fl=FLAG_SECURE"));
        Assert.assertFalse(AndroidVirtualDisplayDoctor.isFlagSecureBlackFrame(black, null));
    }
}
