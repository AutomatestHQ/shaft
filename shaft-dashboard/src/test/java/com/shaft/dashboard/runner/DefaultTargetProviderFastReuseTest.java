package com.shaft.dashboard.runner;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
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

        // skipInstallIfPresent alias + bundleId fallback + blank mobileUdid -> "booted"
        AtomicReference<String> seenSim = new AtomicReference<>();
        AtomicReference<String> seenBundle = new AtomicReference<>();
        Map<String, Object> aliasParams = Map.of(
                "bundleId", "com.example.alias",
                "skipInstallIfPresent", true,
                "noReset", true,
                "mobile_noReset", true);
        List<String> aliasProps = DefaultTargetProvider.buildLocalMobileProperties(
                repo, "ios", aliasParams, (sim, bundle) -> {
                    seenSim.set(sim);
                    seenBundle.set(bundle);
                    return true;
                });
        assertEquals("booted", seenSim.get());
        assertEquals("com.example.alias", seenBundle.get());
        assertFalse(aliasProps.stream().anyMatch(p -> p.startsWith("-Dmobile_app=")));
        assertTrue(aliasProps.contains("-Dmobile_noReset=true"));

        List<String> notInstalledProps = DefaultTargetProvider.buildLocalMobileProperties(
                repo, "ios", fastReuseParams, (sim, bundle) -> false);
        assertTrue(notInstalledProps.stream().anyMatch(p -> p.startsWith("-Dmobile_app=")),
                "Opt-in fastReuse must still pass -Dmobile_app when bundle is absent: " + notInstalledProps);

        // Missing or unsafe bundleId disables fastReuse fail-closed
        for (Map<String, Object> badBundle : List.of(
                Map.<String, Object>of("fastReuse", true),
                Map.<String, Object>of("fastReuse", true, "iosBundleId", "-bad-flag"),
                Map.<String, Object>of("fastReuse", true, "iosBundleId", "bad;rm"))) {
            List<String> props = DefaultTargetProvider.buildLocalMobileProperties(
                    repo, "ios", badBundle, (sim, bundle) -> true);
            assertTrue(props.stream().anyMatch(p -> p.startsWith("-Dmobile_app=")),
                    "Invalid/missing bundleId must keep -Dmobile_app: " + badBundle);
        }

        // Unsafe mobileUdid falls back to "booted"
        seenSim.set(null);
        DefaultTargetProvider.buildLocalMobileProperties(
                repo, "ios",
                Map.of("iosBundleId", "com.example.demo", "mobileUdid", "-unsafe", "fastReuse", true),
                (sim, bundle) -> {
                    seenSim.set(sim);
                    return true;
                });
        assertEquals("booted", seenSim.get());

        // Explicit reset overrides (fullReset, mobile_fullReset, noReset=false, mobile_noReset=false)
        for (Map<String, Object> overrideParams : List.of(
                Map.<String, Object>of("iosBundleId", "com.example.demo", "fastReuse", true, "fullReset", true),
                Map.<String, Object>of("iosBundleId", "com.example.demo", "fastReuse", true, "mobile_fullReset", true),
                Map.<String, Object>of("iosBundleId", "com.example.demo", "fastReuse", true, "noReset", false),
                Map.<String, Object>of("iosBundleId", "com.example.demo", "fastReuse", true, "mobile_noReset", false))) {
            List<String> props = DefaultTargetProvider.buildLocalMobileProperties(
                    repo, "ios", overrideParams, (sim, bundle) -> true);
            assertTrue(props.stream().anyMatch(p -> p.startsWith("-Dmobile_app=")),
                    "Explicit clean-reset override must keep -Dmobile_app: " + overrideParams);
            assertFalse(props.contains("-Dmobile_noReset=true"));
        }

        // 3-arg overload exercises default simulator probe (returns false on non-macOS, safe on macOS for unknown bundle)
        List<String> defaultProbeProps = DefaultTargetProvider.buildLocalMobileProperties(
                repo, "ios", Map.of("iosBundleId", "com.example.nonexistent.bundle.8915", "fastReuse", true));
        assertTrue(defaultProbeProps.stream().anyMatch(p -> p.startsWith("-Dmobile_app=")));

        // YAML config mobile.iosBundleId fallback when params omit iosBundleId/bundleId
        Files.writeString(repo.resolve("shaft-dashboard.yaml"),
                "mobile:\n  iosBundleId: com.example.fromyaml\n", StandardCharsets.UTF_8);
        seenBundle.set(null);
        List<String> yamlFallbackProps = DefaultTargetProvider.buildLocalMobileProperties(
                repo, "ios", Map.of("fastReuse", true), (sim, bundle) -> {
                    seenBundle.set(bundle);
                    return true;
                });
        assertEquals("com.example.fromyaml", seenBundle.get());
        assertFalse(yamlFallbackProps.stream().anyMatch(p -> p.startsWith("-Dmobile_app=")));
        assertTrue(yamlFallbackProps.contains("-Dmobile_noReset=true"));

        // Direct probe helper coverage across non-macOS, exit 0, non-zero exit, and missing command
        assertFalse(DefaultTargetProvider.isIosBundleInstalledOnSimulator("Linux", List.of("true")));
        if (!System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT).contains("win")) {
            assertTrue(DefaultTargetProvider.isIosBundleInstalledOnSimulator("Mac OS X", List.of("/bin/sh", "-c", "exit 0")));
            assertFalse(DefaultTargetProvider.isIosBundleInstalledOnSimulator("Mac OS X", List.of("/bin/sh", "-c", "exit 1")));
            assertFalse(DefaultTargetProvider.isIosBundleInstalledOnSimulator("Mac OS X", List.of("definitely-missing-simctl-8915")));
        }
    }
}
