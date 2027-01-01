package com.shaft.driver.internal.DriverFactory;

import com.shaft.driver.DriverFactory;
import com.shaft.properties.internal.MobileProcessArguments;
import com.shaft.properties.internal.Properties;
import com.shaft.properties.internal.ThreadLocalPropertiesManager;
import org.openqa.selenium.MutableCapabilities;
import org.testng.Assert;
import org.testng.annotations.AfterMethod;
import org.testng.annotations.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Unit tests for #8915 (typed Mobile iOS fast-reuse properties + useNewWDA=false default) and #8871
 * (opt-in orphaned Appium 2/3 session cleanup, prebuilt-WDA .xctestrun SDK mismatch detection, and
 * typed MobileProcessArguments builder).
 */
public class MobileErgonomicsAndPreflightUnitTest {

    @AfterMethod(alwaysRun = true)
    public void cleanupThreadLocalProperties() {
        ThreadLocalPropertiesManager.clear();
    }

    @Test
    public void mobileTypedFastReusePropertiesAndProcessArgumentsBuilderRoundTrip() {
        MobileProcessArguments procArgs = MobileProcessArguments.builder()
                .arg("-AppleLanguages")
                .args(List.of("(en)", "-UITestMode"))
                .env("ENV", "staging")
                .env(Map.of("SKIP_ONBOARDING", "1"))
                .build();

        Properties.mobile.set()
                .noReset(true)
                .fullReset(false)
                .useNewWDA(false)
                .usePrebuiltWDA(true)
                .derivedDataPath("/tmp/wda-dd")
                .dontStopAppOnReset(true)
                .cleanupOrphanedSessions(true)
                .processArguments(procArgs);

        Assert.assertTrue(Properties.mobile.noReset());
        Assert.assertFalse(Properties.mobile.fullReset());
        Assert.assertFalse(Properties.mobile.useNewWDA());
        Assert.assertTrue(Properties.mobile.usePrebuiltWDA());
        Assert.assertEquals(Properties.mobile.derivedDataPath(), "/tmp/wda-dd");
        Assert.assertTrue(Properties.mobile.dontStopAppOnReset());
        Assert.assertTrue(Properties.mobile.cleanupOrphanedSessions());

        Object coerced = OptionsManager.coerceAppiumCapabilityValue("appium:processArguments", procArgs.toJson());
        Assert.assertTrue(coerced instanceof Map<?, ?>);
        Map<?, ?> map = (Map<?, ?>) coerced;
        Assert.assertEquals(map.get("args"), List.of("-AppleLanguages", "(en)", "-UITestMode"));
        Assert.assertEquals(((Map<?, ?>) map.get("env")).get("ENV"), "staging");
        Assert.assertFalse(procArgs.isEmpty());
    }

    @Test
    public void optionsManagerDefaultsUseNewWdaFalseWhenUsePrebuiltWdaIsTrueUnlessOverridden() {
        ThreadLocalPropertiesManager.setProperty("targetOperatingSystem", "IOS");
        ThreadLocalPropertiesManager.setProperty("executionAddress", "http://127.0.0.1:4723");
        ThreadLocalPropertiesManager.setProperty("mobile_bundleId", "com.example.ios");
        ThreadLocalPropertiesManager.setProperty("mobile_usePrebuiltWDA", "true");
        ThreadLocalPropertiesManager.setProperty("mobile_cleanupOrphanedSessions", "true");

        OptionsManager om = new OptionsManager();
        om.setDriverOptions(DriverFactory.DriverType.APPIUM_MOBILE_NATIVE, new MutableCapabilities());
        Assert.assertEquals(om.getAppiumCapabilities().getCapability("appium:usePrebuiltWDA"), Boolean.TRUE);
        Assert.assertEquals(om.getAppiumCapabilities().getCapability("appium:useNewWDA"), Boolean.FALSE);
        Assert.assertNull(om.getAppiumCapabilities().getCapability("appium:cleanupOrphanedSessions"));

        // Explicit override mobile_useNewWDA=true is preserved
        ThreadLocalPropertiesManager.setProperty("mobile_useNewWDA", "true");
        OptionsManager overridden = new OptionsManager();
        overridden.setDriverOptions(DriverFactory.DriverType.APPIUM_MOBILE_NATIVE, new MutableCapabilities());
        Assert.assertEquals(overridden.getAppiumCapabilities().getCapability("appium:useNewWDA"), Boolean.TRUE);
    }

    @Test
    public void orphanedSessionCleanupSupportsAppium3AndAppium2Fallback() {
        List<String> callsV3 = new ArrayList<>();
        int deletedV3 = MobilePreflight.cleanupOrphanedSessions("http://127.0.0.1:4723", (method, uri) -> {
            callsV3.add(method + " " + uri.getPath());
            if ("GET".equals(method) && "/appium/sessions".equals(uri.getPath())) {
                return new MobilePreflight.Response(200,
                        "{\"value\":[{\"id\":\"sess-1\"},{\"sessionId\":\"sess-2\"},{\"id\":\"sess-3\"}]}");
            }
            if ("DELETE".equals(method) && "/session/sess-2".equals(uri.getPath())) {
                throw new java.io.IOException("simulated transient reset on sess-2");
            }
            return new MobilePreflight.Response(200, "{\"value\":null}");
        });
        Assert.assertEquals(deletedV3, 2);
        Assert.assertEquals(callsV3, List.of(
                "GET /appium/sessions", "DELETE /session/sess-1", "DELETE /session/sess-2", "DELETE /session/sess-3"));

        List<String> callsV2 = new ArrayList<>();
        int deletedV2 = MobilePreflight.cleanupOrphanedSessions("http://127.0.0.1:4723", (method, uri) -> {
            callsV2.add(method + " " + uri.getPath());
            if ("GET".equals(method) && "/appium/sessions".equals(uri.getPath())) {
                return new MobilePreflight.Response(404, "{}");
            }
            if ("GET".equals(method) && "/sessions".equals(uri.getPath())) {
                return new MobilePreflight.Response(200, "{\"value\":[{\"id\":\"legacy-42\"}]}");
            }
            return new MobilePreflight.Response(200, "{}");
        });
        Assert.assertEquals(deletedV2, 1);
        Assert.assertEquals(callsV2, List.of("GET /appium/sessions", "GET /sessions", "DELETE /session/legacy-42"));

        // Non-local endpoints are never touched
        Assert.assertEquals(MobilePreflight.cleanupOrphanedSessions("https://hub-cloud.browserstack.com/wd/hub",
                (m, u) -> {
                    throw new AssertionError("Remote hub must not be queried");
                }), 0);
    }

    @Test
    public void prebuiltWdaXctestrunSdkMismatchIsDetected() throws Exception {
        Path dd = Files.createTempDirectory("shaft-wda-dd-");
        try {
            Path products = Files.createDirectories(dd.resolve("Build/Products"));
            Files.writeString(products.resolve("WebDriverAgentRunner_iphonesimulator26.0-arm64.xctestrun"), "<plist/>");

            Optional<String> match = IosMobilePreflight.checkPrebuiltWdaSdkMismatch(dd.toString(), true, "26.2");
            Assert.assertTrue(match.isEmpty(), "Matching major SDK 26 must not warn: " + match);

            Optional<String> mismatch = IosMobilePreflight.checkPrebuiltWdaSdkMismatch(dd.toString(), true, "27.0");
            Assert.assertTrue(mismatch.isPresent(), "Mismatched SDK 26 vs 27 must emit warning");
            Assert.assertTrue(mismatch.get().contains("iphonesimulator SDK major(s) [26]"), mismatch.get());
            Assert.assertTrue(mismatch.get().contains("27.0"), mismatch.get());

            Optional<String> disabled = IosMobilePreflight.checkPrebuiltWdaSdkMismatch(dd.toString(), false, "27.0");
            Assert.assertTrue(disabled.isEmpty(), "Disabled prebuilt WDA must not warn");

            Optional<String> invalidPath = IosMobilePreflight.checkPrebuiltWdaSdkMismatch("bad\0path", true, "27.0");
            Assert.assertTrue(invalidPath.isPresent(), "Malformed derivedDataPath must warn instead of throwing");
        } finally {
            try (var walk = Files.walk(dd)) {
                for (Path p : walk.sorted(java.util.Comparator.reverseOrder()).toList()) {
                    Files.deleteIfExists(p);
                }
            }
        }
    }
}
