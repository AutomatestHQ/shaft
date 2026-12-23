package com.shaft.mcp;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Live mobile device catalog resolver, boot-readiness probe parser, forwarder-PID teardown helper,
 * and {@code job-to-device} Allure v2 provenance builder (#8562). Never guesses UDIDs or API levels.
 */
public final class DeviceCatalogResolver {
    /** One live device catalog entry discovered from adb, emulator, or cloud inventory. */
    public record DeviceEntry(String udidOrCodename, String displayName, String platformVersion, String lane) {
    }

    private DeviceCatalogResolver() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * Resolves a human marketing name against live catalog entries, failing fast when missing or ambiguous.
     */
    public static DeviceEntry resolveExact(String requestedName, List<DeviceEntry> liveCatalog) {
        if (requestedName == null || requestedName.isBlank()) {
            throw new IllegalArgumentException("Device name is required.");
        }
        String needle = requestedName.trim().toLowerCase(Locale.ROOT);
        List<DeviceEntry> matches = new ArrayList<>();
        for (DeviceEntry entry : liveCatalog == null ? List.<DeviceEntry>of() : liveCatalog) {
            if (entry.displayName().toLowerCase(Locale.ROOT).equals(needle)
                    || entry.udidOrCodename().toLowerCase(Locale.ROOT).equals(needle)) {
                matches.add(entry);
            }
        }
        if (matches.isEmpty()) {
            throw new IllegalArgumentException("Device not found in live catalog (no guessed UDIDs): " + requestedName);
        }
        if (matches.size() > 1) {
            throw new IllegalStateException("Ambiguous device match (" + matches.size()
                    + " API versions) for '" + requestedName + "'; pin exact platformVersion/UDID.");
        }
        return matches.getFirst();
    }

    /** Parses {@code adb shell getprop sys.boot_completed} and {@code ro.build.version.sdk} readiness output. */
    public static boolean isBootReady(String bootCompleted, String sdkVersion) {
        if (!"1".equals(bootCompleted == null ? "" : bootCompleted.trim())) {
            return false;
        }
        try {
            return Integer.parseInt(sdkVersion == null ? "" : sdkVersion.trim()) >= 21;
        } catch (NumberFormatException ex) {
            return false;
        }
    }

    /** Builds deterministic {@code setup_stop} teardown commands for journaled forwarder PIDs and adb disconnect. */
    public static List<List<String>> teardownCommands(List<Long> forwarderPids, String adbTarget) {
        List<List<String>> commands = new ArrayList<>();
        boolean win = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
        for (Long pid : forwarderPids == null ? List.<Long>of() : forwarderPids) {
            if (pid != null && pid > 0L) {
                commands.add(win
                        ? List.of("taskkill", "/PID", String.valueOf(pid), "/T", "/F")
                        : List.of("kill", "-TERM", String.valueOf(pid)));
            }
        }
        if (adbTarget != null && !adbTarget.isBlank() && adbTarget.contains(":")
                && !adbTarget.trim().startsWith("-")) {
            commands.add(List.of("adb", "disconnect", adbTarget.trim()));
        }
        return List.copyOf(commands);
    }

    /** Builds a deterministic {@code job-to-device} Allure v2 provenance manifest map. */
    public static Map<String, Object> jobToDeviceManifest(
            String jobId, DeviceEntry device, List<String> artifactPaths) {
        Map<String, Object> manifest = new LinkedHashMap<>();
        manifest.put("schemaVersion", "2.0");
        manifest.put("jobId", jobId);
        manifest.put("deviceId", device.udidOrCodename());
        manifest.put("displayName", device.displayName());
        manifest.put("platformVersion", device.platformVersion());
        manifest.put("lane", device.lane());
        manifest.put("artifacts", artifactPaths == null ? List.of() : List.copyOf(artifactPaths));
        return manifest;
    }
}
