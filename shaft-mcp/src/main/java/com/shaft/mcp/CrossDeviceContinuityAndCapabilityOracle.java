package com.shaft.mcp;

import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Pure-JDK 17 cross-device capability negotiator, Android VirtualDisplay touch-target
 * oracle, continuity handoff verifier, and OTP redactor for shaft-mcp. Zero Maven deps.
 */
public final class CrossDeviceContinuityAndCapabilityOracle {
    public static final int MAX_HELLO_CAPS = 256;
    public static final double MAX_MEDIA_DELTA_SEC = 1.5;
    public static final long MIN_USB_STABLE_SESSION_SEC = 60L;

    public static final String REMEDY_ENABLE_ASSIST = "REMEDY_ENABLE_ASSIST_SERVICE";
    public static final String REMEDY_ENABLE_ELEVATED = "REMEDY_GRANT_ELEVATED_ADB_OR_SHIZUKU";
    public static final String REMEDY_ALLOW_REMOTE_FILES = "REMEDY_ENABLE_REMOTE_FILES_ON_RELAY";
    public static final String REMEDY_FIX_TOUCH_DISPLAY_TARGET = "REMEDY_ROUTE_INPUT_TO_VIRTUAL_DISPLAY_ID";
    public static final String REMEDY_FLAG_SECURE_FALLBACK = "REMEDY_USE_METADATA_OR_A11Y_FALLBACK_FOR_FLAG_SECURE";
    public static final String REMEDY_USB_KEEPALIVE = "REMEDY_STABILIZE_USB_SESSION_OVER_60S";
    public static final String REMEDY_OTP_REDACT_REQUIRED = "REMEDY_REDACT_RAW_OTP_IN_TEST_REPORT";

    private static final Pattern CAP_ID_PATTERN = Pattern.compile("^[a-z0-9._-]{1,64}$");
    private static final Pattern OTP_CODE_PATTERN = Pattern.compile("(?<!\\d)(\\d{4,8})(?!\\d)");
    private static final Set<Integer> ALLOWED_FPS = Set.of(30, 60, 90, 120);
    private static final String REDACTED_OTP_TOKEN = "[REDACTED_OTP]";

    private CrossDeviceContinuityAndCapabilityOracle() {
    }

    public enum PowerLevel {
        STANDARD(1), ASSIST(2), ELEVATED(3);
        private final int rank;

        PowerLevel(int rank) {
            this.rank = rank;
        }

        /** Returns the numeric privilege rank for this power tier. */
        public int rank() {
            return rank;
        }

        /** Returns true when this power tier meets or exceeds {@code required}. */
        public boolean satisfies(PowerLevel required) {
            return this.rank >= Objects.requireNonNull(required, "required").rank;
        }
    }

    public enum TransportMode {
        LAN_DIRECT, USB_ADB, TAILSCALE_MESH, RELAY
    }

    public record CapabilityNegotiationRequest(
            List<String> helloCaps,
            Set<String> peerEnabledToggles,
            Set<String> requiredCaps,
            PowerLevel actualPowerLevel,
            PowerLevel requiredPowerLevel,
            TransportMode transportMode,
            boolean remoteFilesAllowed) {
        public CapabilityNegotiationRequest {
            helloCaps = List.copyOf(Objects.requireNonNull(helloCaps, "helloCaps"));
            peerEnabledToggles = Set.copyOf(Objects.requireNonNull(peerEnabledToggles, "peerEnabledToggles"));
            requiredCaps = Set.copyOf(Objects.requireNonNull(requiredCaps, "requiredCaps"));
            Objects.requireNonNull(actualPowerLevel, "actualPowerLevel");
            Objects.requireNonNull(requiredPowerLevel, "requiredPowerLevel");
            Objects.requireNonNull(transportMode, "transportMode");
        }
    }

    public record CapabilityNegotiationResult(
            boolean ready,
            Set<String> effectiveCaps,
            Set<String> missingCaps,
            Set<String> blockedStorageCaps,
            List<String> invalidCapIds,
            List<String> deficitRemedies) {
        public CapabilityNegotiationResult {
            effectiveCaps = Set.copyOf(effectiveCaps);
            missingCaps = Set.copyOf(missingCaps);
            blockedStorageCaps = Set.copyOf(blockedStorageCaps);
            invalidCapIds = List.copyOf(invalidCapIds);
            deficitRemedies = List.copyOf(deficitRemedies);
        }
    }

    public record VirtualDisplaySnapshot(
            int virtualDisplayId,
            int injectedTouchDisplayId,
            int targetFps,
            boolean flagSecureActive,
            boolean fallbackOracleVerified,
            TransportMode transportMode,
            long sessionDurationSec,
            boolean sessionDropped) {
        public VirtualDisplaySnapshot {
            Objects.requireNonNull(transportMode, "transportMode");
        }
    }

    public record VirtualDisplayVerdict(
            boolean passed, List<String> defectCodes, List<String> remedies) {
        public VirtualDisplayVerdict {
            defectCodes = List.copyOf(defectCodes);
            remedies = List.copyOf(remedies);
        }
    }

    public record ContinuityHandoffEvent(
            String targetUri,
            double sourceMediaPositionSec,
            double targetMediaPositionSec,
            boolean otpNotificationPresent,
            boolean copyCodeActionDelivered,
            String rawNotificationText) {
        public ContinuityHandoffEvent {
            Objects.requireNonNull(targetUri, "targetUri");
            Objects.requireNonNull(rawNotificationText, "rawNotificationText");
        }
    }

    public record ContinuityHandoffVerdict(
            boolean passed,
            String scheme,
            double mediaDeltaSec,
            boolean otpActionVerified,
            String redactedReportMessage,
            List<String> defects,
            Map<String, String> metadata) {
        public ContinuityHandoffVerdict {
            defects = List.copyOf(defects);
            metadata = Map.copyOf(metadata);
        }
    }

    /** Negotiates peer capabilities against toggles, relay storage gates, and power tiers. */
    public static CapabilityNegotiationResult negotiateCapabilities(CapabilityNegotiationRequest req) {
        Objects.requireNonNull(req, "req");
        if (req.helloCaps().size() > MAX_HELLO_CAPS) {
            throw new IllegalArgumentException(
                    "hello.caps exceeds max " + MAX_HELLO_CAPS + ": " + req.helloCaps().size());
        }
        List<String> invalidIds = new ArrayList<>();
        Set<String> validHello = partitionHelloCaps(req.helloCaps(), invalidIds);
        Set<String> effective = new LinkedHashSet<>();
        Set<String> blockedStorage = new LinkedHashSet<>();
        classifyEnabledCaps(req, validHello, effective, blockedStorage);
        Set<String> missing = collectMissingCaps(req.requiredCaps(), effective);
        List<String> remedies = buildDeficitRemedies(req, invalidIds, blockedStorage, missing);
        boolean ready = invalidIds.isEmpty() && missing.isEmpty()
                && req.actualPowerLevel().satisfies(req.requiredPowerLevel());
        return new CapabilityNegotiationResult(
                ready, effective, missing, blockedStorage, invalidIds, dedupe(remedies));
    }

    private static Set<String> partitionHelloCaps(List<String> helloCaps, List<String> invalidIds) {
        Set<String> validHello = new LinkedHashSet<>();
        for (String cap : helloCaps) {
            if (!CAP_ID_PATTERN.matcher(cap).matches()) {
                invalidIds.add(cap);
            } else {
                validHello.add(cap);
            }
        }
        return validHello;
    }

    private static void classifyEnabledCaps(
            CapabilityNegotiationRequest req,
            Set<String> validHello,
            Set<String> effective,
            Set<String> blockedStorage) {
        for (String cap : validHello) {
            if (!req.peerEnabledToggles().contains(cap)) {
                continue;
            }
            boolean relayBlocked = isStorageCapability(cap)
                    && req.transportMode() == TransportMode.RELAY
                    && !req.remoteFilesAllowed();
            if (relayBlocked) {
                blockedStorage.add(cap);
            } else {
                effective.add(cap);
            }
        }
    }

    private static Set<String> collectMissingCaps(Set<String> requiredCaps, Set<String> effective) {
        Set<String> missing = new LinkedHashSet<>();
        for (String required : requiredCaps) {
            if (!effective.contains(required)) {
                missing.add(required);
            }
        }
        return missing;
    }

    private static List<String> buildDeficitRemedies(
            CapabilityNegotiationRequest req,
            List<String> invalidIds,
            Set<String> blockedStorage,
            Set<String> missing) {
        List<String> remedies = new ArrayList<>();
        if (!invalidIds.isEmpty()) {
            List<String> sanitized = invalidIds.stream().map(bad -> bad.replaceAll("[\\r\\n,]", "?")).toList();
            remedies.add("REMEDY_SANITIZE_INVALID_CAP_IDS:" + String.join(",", sanitized));
        }
        if (!blockedStorage.isEmpty()) {
            remedies.add(REMEDY_ALLOW_REMOTE_FILES);
        }
        if (!req.actualPowerLevel().satisfies(req.requiredPowerLevel())) {
            remedies.add(req.requiredPowerLevel() == PowerLevel.ASSIST
                    ? REMEDY_ENABLE_ASSIST : REMEDY_ENABLE_ELEVATED);
        }
        List<String> sortedMissing = new ArrayList<>(missing);
        sortedMissing.sort(String::compareTo);
        for (String miss : sortedMissing) {
            if (!blockedStorage.contains(miss)) {
                remedies.add("REMEDY_ENABLE_CAPABILITY:" + miss);
            }
        }
        return remedies;
    }

    /** Evaluates Android VirtualDisplay touch routing, frame rate, FLAG_SECURE, and USB stability. */
    public static VirtualDisplayVerdict evaluateVirtualDisplay(VirtualDisplaySnapshot snap) {
        Objects.requireNonNull(snap, "snap");
        List<String> defects = new ArrayList<>();
        List<String> remedies = new ArrayList<>();
        if (snap.virtualDisplayId() <= 0) {
            defects.add("INVALID_VIRTUAL_DISPLAY_ID");
            remedies.add(REMEDY_FIX_TOUCH_DISPLAY_TARGET);
        } else if (snap.injectedTouchDisplayId() != snap.virtualDisplayId()) {
            defects.add(snap.injectedTouchDisplayId() == 0
                    ? "TOUCH_MISROUTED_TO_PRIMARY_DISPLAY_0_HYPEROS_1708"
                    : "TOUCH_DISPLAY_ID_MISMATCH");
            remedies.add(REMEDY_FIX_TOUCH_DISPLAY_TARGET);
        }
        if (!ALLOWED_FPS.contains(snap.targetFps())) {
            defects.add("UNSUPPORTED_FPS:" + snap.targetFps());
            remedies.add("REMEDY_SET_SUPPORTED_FPS_30_60_90_120");
        }
        if (snap.flagSecureActive() && !snap.fallbackOracleVerified()) {
            defects.add("FLAG_SECURE_UNHANDLED_BLANK_SURFACE");
            remedies.add(REMEDY_FLAG_SECURE_FALLBACK);
        }
        if (snap.transportMode() == TransportMode.USB_ADB
                && snap.sessionDropped()
                && snap.sessionDurationSec() <= MIN_USB_STABLE_SESSION_SEC) {
            defects.add("USB_SESSION_DROP_UNDER_60S_1692");
            remedies.add(REMEDY_USB_KEEPALIVE);
        }
        return new VirtualDisplayVerdict(defects.isEmpty(), defects, dedupe(remedies));
    }

    /** Verifies handoff URI scheme, media sync delta, OTP copy action, and report redaction. */
    public static ContinuityHandoffVerdict verifyContinuityHandoff(ContinuityHandoffEvent event) {
        Objects.requireNonNull(event, "event");
        List<String> defects = new ArrayList<>();
        String scheme = extractAllowedScheme(event.targetUri());
        if (scheme.isEmpty()) {
            defects.add("UNSUPPORTED_HANDOFF_URI_SCHEME");
            scheme = "invalid";
        }
        double deltaSec = Math.abs(event.targetMediaPositionSec() - event.sourceMediaPositionSec());
        if (!Double.isFinite(deltaSec) || deltaSec > MAX_MEDIA_DELTA_SEC) {
            defects.add("MEDIA_SYNC_DELTA_EXCEEDED:" + String.format(Locale.ROOT, "%.3f", deltaSec));
        }
        boolean otpActionOk = !event.otpNotificationPresent() || event.copyCodeActionDelivered();
        if (!otpActionOk) {
            defects.add("OTP_COPY_CODE_ACTION_MISSING");
        }
        String redacted = redactOtpCodes(event.rawNotificationText());
        Map<String, String> meta = new LinkedHashMap<>();
        meta.put("handoffScheme", scheme);
        meta.put("mediaDeltaSec", String.format(Locale.ROOT, "%.3f", deltaSec));
        meta.put("otpNotificationPresent", Boolean.toString(event.otpNotificationPresent()));
        meta.put("otpCopyCodeActionDelivered", Boolean.toString(event.copyCodeActionDelivered()));
        meta.put("rawOtpRedacted", Boolean.toString(!redacted.equals(event.rawNotificationText())));
        return new ContinuityHandoffVerdict(
                defects.isEmpty(), scheme, deltaSec, otpActionOk, redacted, defects, meta);
    }

    /** Redacts standalone 4-to-8-digit OTP codes from report text. */
    public static String redactOtpCodes(String input) {
        return OTP_CODE_PATTERN.matcher(Objects.requireNonNull(input, "input"))
                .replaceAll(REDACTED_OTP_TOKEN);
    }

    private static boolean isStorageCapability(String capId) {
        return capId.startsWith("storage.") || capId.startsWith("files.")
                || capId.endsWith(".storage") || capId.endsWith(".files")
                || capId.contains(".storage.") || capId.contains(".files.");
    }

    private static String extractAllowedScheme(String rawUri) {
        try {
            URI uri = URI.create(rawUri.trim());
            String scheme = uri.getScheme();
            if (scheme == null) {
                return "";
            }
            String lower = scheme.toLowerCase(Locale.ROOT);
            if ("https".equals(lower)) {
                return uri.getHost() != null ? lower : "";
            }
            return "geo".equals(lower) ? lower : "";
        } catch (IllegalArgumentException e) {
            return "";
        }
    }

    private static List<String> dedupe(List<String> items) {
        return new ArrayList<>(new LinkedHashSet<>(items));
    }
}
