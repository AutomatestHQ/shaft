package com.shaft.driver;

import org.junit.jupiter.api.Test;
import org.openqa.selenium.MutableCapabilities;
import org.openqa.selenium.Platform;

import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MobileLiveAttachFacadeTest {

    @Test
    void liveAttachOptionsThreadLocalRestoresPreviousStateOnExitAndError() {
        MobileLiveAttachFacade.LiveAttachOptions outer = new MobileLiveAttachFacade.LiveAttachOptions(
                "LIVE", null, null, 8200, null, null, null, null, null);
        MobileLiveAttachFacade.LiveAttachOptions inner = new MobileLiveAttachFacade.LiveAttachOptions(
                "  live_attach  ", null, null, 8201, null, null, null, null, null);
        MobileLiveAttachFacade.LiveAttachOptions launch = new MobileLiveAttachFacade.LiveAttachOptions(
                "LAUNCH", null, null, null, null, null, null, null, null);
        MobileLiveAttachFacade.LiveAttachOptions blank = new MobileLiveAttachFacade.LiveAttachOptions(
                null, null, null, null, null, null, null, null, null);
        MobileLiveAttachFacade.LiveAttachOptions whitespace = new MobileLiveAttachFacade.LiveAttachOptions(
                "   ", null, null, null, null, null, null, null, null);

        assertTrue(outer.isLive());
        assertTrue(inner.isLive());
        assertFalse(launch.isLive());
        assertFalse(blank.isLive());
        assertFalse(whitespace.isLive());

        assertNull(MobileLiveAttachFacade.currentLiveAttachOptions());
        MobileLiveAttachFacade.withLiveAttachOptions(outer, () -> {
            assertEquals(outer, MobileLiveAttachFacade.currentLiveAttachOptions());
            assertThrows(RuntimeException.class, () ->
                    MobileLiveAttachFacade.withLiveAttachOptions(inner, () -> {
                        assertEquals(inner, MobileLiveAttachFacade.currentLiveAttachOptions());
                        throw new RuntimeException("boom");
                    }));
            assertEquals(outer, MobileLiveAttachFacade.currentLiveAttachOptions());
            MobileLiveAttachFacade.withLiveAttachOptions(null,
                    () -> assertNull(MobileLiveAttachFacade.currentLiveAttachOptions()));
            assertEquals(outer, MobileLiveAttachFacade.currentLiveAttachOptions());
        });
        assertNull(MobileLiveAttachFacade.currentLiveAttachOptions());
        assertThrows(NullPointerException.class, () -> MobileLiveAttachFacade.withLiveAttachOptions(outer, null));
    }

    @Test
    void capabilityBuildersValidateInputsAndWindowInfoEnforcesUipiWarning() {
        MutableCapabilities wincoreNoHwnd = MobileLiveAttachFacade.applyWincoreCapabilities(
                new MutableCapabilities(), null, false);
        assertEquals(Platform.WINDOWS, wincoreNoHwnd.getPlatformName());
        assertEquals("Wincore", wincoreNoHwnd.getCapability("appium:automationName"));
        assertNull(wincoreNoHwnd.getCapability("appium:appTopLevelWindow"));

        assertThrows(IllegalArgumentException.class, () ->
                MobileLiveAttachFacade.applyWincoreCapabilities(new MutableCapabilities(), "not-hex", false));

        MutableCapabilities mac2 = MobileLiveAttachFacade.applyMac2Capabilities(new MutableCapabilities(), false);
        assertEquals(Platform.MAC, mac2.getPlatformName());
        assertEquals(false, mac2.getCapability("appium:skipAppKill"));

        MutableCapabilities linuxLaunch = MobileLiveAttachFacade.applyLinuxCapabilities(new MutableCapabilities(), false);
        assertEquals(Platform.LINUX, linuxLaunch.getPlatformName());
        assertNull(linuxLaunch.getCapability("appium:noReset"));
        assertEquals(MobileLiveAttachFacade.LINUX_ATSPI2_HINT, linuxLaunch.getCapability("shaft:accessibilityHint"));

        MutableCapabilities desktopOverride = MobileLiveAttachFacade.applyMobileLiveAttachCapabilities(
                new MutableCapabilities(),
                "windows",
                new MobileLiveAttachFacade.LiveAttachOptions(
                        "LIVE", null, null, null, null, null, null, "0xabc", true));
        assertEquals("0xABC", desktopOverride.getCapability("appium:appTopLevelWindow"));
        assertEquals(true, desktopOverride.getCapability("appium:skipAppKill"));

        MutableCapabilities androidNoDesktop = MobileLiveAttachFacade.applyMobileLiveAttachCapabilities(
                new MutableCapabilities(),
                "android",
                new MobileLiveAttachFacade.LiveAttachOptions(
                        "LIVE", null, null, 8200, null, null, null, "0xabc", true));
        assertNull(androidNoDesktop.getCapability("appium:appTopLevelWindow"));
        assertNull(androidNoDesktop.getCapability("appium:skipAppKill"));
        assertEquals(8200, androidNoDesktop.getCapability("appium:systemPort"));

        MutableCapabilities iosNoDesktop = MobileLiveAttachFacade.applyMobileLiveAttachCapabilities(
                new MutableCapabilities(),
                "ios",
                new MobileLiveAttachFacade.LiveAttachOptions(
                        "LIVE", "http://127.0.0.1:8100", true, null, 8100, null, null, "0xabc", false));
        assertNull(iosNoDesktop.getCapability("appium:appTopLevelWindow"));
        assertNull(iosNoDesktop.getCapability("appium:skipAppKill"));
        assertEquals(8100, iosNoDesktop.getCapability("appium:wdaLocalPort"));

        MutableCapabilities blankPlatformDesktop = MobileLiveAttachFacade.applyMobileLiveAttachCapabilities(
                new MutableCapabilities(),
                null,
                new MobileLiveAttachFacade.LiveAttachOptions(
                        "LAUNCH", null, null, null, null, null, null, "0x12", false));
        assertEquals("0x12", blankPlatformDesktop.getCapability("appium:appTopLevelWindow"));
        assertEquals(false, blankPlatformDesktop.getCapability("appium:skipAppKill"));

        MutableCapabilities emptyDesktop = MobileLiveAttachFacade.applyMobileLiveAttachCapabilities(
                new MutableCapabilities(),
                "linux",
                new MobileLiveAttachFacade.LiveAttachOptions(
                        "LAUNCH", null, null, null, null, null, null, null, null));
        assertNull(emptyDesktop.getCapability("appium:appTopLevelWindow"));
        assertNull(emptyDesktop.getCapability("appium:skipAppKill"));

        MutableCapabilities androidLaunch = MobileLiveAttachFacade.applyMobileLiveAttachCapabilities(
                new MutableCapabilities(),
                "android",
                new MobileLiveAttachFacade.LiveAttachOptions(
                        "LAUNCH", null, null, 1, null, 65_535, 0, null, null));
        assertNull(androidLaunch.getCapability("appium:dontStopAppOnReset"));
        assertNull(androidLaunch.getCapability("appium:noReset"));
        assertEquals(1, androidLaunch.getCapability("appium:systemPort"));
        assertEquals(65_535, androidLaunch.getCapability("appium:chromedriverPort"));
        assertEquals(0, androidLaunch.getCapability("appium:displayId"));

        MutableCapabilities iosBlankWda = MobileLiveAttachFacade.applyMobileLiveAttachCapabilities(
                new MutableCapabilities(),
                "ios",
                new MobileLiveAttachFacade.LiveAttachOptions(
                        "LAUNCH", "   ", null, null, null, null, null, null, null));
        assertNull(iosBlankWda.getCapability("appium:webDriverAgentUrl"));
        assertNull(iosBlankWda.getCapability("appium:usePreinstalledWDA"));
        assertNull(iosBlankWda.getCapability("appium:wdaLocalPort"));

        assertThrows(IllegalArgumentException.class, () ->
                MobileLiveAttachFacade.applyMobileLiveAttachCapabilities(
                        new MutableCapabilities(),
                        "android",
                        new MobileLiveAttachFacade.LiveAttachOptions(
                                "LIVE", null, null, 0, null, null, null, null, null)));
        assertThrows(IllegalArgumentException.class, () ->
                MobileLiveAttachFacade.applyMobileLiveAttachCapabilities(
                        new MutableCapabilities(),
                        "android",
                        new MobileLiveAttachFacade.LiveAttachOptions(
                                "LIVE", null, null, null, null, 65_536, null, null, null)));
        assertThrows(IllegalArgumentException.class, () ->
                MobileLiveAttachFacade.applyMobileLiveAttachCapabilities(
                        new MutableCapabilities(),
                        "android",
                        new MobileLiveAttachFacade.LiveAttachOptions(
                                "LIVE", null, null, null, null, null, -1, null, null)));
        assertThrows(IllegalArgumentException.class, () ->
                MobileLiveAttachFacade.applyMobileLiveAttachCapabilities(
                        new MutableCapabilities(),
                        "ios",
                        new MobileLiveAttachFacade.LiveAttachOptions(
                                "LIVE", "ftp://127.0.0.1:8100", null, null, null, null, null, null, null)));
        assertThrows(IllegalArgumentException.class, () ->
                MobileLiveAttachFacade.applyMobileLiveAttachCapabilities(
                        new MutableCapabilities(),
                        "ios",
                        new MobileLiveAttachFacade.LiveAttachOptions(
                                "LIVE", "//127.0.0.1:8100", null, null, null, null, null, null, null)));
        assertThrows(IllegalArgumentException.class, () ->
                MobileLiveAttachFacade.applyMobileLiveAttachCapabilities(
                        new MutableCapabilities(),
                        "ios",
                        new MobileLiveAttachFacade.LiveAttachOptions(
                                "LIVE", "http:///path", null, null, null, null, null, null, null)));
        assertThrows(IllegalArgumentException.class, () ->
                MobileLiveAttachFacade.applyMobileLiveAttachCapabilities(
                        new MutableCapabilities(),
                        "ios",
                        new MobileLiveAttachFacade.LiveAttachOptions(
                                "LIVE", "http://bad host", null, null, null, null, null, null, null)));

        MobileLiveAttachFacade.WindowInfo elevated = new MobileLiveAttachFacade.WindowInfo(
                "0x1", 99L, null, null, true, "");
        assertEquals(MobileLiveAttachFacade.ELEVATED_TARGET_UIPI_BLOCKED, elevated.warningCode());
        assertEquals("", elevated.title());
        assertEquals("", elevated.processName());

        MobileLiveAttachFacade.WindowInfo standard = new MobileLiveAttachFacade.WindowInfo(
                null, 100L, "App", "app.exe", false, "ignored");
        assertEquals("", standard.hwndHex());
        assertEquals("", standard.warningCode());

        List<MobileLiveAttachFacade.WindowInfo> windows = MobileLiveAttachFacade.enumerateWindows();
        if (!System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win")) {
            assertTrue(windows.isEmpty());
        }
    }
}
