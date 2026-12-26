package com.shaft.mcp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.shaft.mcp.CrossDeviceContinuityAndCapabilityOracle.CapabilityNegotiationRequest;
import com.shaft.mcp.CrossDeviceContinuityAndCapabilityOracle.CapabilityNegotiationResult;
import com.shaft.mcp.CrossDeviceContinuityAndCapabilityOracle.ContinuityHandoffEvent;
import com.shaft.mcp.CrossDeviceContinuityAndCapabilityOracle.ContinuityHandoffVerdict;
import com.shaft.mcp.CrossDeviceContinuityAndCapabilityOracle.PowerLevel;
import com.shaft.mcp.CrossDeviceContinuityAndCapabilityOracle.TransportMode;
import com.shaft.mcp.CrossDeviceContinuityAndCapabilityOracle.VirtualDisplaySnapshot;
import com.shaft.mcp.CrossDeviceContinuityAndCapabilityOracle.VirtualDisplayVerdict;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

final class CrossDeviceContinuityAndCapabilityOracleTest {

    @Test
    void negotiateCapabilitiesPassesOnLanWithElevatedTier() {
        CapabilityNegotiationRequest req = new CapabilityNegotiationRequest(
                List.of("input.touch", "display.virtual", "storage.sync"),
                Set.of("input.touch", "display.virtual", "storage.sync"),
                Set.of("input.touch", "storage.sync"),
                PowerLevel.ELEVATED,
                PowerLevel.ASSIST,
                TransportMode.LAN_DIRECT,
                false);

        CapabilityNegotiationResult res = CrossDeviceContinuityAndCapabilityOracle.negotiateCapabilities(req);
        assertTrue(res.ready());
        assertTrue(res.missingCaps().isEmpty());
        assertTrue(res.blockedStorageCaps().isEmpty());
        assertTrue(res.deficitRemedies().isEmpty());
        assertEquals(3, res.effectiveCaps().size());
        assertEquals(3, PowerLevel.ELEVATED.rank());
        assertTrue(PowerLevel.ELEVATED.satisfies(PowerLevel.ASSIST));
        assertFalse(PowerLevel.STANDARD.satisfies(PowerLevel.ASSIST));
        assertEquals("code=[REDACTED_OTP]", CrossDeviceContinuityAndCapabilityOracle.redactOtpCodes("code=482910"));
    }

    @Test
    void negotiateCapabilitiesBlocksStorageOnRelayWithoutRemoteFilesAllowed() {
        CapabilityNegotiationRequest req = new CapabilityNegotiationRequest(
                List.of("input.touch", "storage.sync", "files.transfer", "peer.storage", "peer.files",
                        "peer.storage.meta", "foo.storage_info", "foo.fileshare"),
                Set.of("input.touch", "storage.sync", "files.transfer", "peer.storage", "peer.files",
                        "peer.storage.meta", "foo.storage_info", "foo.fileshare"),
                Set.of("input.touch", "storage.sync", "z.missing", "a.missing"),
                PowerLevel.STANDARD,
                PowerLevel.ELEVATED,
                TransportMode.RELAY,
                false);

        CapabilityNegotiationResult res = CrossDeviceContinuityAndCapabilityOracle.negotiateCapabilities(req);
        assertFalse(res.ready());
        assertEquals(
                Set.of("storage.sync", "files.transfer", "peer.storage", "peer.files", "peer.storage.meta"),
                res.blockedStorageCaps());
        assertTrue(res.effectiveCaps().containsAll(Set.of("foo.storage_info", "foo.fileshare")));
        int idxA = res.deficitRemedies().indexOf("REMEDY_ENABLE_CAPABILITY:a.missing");
        int idxZ = res.deficitRemedies().indexOf("REMEDY_ENABLE_CAPABILITY:z.missing");
        assertTrue(idxA >= 0 && idxZ > idxA);
        assertTrue(res.deficitRemedies().contains(
                CrossDeviceContinuityAndCapabilityOracle.REMEDY_ALLOW_REMOTE_FILES));
        assertTrue(res.deficitRemedies().contains(
                CrossDeviceContinuityAndCapabilityOracle.REMEDY_ENABLE_ELEVATED));
        assertThrows(UnsupportedOperationException.class, () -> res.deficitRemedies().add("x"));

        CapabilityNegotiationRequest relayAllowed = new CapabilityNegotiationRequest(
                List.of("storage.sync", "disabled.cap"),
                Set.of("storage.sync"),
                Set.of("storage.sync"),
                PowerLevel.STANDARD,
                PowerLevel.ASSIST,
                TransportMode.RELAY,
                true);
        CapabilityNegotiationResult allowedRes =
                CrossDeviceContinuityAndCapabilityOracle.negotiateCapabilities(relayAllowed);
        assertFalse(allowedRes.ready());
        assertTrue(allowedRes.blockedStorageCaps().isEmpty());
        assertTrue(allowedRes.deficitRemedies().contains(
                CrossDeviceContinuityAndCapabilityOracle.REMEDY_ENABLE_ASSIST));
    }

    @Test
    void negotiateCapabilitiesRejectsOver256CapsAndFlagsInvalidIds() {
        List<String> tooMany = new ArrayList<>();
        for (int i = 0; i < 257; i++) {
            tooMany.add("cap." + i);
        }
        CapabilityNegotiationRequest overflowReq = new CapabilityNegotiationRequest(
                tooMany, Set.of(), Set.of(),
                PowerLevel.STANDARD, PowerLevel.STANDARD, TransportMode.LAN_DIRECT, false);
        assertThrows(IllegalArgumentException.class,
                () -> CrossDeviceContinuityAndCapabilityOracle.negotiateCapabilities(overflowReq));

        List<String> exact256 = tooMany.subList(0, 256);
        CapabilityNegotiationRequest exactReq = new CapabilityNegotiationRequest(
                exact256, Set.of(), Set.of(),
                PowerLevel.STANDARD, PowerLevel.STANDARD, TransportMode.LAN_DIRECT, false);
        assertTrue(CrossDeviceContinuityAndCapabilityOracle.negotiateCapabilities(exactReq).ready());

        CapabilityNegotiationRequest badIdReq = new CapabilityNegotiationRequest(
                List.of("VALID_CAPS!", "input.touch\nnext", "a".repeat(65), "input.touch"),
                Set.of("input.touch"),
                Set.of("input.touch"),
                PowerLevel.STANDARD, PowerLevel.STANDARD, TransportMode.LAN_DIRECT, false);
        CapabilityNegotiationResult res = CrossDeviceContinuityAndCapabilityOracle.negotiateCapabilities(badIdReq);
        assertFalse(res.ready());
        assertEquals(3, res.invalidCapIds().size());
        assertEquals("VALID_CAPS!", res.invalidCapIds().get(0));
        assertTrue(res.deficitRemedies().stream().noneMatch(r -> r.contains("\n")));
    }

    @Test
    void evaluateVirtualDisplayCatchesHyperOs1708FlagSecureAndUsbDrop1692() {
        VirtualDisplaySnapshot bad = new VirtualDisplaySnapshot(
                7, 0, 60, true, false, TransportMode.USB_ADB, 60L, true);
        VirtualDisplayVerdict verdict = CrossDeviceContinuityAndCapabilityOracle.evaluateVirtualDisplay(bad);
        assertFalse(verdict.passed());
        assertTrue(verdict.defectCodes().contains("TOUCH_MISROUTED_TO_PRIMARY_DISPLAY_0_HYPEROS_1708"));
        assertTrue(verdict.defectCodes().contains("FLAG_SECURE_UNHANDLED_BLANK_SURFACE"));
        assertTrue(verdict.defectCodes().contains("USB_SESSION_DROP_UNDER_60S_1692"));
        assertTrue(verdict.remedies().contains(
                CrossDeviceContinuityAndCapabilityOracle.REMEDY_FIX_TOUCH_DISPLAY_TARGET));
        assertTrue(verdict.remedies().contains(
                CrossDeviceContinuityAndCapabilityOracle.REMEDY_FLAG_SECURE_FALLBACK));
        assertTrue(verdict.remedies().contains(
                CrossDeviceContinuityAndCapabilityOracle.REMEDY_USB_KEEPALIVE));

        VirtualDisplaySnapshot invalidAndMismatch = new VirtualDisplaySnapshot(
                0, 3, 24, false, false, TransportMode.LAN_DIRECT, 10L, true);
        VirtualDisplayVerdict badIdVerdict =
                CrossDeviceContinuityAndCapabilityOracle.evaluateVirtualDisplay(invalidAndMismatch);
        assertTrue(badIdVerdict.defectCodes().contains("INVALID_VIRTUAL_DISPLAY_ID"));
        assertTrue(badIdVerdict.defectCodes().contains("UNSUPPORTED_FPS:24"));

        VirtualDisplaySnapshot mismatch = new VirtualDisplaySnapshot(
                5, 2, 90, false, true, TransportMode.USB_ADB, 120L, true);
        assertTrue(CrossDeviceContinuityAndCapabilityOracle.evaluateVirtualDisplay(mismatch)
                .defectCodes().contains("TOUCH_DISPLAY_ID_MISMATCH"));

        VirtualDisplaySnapshot good = new VirtualDisplaySnapshot(
                7, 7, 120, true, true, TransportMode.USB_ADB, 61L, true);
        assertTrue(CrossDeviceContinuityAndCapabilityOracle.evaluateVirtualDisplay(good).passed());

        VirtualDisplaySnapshot lanDrop = new VirtualDisplaySnapshot(
                7, 7, 30, false, false, TransportMode.LAN_DIRECT, 10L, true);
        assertTrue(CrossDeviceContinuityAndCapabilityOracle.evaluateVirtualDisplay(lanDrop).passed());
    }

    @Test
    void verifyContinuityHandoffAndRedactsOtpCodes() {
        ContinuityHandoffEvent okEvent = new ContinuityHandoffEvent(
                "https://example.org/watch?v=42",
                120.0,
                121.5,
                true,
                true,
                "Your verification code is 482910. Do not share.");
        ContinuityHandoffVerdict ok = CrossDeviceContinuityAndCapabilityOracle.verifyContinuityHandoff(okEvent);
        assertTrue(ok.passed());
        assertEquals("https", ok.scheme());
        assertEquals(1.5, ok.mediaDeltaSec(), 0.001);
        assertTrue(ok.otpActionVerified());
        assertFalse(ok.redactedReportMessage().contains("482910"));
        assertTrue(ok.redactedReportMessage().contains("[REDACTED_OTP]"));
        assertEquals("true", ok.metadata().get("rawOtpRedacted"));

        ContinuityHandoffEvent geoBad = new ContinuityHandoffEvent(
                "geo:30.0444,31.2357",
                10.0,
                12.5,
                true,
                false,
                "OTP 12345678");
        ContinuityHandoffVerdict bad = CrossDeviceContinuityAndCapabilityOracle.verifyContinuityHandoff(geoBad);
        assertFalse(bad.passed());
        assertEquals("geo", bad.scheme());
        assertFalse(bad.otpActionVerified());
        assertFalse(bad.redactedReportMessage().contains("12345678"));
    }

    @Test
    void verifyContinuityRejectsUnsupportedRelativeMalformedAndNonFiniteInputs() {
        ContinuityHandoffEvent jsEvt = new ContinuityHandoffEvent(
                "javascript:alert(1)",
                5.0,
                5.0,
                false,
                false,
                "plain notification");
        ContinuityHandoffVerdict jsVerdict = CrossDeviceContinuityAndCapabilityOracle.verifyContinuityHandoff(jsEvt);
        assertFalse(jsVerdict.passed());
        assertEquals("invalid", jsVerdict.scheme());
        assertTrue(jsVerdict.defects().contains("UNSUPPORTED_HANDOFF_URI_SCHEME"));

        ContinuityHandoffEvent relEvt = new ContinuityHandoffEvent(
                "/relative/path", Double.NaN, 5.0, false, false, "plain");
        ContinuityHandoffVerdict relVerdict = CrossDeviceContinuityAndCapabilityOracle.verifyContinuityHandoff(relEvt);
        assertTrue(relVerdict.defects().contains("UNSUPPORTED_HANDOFF_URI_SCHEME"));
        assertTrue(relVerdict.defects().stream().anyMatch(d -> d.startsWith("MEDIA_SYNC_DELTA_EXCEEDED:")));

        ContinuityHandoffEvent badUriEvt = new ContinuityHandoffEvent(
                "https://example.org/a b", 1.0, 1.0, false, false, "code 123456789");
        ContinuityHandoffVerdict badUriVerdict =
                CrossDeviceContinuityAndCapabilityOracle.verifyContinuityHandoff(badUriEvt);
        assertTrue(badUriVerdict.defects().contains("UNSUPPORTED_HANDOFF_URI_SCHEME"));
        assertEquals("code 123456789", badUriVerdict.redactedReportMessage());

        ContinuityHandoffEvent noHostEvt = new ContinuityHandoffEvent(
                "https:/nohost", 1.0, 1.0, false, false, "plain");
        assertTrue(CrossDeviceContinuityAndCapabilityOracle.verifyContinuityHandoff(noHostEvt)
                .defects().contains("UNSUPPORTED_HANDOFF_URI_SCHEME"));
    }
}
