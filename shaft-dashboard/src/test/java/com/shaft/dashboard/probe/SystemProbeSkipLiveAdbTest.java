package com.shaft.dashboard.probe;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * D11: unit tests must not spawn a live {@code adb} daemon. The skip flag
 * {@code shaft.dashboard.skipLiveAdb} isolates device discovery from the host {@code adb} CLI.
 *
 * <p>The probe runs in a child JVM whose {@code ANDROID_HOME} points at a fake SDK.
 * The fake {@code adb} writes a marker file if executed, so the assertion does not
 * depend on catching a short-lived host {@code adb devices} process.
 */
class SystemProbeSkipLiveAdbTest {

    @Test
    void skipLiveAdbReturnsNoDevicesAndDoesNotInvokeAdbCli(@TempDir Path temp) throws Exception {
        Path repo = Files.createDirectories(temp.resolve("repo"));
        Files.writeString(repo.resolve("pom.xml"),
                "<project>\n  <description>Android Appium</description>\n</project>\n",
                StandardCharsets.UTF_8);
        Path propsDir = Files.createDirectories(repo.resolve("src/test/resources/properties"));
        Files.writeString(propsDir.resolve("MobileCapabilities.properties"),
                "mobile_platformName=Android\n", StandardCharsets.UTF_8);

        Set<String> stacks = SystemProbe.detectRepoStacks(repo);
        assertTrue(stacks.contains("mobile") || stacks.contains("android"),
                "fixture must activate mobile device probes, got " + stacks);

        Path sdk = Files.createDirectories(temp.resolve("fake-sdk"));
        Path platformTools = Files.createDirectories(sdk.resolve("platform-tools"));
        Path marker = temp.resolve("adb-invoked.txt");
        boolean windows = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
        Path fakeAdb = platformTools.resolve(windows ? "adb.bat" : "adb");
        String script = windows
                ? "@echo off\r\necho invoked>>\"" + marker + "\"\r\necho List of devices attached\r\n"
                : "#!/bin/sh\necho invoked >> '" + marker + "'\necho 'List of devices attached'\n";
        Files.writeString(fakeAdb, script, StandardCharsets.UTF_8);
        if (!windows) {
            fakeAdb.toFile().setExecutable(true);
        }

        Path output = temp.resolve("probe-runtime.txt");
        List<String> command = new ArrayList<>();
        command.add(Path.of(System.getProperty("java.home"), "bin", windows ? "java.exe" : "java").toString());
        command.add("-Dshaft.dashboard.skipLiveAdb=true");
        command.add("-Dtelemetry.enabled=false");
        command.add("-cp");
        command.add(childClasspath());
        command.add(SystemProbeSkipLiveAdbTest.class.getName());
        command.add(repo.toString());
        command.add(output.toString());

        ProcessBuilder pb = new ProcessBuilder(command);
        pb.directory(repo.toFile());
        Map<String, String> env = pb.environment();
        env.put("ANDROID_HOME", sdk.toString());
        env.put("ANDROID_SDK_ROOT", sdk.toString());
        env.put("SHAFT_DASHBOARD_SKIP_LIVE_ADB", "true");
        String pathKey = env.containsKey("Path") ? "Path" : "PATH";
        String existingPath = env.getOrDefault(pathKey, "");
        env.put(pathKey, platformTools + (windows ? ";" : ":") + existingPath);
        pb.redirectErrorStream(true);
        ChildResult result = runWithTimeout(pb, 60);
        assertTrue(result.finished(), "child probe timed out: " + result.output());
        assertEquals(0, result.exitCode(), result.output());
        assertTrue(Files.isRegularFile(output), "child probe must write runtime output: " + result.output());
        assertEquals("[]", Files.readString(output, StandardCharsets.UTF_8).trim());
        assertFalse(Files.exists(marker),
                "skipLiveAdb must not invoke adb; child output: " + result.output());
    }

    private record ChildResult(boolean finished, int exitCode, String output) {}

    private static ChildResult runWithTimeout(ProcessBuilder pb, long timeoutSeconds) throws Exception {
        Process child = pb.start();
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        Thread drainer = new Thread(() -> {
            byte[] buf = new byte[4096];
            try (InputStream in = child.getInputStream()) {
                int read;
                while ((read = in.read(buf)) >= 0) {
                    synchronized (captured) {
                        captured.write(buf, 0, read);
                    }
                }
            } catch (Exception ignored) {
                // Process closed or interrupted during timeout teardown.
            }
        }, "d11-child-stdout-drainer");
        drainer.setDaemon(true);
        drainer.start();
        boolean finished = false;
        try {
            finished = child.waitFor(timeoutSeconds, TimeUnit.SECONDS);
        } finally {
            if (!finished) {
                child.destroyForcibly();
                child.waitFor(5, TimeUnit.SECONDS);
            }
        }
        drainer.join(5000);
        String output;
        synchronized (captured) {
            output = captured.toString(StandardCharsets.UTF_8);
        }
        return new ChildResult(finished, finished ? child.exitValue() : -1, output);
    }

    public static void main(String[] args) throws Exception {
        Path repo = Path.of(args[0]);
        Path output = Path.of(args[1]);
        Map<String, Object> probe = new SystemProbe(repo).probe(false);
        @SuppressWarnings("unchecked")
        Map<String, Object> runtime = (Map<String, Object>) probe.get("runtime");
        Object devices = runtime.get("adbDevices");
        Files.writeString(output, String.valueOf(devices), StandardCharsets.UTF_8);
    }

    private static String childClasspath() {
        String surefire = System.getProperty("surefire.test.class.path");
        if (surefire != null && !surefire.isBlank()) {
            return surefire;
        }
        return System.getProperty("java.class.path");
    }
}
