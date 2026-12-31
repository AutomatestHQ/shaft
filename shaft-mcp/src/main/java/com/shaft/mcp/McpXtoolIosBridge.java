package com.shaft.mcp;

import org.jspecify.annotations.Nullable;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Pure-JDK optional {@code xtool} cross-platform physical iOS device bridge (#8819).
 *
 * <p>Supports Linux, WSL2, Windows, and macOS with zero additional Maven dependencies, fail-closed
 * {@code .ipa} {@code Info.plist} validation ({@code DTPlatformName=iphoneos} /
 * {@code CFBundleSupportedPlatforms=iPhoneOS}), and strict boolean-only PII redaction for
 * {@code xtool auth status}.
 */
final class McpXtoolIosBridge {
    static final Duration QUICK_TIMEOUT = Duration.ofSeconds(10);
    static final Duration INSTALL_TIMEOUT = Duration.ofMinutes(2);
    private static final int MAX_INFO_PLIST_BYTES = 4 * 1024 * 1024;
    private static final int MAX_BPLIST_OBJECTS = 100_000;
    private static final int MAX_VERSION_LENGTH = 80;
    private static final byte[] BPLIST_MAGIC = "bplist00".getBytes(StandardCharsets.US_ASCII);

    private McpXtoolIosBridge() {
        throw new IllegalStateException("Utility class");
    }

    /** Result of fail-closed {@code .ipa} device-build acceptance validation. */
    record IpaValidationResult(
            boolean valid,
            String platformName,
            List<String> supportedPlatforms,
            String errorMessage) {
        IpaValidationResult {
            platformName = platformName.trim();
            supportedPlatforms = List.copyOf(supportedPlatforms);
            errorMessage = errorMessage.trim();
        }
    }

    /** Redacted snapshot of optional {@code xtool} and Linux physical-iOS prerequisites. */
    record XtoolToolchainProbe(
            boolean xtoolAvailable,
            String xtoolPath,
            String xtoolVersion,
            boolean xtoolAuthenticated,
            boolean usbmuxdAvailable,
            String usbmuxdPath,
            boolean zipAvailable,
            String zipPath,
            boolean unzipAvailable,
            String unzipPath) {
        static final XtoolToolchainProbe EMPTY = new XtoolToolchainProbe(
                false, "", "", false, false, "", false, "", false, "");
    }

    static boolean isMacOs(@Nullable String osName) {
        String lower = osName == null ? "" : osName.toLowerCase(Locale.ROOT);
        return lower.contains("mac") || lower.contains("darwin");
    }

    static boolean isLinuxOs(@Nullable String osName) {
        String lower = osName == null ? "" : osName.toLowerCase(Locale.ROOT);
        return lower.contains("linux");
    }

    static boolean isWindowsOs(@Nullable String osName) {
        String lower = osName == null ? "" : osName.toLowerCase(Locale.ROOT);
        return lower.contains("win");
    }

    static boolean isIpaPath(@Nullable String appPath) {
        return appPath != null && appPath.trim().toLowerCase(Locale.ROOT).endsWith(".ipa");
    }

    static boolean shouldUseXtoolForInstall(@Nullable String osName, @Nullable String appPath) {
        return !isMacOs(osName) || isIpaPath(appPath);
    }

    /**
     * Resolves the optional {@code xtool} binary by searching {@code PATH}, {@code ~/.local/bin},
     * {@code /usr/local/bin}, and {@code /opt/homebrew/bin} (macOS).
     */
    static @Nullable String resolveXtoolBinary(
            @Nullable String osName, @Nullable Map<String, String> env, @Nullable Path userHome) {
        boolean windows = isWindowsOs(osName);
        boolean mac = isMacOs(osName);
        List<Path> dirs = new ArrayList<>();
        addPathDirectories(dirs, env, windows ? ";" : ":");
        if (userHome != null) {
            dirs.add(userHome.resolve(".local").resolve("bin"));
        }
        if (!windows) {
            Path fsRoot = Path.of(java.io.File.separator);
            dirs.add(fsRoot.resolve("usr").resolve("local").resolve("bin"));
            if (mac) {
                dirs.add(fsRoot.resolve("opt").resolve("homebrew").resolve("bin"));
            }
        }
        return findFirstExecutable("xtool", dirs, windows)
                .map(path -> path.toAbsolutePath().normalize().toString())
                .orElse(null);
    }

    static Optional<Path> resolveSystemBinary(
            String name,
            @Nullable String osName,
            @Nullable Map<String, String> env,
            List<Path> fallbackDirectories) {
        boolean windows = isWindowsOs(osName);
        List<Path> dirs = new ArrayList<>();
        addPathDirectories(dirs, env, windows ? ";" : ":");
        dirs.addAll(fallbackDirectories);
        return findFirstExecutable(name, dirs, windows)
                .map(path -> path.toAbsolutePath().normalize());
    }

    private static final String CMD_METACHARS = "&|^<>%!\r\n\0\"";

    private static boolean isWindowsBatchFile(String binaryPath) {
        String lower = binaryPath.toLowerCase(Locale.ROOT);
        return lower.endsWith(".cmd") || lower.endsWith(".bat");
    }

    private static List<String> finalizeXtoolCommand(String xtoolBinary, List<String> args) {
        if (isWindowsOs(System.getProperty("os.name", "")) && isWindowsBatchFile(xtoolBinary)) {
            rejectCmdMetacharacters(xtoolBinary);
            for (String arg : args) {
                rejectCmdMetacharacters(arg);
            }
            List<String> wrapped = new ArrayList<>(args.size() + 3);
            wrapped.add("cmd.exe");
            wrapped.add("/d");
            wrapped.add("/c");
            wrapped.add(xtoolBinary);
            wrapped.addAll(args);
            return List.copyOf(wrapped);
        }
        List<String> direct = new ArrayList<>(args.size() + 1);
        direct.add(xtoolBinary);
        direct.addAll(args);
        return List.copyOf(direct);
    }

    static void rejectCmdMetacharacters(String value) {
        for (int i = 0; i < value.length(); i++) {
            if (CMD_METACHARS.indexOf(value.charAt(i)) >= 0) {
                throw new IllegalArgumentException(
                        "Refusing Windows batch invocation containing shell metacharacter.");
            }
        }
    }

    static List<String> xtoolDevicesCommand(String xtoolBinary) {
        return finalizeXtoolCommand(xtoolBinary, List.of("devices", "--no-wait"));
    }

    static List<String> xtoolInstallCommand(String xtoolBinary, @Nullable String target, String appPath) {
        String safePath = requireSafePositionalArg(appPath, "appPath");
        List<String> args = new ArrayList<>();
        args.add("install");
        appendOptionalUdid(args, target);
        args.add(safePath);
        return finalizeXtoolCommand(xtoolBinary, args);
    }

    static List<String> xtoolUninstallCommand(String xtoolBinary, @Nullable String target, String bundleId) {
        String safeBundle = requireSafePositionalArg(bundleId, "bundleId");
        List<String> args = new ArrayList<>();
        args.add("uninstall");
        appendOptionalUdid(args, target);
        args.add(safeBundle);
        return finalizeXtoolCommand(xtoolBinary, args);
    }

    static List<String> xtoolLaunchCommand(
            String xtoolBinary, @Nullable String target, String bundleId, @Nullable List<String> args) {
        String safeBundle = requireSafePositionalArg(bundleId, "bundleId");
        List<String> cmdArgs = new ArrayList<>();
        cmdArgs.add("launch");
        appendOptionalUdid(cmdArgs, target);
        cmdArgs.add(safeBundle);
        if (args != null) {
            for (String arg : args) {
                if (arg != null && !arg.isBlank()) {
                    cmdArgs.add(arg);
                }
            }
        }
        return finalizeXtoolCommand(xtoolBinary, cmdArgs);
    }

    /**
     * Parses {@code xtool devices --no-wait} lines of the form
     * {@code <deviceName> [<connectionType>]: <udid>} in linear time with zero backtracking regexes.
     */
    static List<Map<String, String>> parseConnectedIosDevices(@Nullable String stdout) {
        if (stdout == null || stdout.isBlank()) {
            return List.of();
        }
        List<Map<String, String>> devices = new ArrayList<>();
        for (String line : stdout.split("\\R", -1)) {
            Map<String, String> parsed = parseConnectedIosDeviceLine(line);
            if (parsed != null) {
                devices.add(parsed);
            }
        }
        return List.copyOf(devices);
    }

    private static @Nullable Map<String, String> parseConnectedIosDeviceLine(String rawLine) {
        String trimmed = rawLine.trim();
        int sep = trimmed.lastIndexOf("]: ");
        if (sep <= 0) {
            return null;
        }
        String udid = trimmed.substring(sep + 3).trim();
        int open = trimmed.lastIndexOf(" [", sep);
        if (open <= 0) {
            return null;
        }
        String name = trimmed.substring(0, open).trim();
        String connectionType = trimmed.substring(open + 2, sep).trim();
        if (name.isEmpty() || connectionType.isEmpty() || udid.isEmpty()) {
            return null;
        }
        Map<String, String> entry = new LinkedHashMap<>();
        entry.put("name", name);
        entry.put("connectionType", connectionType);
        entry.put("udid", udid);
        return Map.copyOf(entry);
    }

    /**
     * Strict redacted authentication predicate: checks only for {@code "Logged in."} prefix.
     * Raw output from {@code xtool auth status} must NEVER be returned, stored, or logged.
     */
    static boolean isXtoolAuthenticatedOutput(@Nullable String stdout) {
        return stdout != null && stdout.stripLeading().startsWith("Logged in.");
    }

    /**
     * Probes optional {@code xtool} availability, version, redacted boolean auth state, and Linux
     * {@code usbmuxd}/{@code zip}/{@code unzip} availability.
     */
    static XtoolToolchainProbe probeToolchain(
            McpProcessRunner runner,
            @Nullable String osName,
            @Nullable Map<String, String> env,
            @Nullable Path userHome) {
        Map<String, String> safeEnv = env == null ? Map.of() : env;
        String xtoolBin = resolveXtoolBinary(osName, safeEnv, userHome);
        String resolvedXtool = xtoolBin == null ? "" : xtoolBin;
        boolean xtoolAvailable = !resolvedXtool.isEmpty();
        Path probeDir = userHome != null && Files.isDirectory(userHome) ? userHome : Path.of(".");
        String xtoolVersion = xtoolAvailable ? probeXtoolVersion(runner, resolvedXtool, probeDir, safeEnv) : "";
        boolean xtoolAuthenticated = xtoolAvailable && probeXtoolAuthenticated(runner, resolvedXtool, probeDir, safeEnv);
        if (!isLinuxOs(osName)) {
            return new XtoolToolchainProbe(
                    xtoolAvailable, resolvedXtool, xtoolVersion, xtoolAuthenticated,
                    false, "", false, "", false, "");
        }
        Path fsRoot = Path.of(java.io.File.separator);
        Optional<Path> usbmuxd = resolveSystemBinary("usbmuxd", osName, safeEnv, List.of(
                fsRoot.resolve("usr").resolve("sbin"),
                fsRoot.resolve("sbin"),
                fsRoot.resolve("usr").resolve("local").resolve("sbin"),
                fsRoot.resolve("usr").resolve("bin"),
                fsRoot.resolve("usr").resolve("local").resolve("bin")));
        Optional<Path> zip = resolveSystemBinary("zip", osName, safeEnv, List.of(
                fsRoot.resolve("usr").resolve("bin"),
                fsRoot.resolve("usr").resolve("local").resolve("bin")));
        Optional<Path> unzip = resolveSystemBinary("unzip", osName, safeEnv, List.of(
                fsRoot.resolve("usr").resolve("bin"),
                fsRoot.resolve("usr").resolve("local").resolve("bin")));
        return new XtoolToolchainProbe(
                xtoolAvailable, resolvedXtool, xtoolVersion, xtoolAuthenticated,
                usbmuxd.isPresent(), usbmuxd.map(Path::toString).orElse(""),
                zip.isPresent(), zip.map(Path::toString).orElse(""),
                unzip.isPresent(), unzip.map(Path::toString).orElse(""));
    }

    static List<McpMobileToolchainDiagnostic> buildDiagnostics(XtoolToolchainProbe probe, boolean isLinux) {
        List<McpMobileToolchainDiagnostic> diagnostics = new ArrayList<>();
        diagnostics.add(new McpMobileToolchainDiagnostic(
                "xtool",
                probe.xtoolAvailable(),
                probe.xtoolPath(),
                probe.xtoolVersion(),
                probe.xtoolAvailable() ? ""
                        : "Optional xtool CLI was not found on PATH, ~/.local/bin, /usr/local/bin, or /opt/homebrew/bin.",
                probe.xtoolAvailable() ? ""
                        : "Install optional MIT-licensed xtool and run `xtool auth login` to manage physical iOS .ipa builds."));
        if (probe.xtoolAvailable()) {
            diagnostics.add(new McpMobileToolchainDiagnostic(
                    "xtool-auth",
                    probe.xtoolAuthenticated(),
                    "",
                    "",
                    probe.xtoolAuthenticated() ? ""
                            : "xtool is installed but not authenticated (`xtool auth status` did not report Logged in).",
                    probe.xtoolAuthenticated() ? ""
                            : "Run `xtool auth login` locally to enable physical iOS .ipa signing and installation."));
        }
        if (isLinux) {
            diagnostics.add(linuxDep("usbmuxd", probe.usbmuxdAvailable(), probe.usbmuxdPath(),
                    "Install `usbmuxd` (or expose `USBMUXD_SOCKET_ADDRESS` under WSL2 with `usbipd-win`) for physical iOS USB access."));
            diagnostics.add(linuxDep("zip", probe.zipAvailable(), probe.zipPath(),
                    "Install `zip` so xtool can repackage signed .ipa bundles on Linux/WSL2."));
            diagnostics.add(linuxDep("unzip", probe.unzipAvailable(), probe.unzipPath(),
                    "Install `unzip` so xtool can inspect and sign .ipa bundles on Linux/WSL2."));
        }
        return List.copyOf(diagnostics);
    }

    private static McpMobileToolchainDiagnostic linuxDep(
            String id, boolean available, String path, String repairGuidance) {
        return new McpMobileToolchainDiagnostic(
                id,
                available,
                path,
                "",
                available ? "" : "Optional physical-iOS prerequisite `" + id + "` was not found on Linux.",
                available ? "" : repairGuidance);
    }

    private static String probeXtoolVersion(
            McpProcessRunner runner, String xtoolBin, Path workingDir, Map<String, String> env) {
        try {
            McpProcessRunner.ProcessResult res = runner.run(
                    finalizeXtoolCommand(xtoolBin, List.of("--version")), workingDir, env, QUICK_TIMEOUT);
            if (res.exitCode() != 0 || res.timedOut() || res.stdout() == null) {
                return "";
            }
            return firstBoundedLine(res.stdout());
        } catch (RuntimeException ignored) {
            return "";
        }
    }

    private static boolean probeXtoolAuthenticated(
            McpProcessRunner runner, String xtoolBin, Path workingDir, Map<String, String> env) {
        try {
            McpProcessRunner.ProcessResult res = runner.run(
                    finalizeXtoolCommand(xtoolBin, List.of("auth", "status")), workingDir, env, QUICK_TIMEOUT);
            return res.exitCode() == 0 && !res.timedOut() && isXtoolAuthenticatedOutput(res.stdout());
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    /**
     * Pure-JDK fail-closed {@code .ipa} check validating {@code Payload/*.app/Info.plist}.
     * Rejects missing/unreadable archives, missing or ambiguous multiple {@code Info.plist}
     * entries, simulator builds ({@code DTPlatformName != iphoneos} when present, or
     * {@code CFBundleSupportedPlatforms} targeting {@code iPhoneSimulator} without
     * {@code iPhoneOS}), and builds lacking any device platform declaration.
     */
    static IpaValidationResult validateIpaForDeviceInstall(@Nullable Path ipaPath) {
        if (ipaPath == null || !Files.isRegularFile(ipaPath)) {
            return new IpaValidationResult(false, "", List.of(),
                    "Refusing xtool install: IPA file does not exist or is not a regular file.");
        }
        byte[] plistBytes;
        try {
            plistBytes = readUniqueTopLevelInfoPlist(ipaPath);
        } catch (IOException ex) {
            return new IpaValidationResult(false, "", List.of(),
                    "Refusing xtool install: failed to read Payload/*.app/Info.plist from IPA ("
                            + ex.getMessage() + ").");
        }
        if (plistBytes == null) {
            return new IpaValidationResult(false, "", List.of(),
                    "Refusing xtool install: no Payload/*.app/Info.plist entry found inside IPA.");
        }
        return evaluateInfoPlistBytes(plistBytes);
    }

    static IpaValidationResult evaluateInfoPlistBytes(byte[] plistBytes) {
        PlistPlatformInfo info;
        try {
            info = isBinaryPlist(plistBytes) ? parseBinaryPlist(plistBytes) : parseXmlPlist(plistBytes);
        } catch (IllegalArgumentException ex) {
            return new IpaValidationResult(false, "", List.of(),
                    "Refusing xtool install: malformed Info.plist (" + ex.getMessage() + ").");
        }
        return evaluatePlatformInfo(info);
    }

    private static IpaValidationResult evaluatePlatformInfo(PlistPlatformInfo info) {
        String dtPlatform = info.dtPlatformName().trim();
        List<String> supported = info.supportedPlatforms();
        boolean hasIos = containsIgnoreCase(supported, "iPhoneOS");
        boolean hasSimulator = containsIgnoreCase(supported, "iPhoneSimulator");
        if (!dtPlatform.isEmpty()) {
            return evaluateExplicitDtPlatform(dtPlatform, supported, hasIos, hasSimulator);
        }
        if (hasSimulator && !hasIos) {
            return new IpaValidationResult(false, "", supported,
                    "Refusing xtool install: IPA CFBundleSupportedPlatforms targets iPhoneSimulator (need iphoneos device build).");
        }
        if (hasIos && !hasSimulator) {
            return new IpaValidationResult(true, "iphoneos", supported, "");
        }
        return new IpaValidationResult(false, "", supported,
                "Refusing xtool install: IPA Info.plist is missing DTPlatformName=iphoneos (and CFBundleSupportedPlatforms=iPhoneOS).");
    }

    private static IpaValidationResult evaluateExplicitDtPlatform(
            String dtPlatform, List<String> supported, boolean hasIos, boolean hasSimulator) {
        if (!"iphoneos".equalsIgnoreCase(dtPlatform)) {
            return new IpaValidationResult(false, dtPlatform, supported,
                    "Refusing xtool install: IPA Info.plist has DTPlatformName='" + dtPlatform
                            + "' (expected 'iphoneos'; simulator builds cannot run on physical iOS devices).");
        }
        if (hasSimulator && !hasIos) {
            return new IpaValidationResult(false, dtPlatform, supported,
                    "Refusing xtool install: IPA CFBundleSupportedPlatforms targets iPhoneSimulator without iPhoneOS.");
        }
        return new IpaValidationResult(true, dtPlatform, supported, "");
    }

    private static byte @Nullable [] readUniqueTopLevelInfoPlist(Path ipaPath) throws IOException {
        try (ZipFile zip = new ZipFile(ipaPath.toFile())) {
            ZipEntry found = null;
            var entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                if (!entry.isDirectory() && isTopLevelInfoPlistEntry(entry.getName())) {
                    if (found != null) {
                        throw new IOException("ambiguous IPA contains multiple Payload/*.app/Info.plist entries");
                    }
                    found = entry;
                }
            }
            if (found == null) {
                return null;
            }
            try (InputStream in = zip.getInputStream(found)) {
                return readBoundedBytes(in);
            }
        }
    }

    static IpaValidationResult validateAppBundleInfoPlist(@Nullable Path appBundleDir) {
        if (appBundleDir == null || !Files.isDirectory(appBundleDir)) {
            return new IpaValidationResult(false, "", List.of(),
                    "Refusing xtool install: .app bundle directory does not exist.");
        }
        Path infoPlist = appBundleDir.resolve("Info.plist");
        if (!Files.isRegularFile(infoPlist)) {
            return new IpaValidationResult(false, "", List.of(),
                    "Refusing xtool install: .app bundle is missing Info.plist.");
        }
        try (InputStream in = Files.newInputStream(infoPlist)) {
            return evaluateInfoPlistBytes(readBoundedBytes(in));
        } catch (IOException ex) {
            return new IpaValidationResult(false, "", List.of(),
                    "Refusing xtool install: failed to read .app Info.plist (" + ex.getMessage() + ").");
        }
    }

    private static boolean isTopLevelInfoPlistEntry(String name) {
        if (!name.startsWith("Payload/") || !name.endsWith(".app/Info.plist")
                || name.length() <= "Payload/.app/Info.plist".length()) {
            return false;
        }
        int slashes = 0;
        for (int i = 0; i < name.length(); i++) {
            if (name.charAt(i) == '/') {
                slashes++;
            }
        }
        return slashes == 2;
    }

    private static byte[] readBoundedBytes(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int total = 0;
        int read;
        while ((read = in.read(buffer)) != -1) {
            total += read;
            if (total > MAX_INFO_PLIST_BYTES) {
                throw new IOException("Info.plist exceeds " + MAX_INFO_PLIST_BYTES + " byte safety limit");
            }
            out.write(buffer, 0, read);
        }
        return out.toByteArray();
    }

    private record PlistPlatformInfo(String dtPlatformName, List<String> supportedPlatforms) {
    }

    private static boolean isBinaryPlist(byte[] bytes) {
        if (bytes.length < BPLIST_MAGIC.length) {
            return false;
        }
        for (int i = 0; i < BPLIST_MAGIC.length; i++) {
            if (bytes[i] != BPLIST_MAGIC[i]) {
                return false;
            }
        }
        return true;
    }

    private static final class XmlPlistScanState {
        int dictDepth;
        int pos;
        @Nullable String pendingKey;
        String dtPlatform = "";
        List<String> supported = List.of();
    }

    /**
     * Minimal zero-XXE linear-time XML plist scanner extracting top-level {@code DTPlatformName}
     * and {@code CFBundleSupportedPlatforms} without invoking DOM/DTD loaders.
     */
    private static PlistPlatformInfo parseXmlPlist(byte[] bytes) {
        String xml = new String(bytes, StandardCharsets.UTF_8);
        if (!xml.contains("<plist") || !xml.contains("<dict")) {
            throw new IllegalArgumentException("not a valid XML plist");
        }
        XmlPlistScanState state = new XmlPlistScanState();
        while (state.pos < xml.length()) {
            int lt = xml.indexOf('<', state.pos);
            if (lt < 0) {
                break;
            }
            if (skipXmlSpecialConstruct(xml, lt, state)) {
                continue;
            }
            int gt = xml.indexOf('>', lt + 1);
            if (gt < 0) {
                break;
            }
            String rawTag = xml.substring(lt + 1, gt).trim();
            state.pos = gt + 1;
            processXmlTag(xml, rawTag, state);
        }
        return new PlistPlatformInfo(state.dtPlatform, state.supported);
    }

    private static boolean skipXmlSpecialConstruct(String xml, int lt, XmlPlistScanState state) {
        if (xml.startsWith("<!--", lt)) {
            int end = xml.indexOf("-->", lt + 4);
            state.pos = end < 0 ? xml.length() : end + 3;
            return true;
        }
        if (xml.startsWith("<![CDATA[", lt)) {
            int end = xml.indexOf("]]>", lt + 9);
            state.pos = end < 0 ? xml.length() : end + 3;
            return true;
        }
        if (xml.startsWith("<!DOCTYPE", lt)) {
            state.pos = skipDoctype(xml, lt + 9);
            return true;
        }
        return false;
    }

    private static int skipDoctype(String xml, int start) {
        int bracketDepth = 0;
        for (int i = start; i < xml.length(); i++) {
            char ch = xml.charAt(i);
            if (ch == '[') {
                bracketDepth++;
            } else if (ch == ']' && bracketDepth > 0) {
                bracketDepth--;
            } else if (ch == '>' && bracketDepth == 0) {
                return i + 1;
            }
        }
        return xml.length();
    }

    private static void processXmlTag(String xml, String rawTag, XmlPlistScanState state) {
        if (rawTag.isEmpty() || rawTag.startsWith("?") || rawTag.startsWith("!")) {
            return;
        }
        boolean selfClosing = rawTag.endsWith("/");
        String tagName = extractXmlTagName(rawTag);
        if ("dict".equals(tagName)) {
            if (!selfClosing) {
                state.dictDepth++;
            }
            state.pendingKey = null;
            return;
        }
        if ("/dict".equals(tagName)) {
            state.dictDepth = Math.max(0, state.dictDepth - 1);
            state.pendingKey = null;
            return;
        }
        if (state.dictDepth != 1) {
            return;
        }
        if ("key".equals(tagName) && !selfClosing) {
            readXmlKey(xml, state);
        } else if (state.pendingKey != null) {
            readTopLevelXmlValue(xml, tagName, selfClosing, state);
        }
    }

    private static String extractXmlTagName(String rawTag) {
        int end = 0;
        while (end < rawTag.length()) {
            char ch = rawTag.charAt(end);
            if (Character.isWhitespace(ch) || (ch == '/' && end > 0)) {
                break;
            }
            end++;
        }
        return rawTag.substring(0, end);
    }

    private static void readXmlKey(String xml, XmlPlistScanState state) {
        int close = findClosingTag(xml, "key", state.pos);
        if (close < 0) {
            throw new IllegalArgumentException("unterminated <key> tag");
        }
        state.pendingKey = decodeXmlTextContent(xml.substring(state.pos, close));
        state.pos = advancePastClosingTag(xml, close);
    }

    private static void readTopLevelXmlValue(
            String xml, String tagName, boolean selfClosing, XmlPlistScanState state) {
        String key = state.pendingKey;
        state.pendingKey = null;
        if (selfClosing) {
            return;
        }
        if ("DTPlatformName".equals(key) && "string".equals(tagName)) {
            int close = findClosingTag(xml, "string", state.pos);
            if (close >= 0) {
                state.dtPlatform = decodeXmlTextContent(xml.substring(state.pos, close));
                state.pos = advancePastClosingTag(xml, close);
            }
        } else if ("CFBundleSupportedPlatforms".equals(key) && "array".equals(tagName)) {
            int close = findClosingTag(xml, "array", state.pos);
            if (close >= 0) {
                state.supported = extractXmlStrings(xml.substring(state.pos, close));
                state.pos = advancePastClosingTag(xml, close);
            }
        } else if ("string".equals(tagName) || "data".equals(tagName)) {
            int close = findClosingTag(xml, tagName, state.pos);
            state.pos = close < 0 ? xml.length() : advancePastClosingTag(xml, close);
        }
    }

    private static int findClosingTag(String xml, String tagName, int fromIndex) {
        String needle = "</" + tagName;
        int idx = fromIndex;
        while (idx < xml.length()) {
            int nextSpecial = findNextSpecialOrClose(xml, needle, idx);
            if (nextSpecial < 0) {
                return -1;
            }
            if (xml.startsWith("<!--", nextSpecial)) {
                int end = xml.indexOf("-->", nextSpecial + 4);
                idx = end < 0 ? xml.length() : end + 3;
                continue;
            }
            if (xml.startsWith("<![CDATA[", nextSpecial)) {
                int end = xml.indexOf("]]>", nextSpecial + 9);
                idx = end < 0 ? xml.length() : end + 3;
                continue;
            }
            int after = nextSpecial + needle.length();
            if (after < xml.length() && (xml.charAt(after) == '>' || Character.isWhitespace(xml.charAt(after)))) {
                return nextSpecial;
            }
            idx = after;
        }
        return -1;
    }

    private static int findNextSpecialOrClose(String xml, String closeNeedle, int fromIndex) {
        int close = xml.indexOf(closeNeedle, fromIndex);
        if (close < 0) {
            return -1;
        }
        int best = close;
        int comment = xml.indexOf("<!--", fromIndex);
        if (comment >= 0 && comment < best) {
            best = comment;
        }
        int cdata = xml.indexOf("<![CDATA[", fromIndex);
        if (cdata >= 0 && cdata < best) {
            best = cdata;
        }
        return best;
    }

    private static int advancePastClosingTag(String xml, int closeStart) {
        int gt = xml.indexOf('>', closeStart);
        return gt < 0 ? xml.length() : gt + 1;
    }

    private static List<String> extractXmlStrings(String arrayBody) {
        List<String> values = new ArrayList<>();
        int pos = 0;
        while (pos < arrayBody.length()) {
            int lt = arrayBody.indexOf('<', pos);
            if (lt < 0) {
                break;
            }
            int skipped = skipXmlCommentOrCdata(arrayBody, lt);
            if (skipped >= 0) {
                pos = skipped;
                continue;
            }
            int gt = arrayBody.indexOf('>', lt + 1);
            if (gt < 0) {
                break;
            }
            pos = readArrayStringTag(arrayBody, arrayBody.substring(lt + 1, gt).trim(), gt + 1, values);
        }
        return List.copyOf(values);
    }

    private static int skipXmlCommentOrCdata(String xml, int lt) {
        if (xml.startsWith("<!--", lt)) {
            int end = xml.indexOf("-->", lt + 4);
            return end < 0 ? xml.length() : end + 3;
        }
        if (xml.startsWith("<![CDATA[", lt)) {
            int end = xml.indexOf("]]>", lt + 9);
            return end < 0 ? xml.length() : end + 3;
        }
        return -1;
    }

    private static int readArrayStringTag(String arrayBody, String rawTag, int afterOpen, List<String> values) {
        if (rawTag.endsWith("/") || !"string".equals(extractXmlTagName(rawTag))) {
            return afterOpen;
        }
        int close = findClosingTag(arrayBody, "string", afterOpen);
        if (close < 0) {
            return arrayBody.length();
        }
        String value = decodeXmlTextContent(arrayBody.substring(afterOpen, close));
        if (!value.isEmpty()) {
            values.add(value);
        }
        return advancePastClosingTag(arrayBody, close);
    }

    private static String decodeXmlTextContent(String raw) {
        StringBuilder sb = new StringBuilder(raw.length());
        int pos = 0;
        while (pos < raw.length()) {
            int nextSpecial = earliestCommentOrCdata(raw, pos);
            if (nextSpecial < 0) {
                sb.append(unescapeXmlBasic(raw.substring(pos)));
                break;
            }
            if (nextSpecial > pos) {
                sb.append(unescapeXmlBasic(raw.substring(pos, nextSpecial)));
            }
            if (raw.startsWith("<!--", nextSpecial)) {
                int end = raw.indexOf("-->", nextSpecial + 4);
                pos = end < 0 ? raw.length() : end + 3;
            } else {
                int end = raw.indexOf("]]>", nextSpecial + 9);
                if (end < 0) {
                    break;
                }
                sb.append(raw, nextSpecial + 9, end);
                pos = end + 3;
            }
        }
        return sb.toString().trim();
    }

    private static int earliestCommentOrCdata(String raw, int fromIndex) {
        int comment = raw.indexOf("<!--", fromIndex);
        int cdata = raw.indexOf("<![CDATA[", fromIndex);
        if (comment < 0) {
            return cdata;
        }
        if (cdata < 0) {
            return comment;
        }
        return Math.min(comment, cdata);
    }

    private static String unescapeXmlBasic(String raw) {
        return raw.replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&apos;", "'")
                .replace("&amp;", "&");
    }

    /** Minimal bounds-checked Apple {@code bplist00} reader for root dict platform fields. */
    private static PlistPlatformInfo parseBinaryPlist(byte[] data) {
        if (data.length < 40) {
            throw new IllegalArgumentException("truncated binary plist");
        }
        int trailer = data.length - 32;
        int offsetIntSize = data[trailer + 6] & 0xFF;
        int objectRefSize = data[trailer + 7] & 0xFF;
        long numObjects = readBigEndianUnsigned(data, trailer + 8, 8);
        long topObject = readBigEndianUnsigned(data, trailer + 16, 8);
        long offsetTableOffset = readBigEndianUnsigned(data, trailer + 24, 8);
        validateBinaryPlistHeader(data.length, offsetIntSize, objectRefSize, numObjects, topObject, offsetTableOffset);
        int[] offsets = readBinaryOffsets(data, (int) offsetTableOffset, (int) numObjects, offsetIntSize);
        return readBinaryRootDict(data, offsets, (int) topObject, objectRefSize);
    }

    private static void validateBinaryPlistHeader(
            int length, int offsetIntSize, int objectRefSize, long numObjects, long topObject, long offsetTableOffset) {
        if (!isValidIntSize(offsetIntSize) || !isValidIntSize(objectRefSize)) {
            throw new IllegalArgumentException("invalid binary plist integer width");
        }
        if (numObjects <= 0 || numObjects > MAX_BPLIST_OBJECTS || topObject < 0 || topObject >= numObjects) {
            throw new IllegalArgumentException("invalid binary plist object count");
        }
        long maxTableEnd = length - 32L;
        long tableBytes = numObjects * offsetIntSize;
        if (offsetTableOffset < 8 || offsetTableOffset >= maxTableEnd || offsetTableOffset > maxTableEnd - tableBytes) {
            throw new IllegalArgumentException("binary plist offset table out of bounds");
        }
    }

    private static boolean isValidIntSize(int size) {
        return size == 1 || size == 2 || size == 4 || size == 8;
    }

    private static int[] readBinaryOffsets(byte[] data, int tableOffset, int count, int offsetIntSize) {
        int[] offsets = new int[count];
        for (int i = 0; i < count; i++) {
            long off = readBigEndianUnsigned(data, tableOffset + i * offsetIntSize, offsetIntSize);
            if (off < 8 || off >= tableOffset) {
                throw new IllegalArgumentException("binary plist object offset out of bounds");
            }
            offsets[i] = (int) off;
        }
        return offsets;
    }

    private static PlistPlatformInfo readBinaryRootDict(
            byte[] data, int[] offsets, int rootIndex, int refSize) {
        int pos = offsets[rootIndex];
        int marker = data[pos] & 0xFF;
        if ((marker & 0xF0) != 0xD0) {
            throw new IllegalArgumentException("binary plist root object is not a dictionary");
        }
        CountAndPos cp = readBinaryCount(data, pos, marker & 0x0F);
        int count = cp.count();
        int refsStart = cp.nextPos();
        long refsBytes = (long) count * 2L * refSize;
        if (count < 0 || refsBytes > (data.length - 32L) - refsStart) {
            throw new IllegalArgumentException("binary plist dictionary entries out of bounds");
        }
        String dtPlatform = "";
        List<String> supported = List.of();
        for (int i = 0; i < count; i++) {
            int keyRef = readBinaryRef(data, refsStart + i * refSize, refSize, offsets.length);
            int valRef = readBinaryRef(data, refsStart + (count + i) * refSize, refSize, offsets.length);
            String key = readBinaryString(data, offsets[keyRef]);
            if ("DTPlatformName".equals(key)) {
                String value = readBinaryString(data, offsets[valRef]);
                dtPlatform = value == null ? "" : value;
            } else if ("CFBundleSupportedPlatforms".equals(key)) {
                supported = readBinaryStringArray(data, offsets, offsets[valRef], refSize);
            }
        }
        return new PlistPlatformInfo(dtPlatform, supported);
    }

    private static List<String> readBinaryStringArray(
            byte[] data, int[] offsets, int pos, int refSize) {
        int marker = data[pos] & 0xFF;
        if ((marker & 0xF0) != 0xA0) {
            return List.of();
        }
        CountAndPos cp = readBinaryCount(data, pos, marker & 0x0F);
        int count = cp.count();
        int refsStart = cp.nextPos();
        if (count < 0 || (long) count * refSize > (data.length - 32L) - refsStart) {
            throw new IllegalArgumentException("binary plist array out of bounds");
        }
        List<String> items = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            int itemRef = readBinaryRef(data, refsStart + i * refSize, refSize, offsets.length);
            String value = readBinaryString(data, offsets[itemRef]);
            if (value != null && !value.isBlank()) {
                items.add(value.trim());
            }
        }
        return List.copyOf(items);
    }

    private static @Nullable String readBinaryString(byte[] data, int pos) {
        int marker = data[pos] & 0xFF;
        int type = marker & 0xF0;
        if (type != 0x50 && type != 0x60) {
            return null;
        }
        CountAndPos cp = readBinaryCount(data, pos, marker & 0x0F);
        long byteLen = type == 0x60 ? (long) cp.count() * 2L : cp.count();
        if (byteLen < 0 || byteLen > (data.length - 32L) - cp.nextPos()) {
            throw new IllegalArgumentException("binary plist string out of bounds");
        }
        return new String(data, cp.nextPos(), (int) byteLen,
                type == 0x60 ? StandardCharsets.UTF_16BE : StandardCharsets.US_ASCII);
    }

    private record CountAndPos(int count, int nextPos) {
    }

    private static CountAndPos readBinaryCount(byte[] data, int markerPos, int lowNibble) {
        if (lowNibble < 0x0F) {
            return new CountAndPos(lowNibble, markerPos + 1);
        }
        int lenMarkerPos = markerPos + 1;
        if (lenMarkerPos >= data.length - 32) {
            throw new IllegalArgumentException("truncated binary plist length");
        }
        int lenMarker = data[lenMarkerPos] & 0xFF;
        if ((lenMarker & 0xF0) != 0x10) {
            throw new IllegalArgumentException("invalid binary plist length marker");
        }
        int intBytes = 1 << (lenMarker & 0x0F);
        if (intBytes > 8 || lenMarkerPos + 1 + intBytes > data.length - 32) {
            throw new IllegalArgumentException("binary plist extended length out of bounds");
        }
        long value = readBigEndianUnsigned(data, lenMarkerPos + 1, intBytes);
        if (value < 0 || value > MAX_INFO_PLIST_BYTES) {
            throw new IllegalArgumentException("binary plist object count exceeds safety limit");
        }
        return new CountAndPos((int) value, lenMarkerPos + 1 + intBytes);
    }

    private static int readBinaryRef(byte[] data, int pos, int refSize, int numObjects) {
        long ref = readBigEndianUnsigned(data, pos, refSize);
        if (ref < 0 || ref >= numObjects) {
            throw new IllegalArgumentException("binary plist object reference out of bounds");
        }
        return (int) ref;
    }

    private static long readBigEndianUnsigned(byte[] data, int offset, int size) {
        long result = 0L;
        for (int i = 0; i < size; i++) {
            result = (result << 8) | (data[offset + i] & 0xFFL);
        }
        return result;
    }

    private static String requireSafePositionalArg(@Nullable String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank.");
        }
        String trimmed = value.trim();
        if (trimmed.startsWith("-")) {
            throw new IllegalArgumentException(field + " must not start with '-': " + trimmed);
        }
        return trimmed;
    }

    private static void appendOptionalUdid(List<String> cmd, @Nullable String target) {
        if (target == null) {
            return;
        }
        String trimmed = target.trim();
        if (trimmed.isEmpty() || "booted".equalsIgnoreCase(trimmed)) {
            return;
        }
        if (trimmed.startsWith("-")) {
            throw new IllegalArgumentException("target UDID must not start with '-': " + trimmed);
        }
        cmd.add("--udid");
        cmd.add(trimmed);
    }

    private static @Nullable String lookupEnvIgnoreCase(@Nullable Map<String, String> env, String key) {
        if (env == null || env.isEmpty()) {
            return null;
        }
        String direct = env.get(key);
        if (direct != null) {
            return direct;
        }
        for (Map.Entry<String, String> entry : env.entrySet()) {
            if (key.equalsIgnoreCase(entry.getKey())) {
                return entry.getValue();
            }
        }
        return null;
    }

    private static void addPathDirectories(List<Path> dirs, @Nullable Map<String, String> env, String separator) {
        String pathEnv = lookupEnvIgnoreCase(env, "PATH");
        if (pathEnv == null || pathEnv.isBlank()) {
            return;
        }
        for (String entry : pathEnv.split(Pattern.quote(separator), -1)) {
            String trimmed = stripWrappingQuotes(entry.trim());
            if (trimmed.isEmpty()) {
                continue;
            }
            try {
                dirs.add(Path.of(trimmed));
            } catch (InvalidPathException ignored) {
                // Ignore malformed PATH entries when probing optional binaries.
            }
        }
    }

    private static Optional<Path> findFirstExecutable(String name, List<Path> dirs, boolean windows) {
        for (Path dir : dirs) {
            if (dir == null) {
                continue;
            }
            for (Path candidate : binaryCandidates(dir, name, windows)) {
                if (Files.isRegularFile(candidate)) {
                    return Optional.of(candidate);
                }
            }
        }
        return Optional.empty();
    }

    private static List<Path> binaryCandidates(Path dir, String name, boolean windows) {
        if (windows) {
            return List.of(
                    dir.resolve(name + ".exe"),
                    dir.resolve(name + ".cmd"),
                    dir.resolve(name + ".bat"),
                    dir.resolve(name));
        }
        return List.of(dir.resolve(name));
    }

    private static String stripWrappingQuotes(String value) {
        if (value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")) {
            return value.substring(1, value.length() - 1).trim();
        }
        return value;
    }

    private static boolean containsIgnoreCase(List<String> values, String target) {
        for (String v : values) {
            if (target.equalsIgnoreCase(v)) {
                return true;
            }
        }
        return false;
    }

    private static String firstBoundedLine(String text) {
        for (String line : text.split("\\R", -1)) {
            String trimmed = line.trim();
            if (!trimmed.isEmpty()) {
                return trimmed.length() > MAX_VERSION_LENGTH
                        ? trimmed.substring(0, MAX_VERSION_LENGTH)
                        : trimmed;
            }
        }
        return "";
    }
}
