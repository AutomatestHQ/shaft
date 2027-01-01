package com.shaft.dashboard.runner;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DefaultTargetProviderFastReuseTest {

    @Test
    void fastReuseOmitsMobileAppOnlyWhenOptedInAndBundleIsInstalled(@TempDir Path repo) throws Exception {
        Files.writeString(repo.resolve("pom.xml"), "<project/>", StandardCharsets.UTF_8);
        Path appDir = Files.createDirectories(repo.resolve("target/ios/app.app"));
        Files.writeString(appDir.resolve("Info.plist"), "<plist/>", StandardCharsets.UTF_8);

        Map<String, Object> defaultParams = Map.of(
                "iosBundleId", "com.example.demo",
                "mobileUdid", "SIM-UDID-123");
        List<String> defaultProps = DefaultTargetProvider.buildLocalMobileProperties(
                repo, "ios", defaultParams, (sim, bundle) -> true);
        assertTrue(defaultProps.stream().anyMatch(p -> p.startsWith("-Dmobile_app=")),
                "Default clean-install mode must keep -Dmobile_app: " + defaultProps);
        assertFalse(defaultProps.contains("-Dmobile_noReset=true"));

        Map<String, Object> fastReuseParams = Map.of(
                "iosBundleId", "com.example.demo",
                "mobileUdid", "SIM-UDID-123",
                "fastReuse", true);
        List<String> fastReuseProps = DefaultTargetProvider.buildLocalMobileProperties(
                repo, "ios", fastReuseParams, (sim, bundle) -> "SIM-UDID-123".equals(sim) && "com.example.demo".equals(bundle));
        assertFalse(fastReuseProps.stream().anyMatch(p -> p.startsWith("-Dmobile_app=")),
                "Opt-in fastReuse must omit -Dmobile_app when already installed: " + fastReuseProps);
        assertTrue(fastReuseProps.contains("-Dmobile_noReset=true"));

        List<String> notInstalledProps = DefaultTargetProvider.buildLocalMobileProperties(
                repo, "ios", fastReuseParams, (sim, bundle) -> false);
        assertTrue(notInstalledProps.stream().anyMatch(p -> p.startsWith("-Dmobile_app=")),
                "Opt-in fastReuse must still pass -Dmobile_app when bundle is absent: " + notInstalledProps);

        Map<String, Object> fullResetOverride = Map.of(
                "iosBundleId", "com.example.demo",
                "mobileUdid", "SIM-UDID-123",
                "fastReuse", true,
                "fullReset", true);
        List<String> fullResetProps = DefaultTargetProvider.buildLocalMobileProperties(
                repo, "ios", fullResetOverride, (sim, bundle) -> true);
        assertTrue(fullResetProps.stream().anyMatch(p -> p.startsWith("-Dmobile_app=")),
                "Explicit fullReset=true must override fastReuse and keep -Dmobile_app");

        Map<String, Object> noResetFalseOverride = Map.of(
                "iosBundleId", "com.example.demo",
                "mobileUdid", "SIM-UDID-123",
                "fastReuse", true,
                "noReset", false);
        List<String> noResetFalseProps = DefaultTargetProvider.buildLocalMobileProperties(
                repo, "ios", noResetFalseOverride, (sim, bundle) -> true);
        assertTrue(noResetFalseProps.stream().anyMatch(p -> p.startsWith("-Dmobile_app=")),
                "Explicit noReset=false must override fastReuse and keep -Dmobile_app");
    }
}
