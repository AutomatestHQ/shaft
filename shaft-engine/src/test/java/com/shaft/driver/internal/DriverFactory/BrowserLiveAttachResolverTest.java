package com.shaft.driver.internal.DriverFactory;

import com.shaft.driver.internal.DriverFactory.BrowserLiveAttachResolver.AttachMode;
import com.shaft.driver.internal.DriverFactory.BrowserLiveAttachResolver.DevToolsActivePort;
import org.openqa.selenium.WebDriver;
import org.testng.Assert;
import org.testng.annotations.AfterMethod;
import org.testng.annotations.BeforeMethod;
import org.testng.annotations.Test;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

public class BrowserLiveAttachResolverTest {
    private Path tempDir;

    @BeforeMethod
    public void setUp() throws IOException {
        tempDir = Files.createTempDirectory("shaft-live-attach-test-");
    }

    @AfterMethod
    public void tearDown() throws IOException {
        if (tempDir != null && Files.exists(tempDir)) {
            try (Stream<Path> walk = Files.walk(tempDir)) {
                walk.sorted(Comparator.reverseOrder()).forEach(path -> {
                    try {
                        Files.deleteIfExists(path);
                    } catch (IOException ignored) {
                        // best-effort cleanup
                    }
                });
            }
        }
    }

    @Test
    public void attachModeIsLiveHelperMatchesOwnership() {
        Assert.assertFalse(AttachMode.LAUNCH.isLive());
        Assert.assertFalse(AttachMode.PERSISTENT_PROFILE.isLive());
        Assert.assertTrue(AttachMode.LIVE_CHROME_AUTO_CONNECT.isLive());
        Assert.assertTrue(AttachMode.LIVE_CDP_ENDPOINT.isLive());
    }

    @Test
    public void parseDevToolsActivePortBuildsDirectLoopbackWebSocketUrl() throws IOException {
        Path file = tempDir.resolve("DevToolsActivePort");
        Files.writeString(file, "9222\n/devtools/browser/1111-2222-3333\n", StandardCharsets.UTF_8);

        DevToolsActivePort parsed = BrowserLiveAttachResolver.parseDevToolsActivePort(file);

        Assert.assertEquals(parsed.port(), 9222);
        Assert.assertEquals(parsed.wsPath(), "/devtools/browser/1111-2222-3333");
        Assert.assertEquals(parsed.webSocketUrl(), "ws://127.0.0.1:9222/devtools/browser/1111-2222-3333");
        Assert.assertEquals(parsed.sourceFile(), file);
    }

    @Test
    public void parseDevToolsActivePortAcceptsCrlfLineEndings() throws IOException {
        Path file = tempDir.resolve("DevToolsActivePort");
        Files.writeString(file, "1\r\n/devtools/page/abc\r\n", StandardCharsets.UTF_8);

        DevToolsActivePort parsed = BrowserLiveAttachResolver.parseDevToolsActivePort(file);

        Assert.assertEquals(parsed.port(), 1);
        Assert.assertEquals(parsed.webSocketUrl(), "ws://127.0.0.1:1/devtools/page/abc");
    }

    @Test
    public void parseDevToolsActivePortRejectsInvalidPorts() throws IOException {
        List<String> invalidPorts = List.of("", "0", "65536", "-9222", "09222", "9222 ", " 9222", "abc", "9222/extra");
        for (int i = 0; i < invalidPorts.size(); i++) {
            Path file = tempDir.resolve("port-" + i);
            Files.writeString(file, invalidPorts.get(i) + "\n/devtools/browser/id\n", StandardCharsets.UTF_8);
            Assert.assertThrows(IllegalArgumentException.class,
                    () -> BrowserLiveAttachResolver.parseDevToolsActivePort(file));
        }
    }

    @Test
    public void parseDevToolsActivePortRejectsBadWsPathInjection() throws IOException {
        List<String> invalidPaths = List.of(
                "",
                "/devtools/",
                "/json/version",
                "ws://evil.example/devtools/browser/id",
                "/devtools/browser/id?token=x",
                "/devtools/browser/id#frag",
                "/devtools/browser/id HTTP/1.1",
                "/devtools/browser/id\tbad",
                "/devtools/browser/../../etc/passwd",
                "/devtools/browser/a\\b",
                "/devtools/browser/a://b"
        );
        for (int i = 0; i < invalidPaths.size(); i++) {
            Path file = tempDir.resolve("ws-" + i);
            Files.writeString(file, "9222\n" + invalidPaths.get(i) + "\n", StandardCharsets.UTF_8);
            Assert.assertThrows(IllegalArgumentException.class,
                    () -> BrowserLiveAttachResolver.parseDevToolsActivePort(file));
        }
    }

    @Test
    public void parseDevToolsActivePortThrowsForMissingFile() {
        Assert.assertThrows(NoSuchFileException.class,
                () -> BrowserLiveAttachResolver.parseDevToolsActivePort(tempDir.resolve("missing")));
    }

    @Test
    public void parseDevToolsActivePortRejectsOversizedFile() throws IOException {
        Path file = tempDir.resolve("huge");
        Files.writeString(file, "9222\n/devtools/browser/" + "a".repeat(9_000), StandardCharsets.UTF_8);
        Assert.assertThrows(IllegalArgumentException.class,
                () -> BrowserLiveAttachResolver.parseDevToolsActivePort(file));
    }

    @Test
    public void parseDevToolsActivePortRejectsTruncatedSingleLineFile() throws IOException {
        Path file = tempDir.resolve("single-line");
        Files.writeString(file, "9222\n", StandardCharsets.UTF_8);
        Assert.assertThrows(IllegalArgumentException.class,
                () -> BrowserLiveAttachResolver.parseDevToolsActivePort(file));
    }

    @Test
    public void devToolsActivePortRecordValidatesBoundsDirectly() {
        Path source = tempDir.resolve("DevToolsActivePort");
        Assert.assertThrows(IllegalArgumentException.class,
                () -> new DevToolsActivePort(0, "/devtools/browser/id", "ws://127.0.0.1:0/devtools/browser/id", source));
        Assert.assertThrows(IllegalArgumentException.class,
                () -> new DevToolsActivePort(70_000, "/devtools/browser/id", "ws://127.0.0.1:70000/devtools/browser/id", source));
        Assert.assertThrows(IllegalArgumentException.class,
                () -> new DevToolsActivePort(9222, "/devtools/browser/id", " ", source));
        Assert.assertThrows(IllegalArgumentException.class,
                () -> new DevToolsActivePort(9222, "/bad/path", "ws://127.0.0.1:9222/bad/path", source));
    }

    @Test
    public void defaultCandidatesMatchEachOperatingSystem() {
        Path home = Path.of("home", "tester");
        List<Path> linux = BrowserLiveAttachResolver.defaultDevToolsActivePortCandidates("Linux", home, null);
        Assert.assertEquals(linux, List.of(
                home.resolve(Path.of(".config", "google-chrome", "DevToolsActivePort")),
                home.resolve(Path.of(".config", "chromium", "DevToolsActivePort")),
                home.resolve(Path.of(".config", "microsoft-edge", "DevToolsActivePort"))));

        List<Path> mac = BrowserLiveAttachResolver.defaultDevToolsActivePortCandidates("Mac OS X", home, null);
        Assert.assertEquals(mac, List.of(
                home.resolve(Path.of("Library", "Application Support", "Google", "Chrome", "DevToolsActivePort"))));

        String localAppData = tempDir.resolve("Local").toString();
        List<Path> windows = BrowserLiveAttachResolver.defaultDevToolsActivePortCandidates("Windows 11", home, localAppData);
        Assert.assertEquals(windows, List.of(
                Path.of(localAppData, "Google", "Chrome", "User Data", "DevToolsActivePort")));

        Assert.assertTrue(BrowserLiveAttachResolver.defaultDevToolsActivePortCandidates("Windows 11", home, "").isEmpty());
        Assert.assertTrue(BrowserLiveAttachResolver.defaultDevToolsActivePortCandidates("Windows 11", home, "bad\0path").isEmpty());
        Assert.assertTrue(BrowserLiveAttachResolver.defaultDevToolsActivePortCandidates("Linux", null, null).isEmpty());
        Assert.assertFalse(BrowserLiveAttachResolver.defaultDevToolsActivePortCandidates().isEmpty());
    }

    @Test
    public void resolveAndDiscoverExplicitUserDataDir() throws IOException {
        Path userData = tempDir.resolve("chrome-profile");
        Files.createDirectories(userData);
        Assert.assertEquals(BrowserLiveAttachResolver.resolveActivePortFile(userData.toString()),
                userData.resolve("DevToolsActivePort"));
        Assert.assertTrue(BrowserLiveAttachResolver.discoverDevToolsActivePort(userData.toString()).isEmpty());

        Files.writeString(userData.resolve("DevToolsActivePort"), "9333\n/devtools/browser/xyz\n", StandardCharsets.UTF_8);
        Optional<DevToolsActivePort> found = BrowserLiveAttachResolver.discoverDevToolsActivePort(userData.toString());
        Assert.assertTrue(found.isPresent());
        Assert.assertEquals(found.get().webSocketUrl(), "ws://127.0.0.1:9333/devtools/browser/xyz");

        Assert.assertThrows(IllegalArgumentException.class, () -> BrowserLiveAttachResolver.resolveActivePortFile(null));
        Assert.assertThrows(IllegalArgumentException.class, () -> BrowserLiveAttachResolver.resolveActivePortFile("  "));
        Assert.assertThrows(IllegalArgumentException.class,
                () -> BrowserLiveAttachResolver.resolveActivePortFile(userData + "\0bad"));
        Assert.assertThrows(IllegalArgumentException.class,
                () -> BrowserLiveAttachResolver.discoverDevToolsActivePort(userData + "\0bad"));
    }

    @Test
    public void discoverUsesDefaultCandidatesWhenUserDataDirIsUnset() throws IOException {
        Path fakeHome = tempDir.resolve("fake-home");
        Path chromeDir = fakeHome.resolve(Path.of(".config", "google-chrome"));
        Files.createDirectories(chromeDir);
        String originalHome = System.getProperty("user.home");
        String originalOs = System.getProperty("os.name");
        try {
            System.setProperty("user.home", fakeHome.toString());
            System.setProperty("os.name", "Linux");
            Assert.assertTrue(BrowserLiveAttachResolver.discoverDevToolsActivePort(null).isEmpty());

            Files.writeString(chromeDir.resolve("DevToolsActivePort"), "9444\n/devtools/browser/home\n", StandardCharsets.UTF_8);
            Optional<DevToolsActivePort> found = BrowserLiveAttachResolver.discoverDevToolsActivePort(" ");
            Assert.assertTrue(found.isPresent());
            Assert.assertEquals(found.get().port(), 9444);
        } finally {
            System.setProperty("user.home", originalHome);
            System.setProperty("os.name", originalOs);
        }
    }

    @Test
    public void validateCdpEndpointAcceptsLoopbackSchemesAndEnforcesNonLoopbackOptIn() {
        Assert.assertEquals(
                BrowserLiveAttachResolver.validateCdpEndpoint("ws://127.0.0.1:9222/devtools/browser/abc", false),
                URI.create("ws://127.0.0.1:9222/devtools/browser/abc"));
        Assert.assertEquals(
                BrowserLiveAttachResolver.validateCdpEndpoint("wss://localhost:9222/devtools/browser/abc", false).getHost(),
                "localhost");
        Assert.assertEquals(
                BrowserLiveAttachResolver.validateCdpEndpoint("http://[::1]:9222", false).getPort(),
                9222);
        Assert.assertEquals(
                BrowserLiveAttachResolver.validateCdpEndpoint("https://127.0.1.1:9443", false).getScheme(),
                "https");
        Assert.assertEquals(
                BrowserLiveAttachResolver.validateCdpEndpoint("wss://[::ffff:127.0.0.1]:9222", false).getHost(),
                "[::ffff:127.0.0.1]");
        Assert.assertEquals(
                BrowserLiveAttachResolver.validateCdpEndpoint("ws://192.168.1.50:9222/devtools/browser/r", true).getHost(),
                "192.168.1.50");
    }

    @Test
    public void validateCdpEndpointRejectsBadSchemesHostsControlCharsAndNonLoopbackByDefault() {
        List<String> alwaysInvalid = List.of(
                "",
                "   ",
                "file:///etc/passwd",
                "ftp://127.0.0.1:9222",
                "javascript://127.0.0.1/%0aalert(1)",
                "ws:///devtools/browser/abc",
                "ws://127.0.0.1:70000/devtools/browser/abc",
                "ws://127.0.0.1:9222/devtools\r\nInjected: 1",
                "ws://127.0.0.1:9222/with space",
                "http://bad host:9222"
        );
        for (String endpoint : alwaysInvalid) {
            Assert.assertThrows(IllegalArgumentException.class,
                    () -> BrowserLiveAttachResolver.validateCdpEndpoint(endpoint, true));
        }

        List<String> nonLoopback = List.of(
                "ws://192.168.1.50:9222/devtools/browser/r",
                "ws://0.0.0.0:9222",
                "ws://localhost.evil.example:9222",
                "ws://127.0.0.1.evil.example:9222",
                "ws://0177.0.0.1:9222",
                "ws://127.256.0.1:9222",
                "ws://[::ffff:192.168.1.1]:9222"
        );
        for (String endpoint : nonLoopback) {
            Assert.assertThrows(IllegalArgumentException.class,
                    () -> BrowserLiveAttachResolver.validateCdpEndpoint(endpoint, false));
        }
        Assert.assertThrows(IllegalArgumentException.class, () -> BrowserLiveAttachResolver.validateCdpEndpoint(null, true));
        Assert.assertFalse(BrowserLiveAttachResolver.isLoopbackHost(null));
        Assert.assertFalse(BrowserLiveAttachResolver.isLoopbackHost(" "));
    }

    @Test
    public void resolvePersistentProfileDirSanitizesNamesAndSetsOwnerOnlyPermissionsOnPosix() throws IOException {
        Path base = tempDir.resolve("profiles");
        Path resolved = BrowserLiveAttachResolver.resolvePersistentProfileDir(base, "my_Profile-1.0");
        Assert.assertEquals(resolved, base.toAbsolutePath().normalize().resolve("my_Profile-1.0"));
        Assert.assertTrue(Files.isDirectory(resolved));

        if (resolved.getFileSystem().supportedFileAttributeViews().contains("posix")) {
            Set<PosixFilePermission> expected = PosixFilePermissions.fromString("rwx------");
            Assert.assertEquals(Files.getPosixFilePermissions(resolved), expected);
            Assert.assertEquals(Files.getPosixFilePermissions(base), expected);
        }

        List<String> badNames = List.of("", ".", "..", "a..b", "a/b", "a\\b", "bad name", "semi;colon", "../escape");
        for (String bad : badNames) {
            Assert.assertThrows(IllegalArgumentException.class,
                    () -> BrowserLiveAttachResolver.resolvePersistentProfileDir(base, bad));
        }
        Assert.assertThrows(IllegalArgumentException.class,
                () -> BrowserLiveAttachResolver.resolvePersistentProfileDir(base, null));

        String originalHome = System.getProperty("user.home");
        try {
            System.setProperty("user.home", tempDir.toString());
            Path defaultResolved = BrowserLiveAttachResolver.resolvePersistentProfileDir("ci-profile");
            Assert.assertEquals(defaultResolved,
                    tempDir.toAbsolutePath().normalize().resolve(Path.of(".shaft", "browser-profiles", "ci-profile")));
            Assert.assertTrue(Files.isDirectory(defaultResolved));
        } finally {
            System.setProperty("user.home", originalHome);
        }
    }

    @Test
    public void validateAttachConsentTimeoutMsBoundsValues() {
        Assert.assertEquals(BrowserLiveAttachResolver.DEFAULT_ATTACH_CONSENT_TIMEOUT_MS, 15_000);
        Assert.assertEquals(BrowserLiveAttachResolver.validateAttachConsentTimeoutMs(1), 1);
        Assert.assertEquals(
                BrowserLiveAttachResolver.validateAttachConsentTimeoutMs(BrowserLiveAttachResolver.DEFAULT_ATTACH_CONSENT_TIMEOUT_MS),
                15_000);
        Assert.assertEquals(
                BrowserLiveAttachResolver.validateAttachConsentTimeoutMs(BrowserLiveAttachResolver.MAX_ATTACH_CONSENT_TIMEOUT_MS),
                BrowserLiveAttachResolver.MAX_ATTACH_CONSENT_TIMEOUT_MS);
        Assert.assertThrows(IllegalArgumentException.class, () -> BrowserLiveAttachResolver.validateAttachConsentTimeoutMs(0));
        Assert.assertThrows(IllegalArgumentException.class, () -> BrowserLiveAttachResolver.validateAttachConsentTimeoutMs(-10));
        Assert.assertThrows(IllegalArgumentException.class,
                () -> BrowserLiveAttachResolver.validateAttachConsentTimeoutMs(BrowserLiveAttachResolver.MAX_ATTACH_CONSENT_TIMEOUT_MS + 1));
    }

    @Test
    public void attachModeLifecycleAndDetachOnlyCloseDoNotQuitLiveBrowser() {
        int baseline = BrowserLiveAttachResolver.trackedDriverCount();
        AtomicInteger closeCalls = new AtomicInteger();
        AtomicInteger quitCalls = new AtomicInteger();
        WebDriver liveDriver = stubDriver(closeCalls, quitCalls);

        Assert.assertEquals(BrowserLiveAttachResolver.getAttachMode(null), AttachMode.LAUNCH);
        Assert.assertFalse(BrowserLiveAttachResolver.isLiveAttached(null));
        BrowserLiveAttachResolver.clearAttachMode(null);

        BrowserLiveAttachResolver.markAttachMode(liveDriver, AttachMode.LIVE_CHROME_AUTO_CONNECT);
        Assert.assertEquals(BrowserLiveAttachResolver.getAttachMode(liveDriver), AttachMode.LIVE_CHROME_AUTO_CONNECT);
        Assert.assertTrue(BrowserLiveAttachResolver.isLiveAttached(liveDriver));
        Assert.assertEquals(BrowserLiveAttachResolver.trackedDriverCount(), baseline + 1);

        DriverFactoryHelper helper = new DriverFactoryHelper(liveDriver);
        helper.closeDriver();

        Assert.assertEquals(closeCalls.get(), 0);
        Assert.assertEquals(quitCalls.get(), 0);
        Assert.assertEquals(BrowserLiveAttachResolver.getAttachMode(liveDriver), AttachMode.LAUNCH);
        Assert.assertFalse(BrowserLiveAttachResolver.isLiveAttached(liveDriver));
        Assert.assertEquals(BrowserLiveAttachResolver.trackedDriverCount(), baseline);
    }

    @Test
    public void quitAndClearLocalDriverAndCloseLeakedDriversSkipQuitForLiveAttached() {
        int baseline = BrowserLiveAttachResolver.trackedDriverCount();
        AtomicInteger closeCalls = new AtomicInteger();
        AtomicInteger quitCalls = new AtomicInteger();
        WebDriver liveDriver = stubDriver(closeCalls, quitCalls);

        BrowserLiveAttachResolver.markAttachMode(liveDriver, AttachMode.LIVE_CDP_ENDPOINT);
        DriverFactoryHelper helper = new DriverFactoryHelper();
        helper.setDriver(liveDriver);
        helper.quitAndClearLocalDriver();

        Assert.assertEquals(closeCalls.get(), 0);
        Assert.assertEquals(quitCalls.get(), 0);
        Assert.assertEquals(BrowserLiveAttachResolver.trackedDriverCount(), baseline);

        WebDriver leakedLive = stubDriver(closeCalls, quitCalls);
        BrowserLiveAttachResolver.markAttachMode(leakedLive, AttachMode.LIVE_CHROME_AUTO_CONNECT);
        helper.setDriver(leakedLive);
        int leakedCount = DriverFactoryHelper.closeLeakedDrivers();
        Assert.assertTrue(leakedCount >= 1);
        Assert.assertEquals(closeCalls.get(), 0);
        Assert.assertEquals(quitCalls.get(), 0);
        Assert.assertEquals(BrowserLiveAttachResolver.trackedDriverCount(), baseline);
        helper.setDriver(null);
    }

    @Test
    public void persistentAndLaunchModesStillQuitNormallyAndDoNotLeakTracking() {
        int baseline = BrowserLiveAttachResolver.trackedDriverCount();
        AtomicInteger closeCalls = new AtomicInteger();
        AtomicInteger quitCalls = new AtomicInteger();
        WebDriver persistentDriver = stubDriver(closeCalls, quitCalls);

        BrowserLiveAttachResolver.markAttachMode(persistentDriver, AttachMode.PERSISTENT_PROFILE);
        Assert.assertEquals(BrowserLiveAttachResolver.getAttachMode(persistentDriver), AttachMode.PERSISTENT_PROFILE);
        Assert.assertFalse(BrowserLiveAttachResolver.isLiveAttached(persistentDriver));
        Assert.assertEquals(BrowserLiveAttachResolver.trackedDriverCount(), baseline + 1);

        BrowserLiveAttachResolver.markAttachMode(persistentDriver, AttachMode.LAUNCH);
        Assert.assertEquals(BrowserLiveAttachResolver.trackedDriverCount(), baseline);

        BrowserLiveAttachResolver.markAttachMode(persistentDriver, AttachMode.PERSISTENT_PROFILE);
        DriverFactoryHelper helper = new DriverFactoryHelper(persistentDriver);
        helper.closeDriver();

        Assert.assertEquals(quitCalls.get(), 1);
        Assert.assertEquals(BrowserLiveAttachResolver.trackedDriverCount(), baseline);
    }

    @Test
    public void liveCdpScopeRejectsLaunchModeAndRestoresNestedTargets() {
        Assert.assertNull(BrowserLiveAttachResolver.currentLiveCdpEndpoint());
        Assert.assertNull(BrowserLiveAttachResolver.currentLiveDebuggerAddress());
        Assert.assertEquals(BrowserLiveAttachResolver.currentLiveAttachMode(), AttachMode.LAUNCH);
        Assert.assertThrows(NullPointerException.class,
                () -> BrowserLiveAttachResolver.withLiveCdp(null, "ws://127.0.0.1:9222/devtools/browser/a", () -> { }));
        Assert.assertThrows(IllegalArgumentException.class,
                () -> BrowserLiveAttachResolver.withLiveCdp(AttachMode.LAUNCH, "ws://127.0.0.1:9222/devtools/browser/a", () -> { }));
        Assert.assertThrows(IllegalArgumentException.class,
                () -> BrowserLiveAttachResolver.debuggerAddressFromEndpoint("ws:///devtools/browser/a"));
        Assert.assertEquals(BrowserLiveAttachResolver.debuggerAddressFromEndpoint("ws://127.0.0.1/devtools/browser/a"),
                "127.0.0.1:80");
        Assert.assertEquals(BrowserLiveAttachResolver.debuggerAddressFromEndpoint("wss://127.0.0.1/devtools/browser/a"),
                "127.0.0.1:443");
        Assert.assertEquals(BrowserLiveAttachResolver.debuggerAddressFromEndpoint("https://127.0.0.1/devtools/browser/a"),
                "127.0.0.1:443");
        Assert.assertEquals(BrowserLiveAttachResolver.debuggerAddressFromEndpoint("http://127.0.0.1/devtools/browser/a"),
                "127.0.0.1:80");

        BrowserLiveAttachResolver.withLiveCdp(
                AttachMode.LIVE_CDP_ENDPOINT,
                "ws://127.0.0.1:9222/devtools/browser/outer",
                () -> {
                    Assert.assertEquals(BrowserLiveAttachResolver.currentLiveCdpEndpoint(),
                            "ws://127.0.0.1:9222/devtools/browser/outer");
                    BrowserLiveAttachResolver.withLiveCdp(
                            AttachMode.LIVE_CHROME_AUTO_CONNECT,
                            " http://127.0.0.1:9333 ",
                            () -> Assert.assertEquals(BrowserLiveAttachResolver.currentLiveDebuggerAddress(), "127.0.0.1:9333"));
                    Assert.assertEquals(BrowserLiveAttachResolver.currentLiveAttachMode(), AttachMode.LIVE_CDP_ENDPOINT);
                });
        Assert.assertNull(BrowserLiveAttachResolver.currentLiveCdpTarget());
    }

    private static WebDriver stubDriver(AtomicInteger closeCalls, AtomicInteger quitCalls) {
        return (WebDriver) Proxy.newProxyInstance(
                WebDriver.class.getClassLoader(),
                new Class<?>[]{WebDriver.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "close" -> {
                        closeCalls.incrementAndGet();
                        yield null;
                    }
                    case "quit" -> {
                        quitCalls.incrementAndGet();
                        yield null;
                    }
                    case "toString" -> "StubWebDriver";
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    default -> null;
                });
    }
}
