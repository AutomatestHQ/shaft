package com.shaft.dashboard.hrsd;

import com.shaft.dashboard.reporting.CidStakeholderDigestPlanner;
import com.shaft.dashboard.reporting.CidStakeholderDigestPlanner.AttachmentItem;
import com.shaft.dashboard.reporting.CidStakeholderDigestPlanner.DigestPlan;
import org.junit.jupiter.api.Test;

import java.net.ConnectException;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Deterministic JUnit 5 assertion suite for SDB-SHF-E2 (#8863).
 */
class HrsdParityGovernorAndDigestTest {

    @Test
    void bilingualCohortRtlBounceDigitsAndMobileDoctorHints() {
        var arCohort = BilingualRtlAndPreflightGovernor.extractCohort("[AR] Login Flow", "android", "riyadh");
        assertEquals("AR", arCohort.lang());
        assertEquals("ANDROID", arCohort.os());
        assertEquals("RIYADH", arCohort.location());
        assertEquals("Login Flow", arCohort.normalizedName());

        var fallbackCohort = BilingualRtlAndPreflightGovernor.extractCohort(null, "", " ");
        assertEquals("EN", fallbackCohort.lang());
        assertEquals("UNKNOWN", fallbackCohort.os());
        assertEquals("DEFAULT", fallbackCohort.location());

        assertTrue(BilingualRtlAndPreflightGovernor.clampRtlBounce("AR", 0.35) <= 0.08);
        assertEquals(0.35, BilingualRtlAndPreflightGovernor.clampRtlBounce("EN", 0.35));
        assertEquals(0.0, BilingualRtlAndPreflightGovernor.clampRtlBounce("EN", -0.2));
        assertEquals(0.0, BilingualRtlAndPreflightGovernor.clampRtlBounce("AR", Double.NaN));

        assertEquals("12345", BilingualRtlAndPreflightGovernor.normalizeArabicDigits("\u0661\u0662\u06F3\u06F4\u06F5"));
        assertEquals("", BilingualRtlAndPreflightGovernor.normalizeArabicDigits(null));
        assertEquals(42, BilingualRtlAndPreflightGovernor.parsePluralCount("\u0664\u0662 items"));
        assertEquals(-1, BilingualRtlAndPreflightGovernor.parsePluralCount("no count here"));
        assertEquals(-1, BilingualRtlAndPreflightGovernor.parsePluralCount(" "));
        assertEquals(-1, BilingualRtlAndPreflightGovernor.parsePluralCount("999999999999999999999"));

        var ime = BilingualRtlAndPreflightGovernor.analyzeMobileDoctorHints("<view/>", 0.70, true);
        assertTrue(ime.imeOcclusion());
        assertFalse(ime.anrDialog());
        assertEquals("ARABIC_IME_BOTTOM_45PCT_OCCLUSION", ime.summary());

        var anr = BilingualRtlAndPreflightGovernor.analyzeMobileDoctorHints("android:id/aerr_close", 0.1, false);
        assertTrue(anr.anrDialog());
        assertEquals("SYSTEM_ANR_DIALOG_DETECTED", anr.summary());

        var ok = BilingualRtlAndPreflightGovernor.analyzeMobileDoctorHints("<view/>", 0.2, false);
        assertEquals("OK", ok.summary());
    }

    @Test
    void preflightInfraStopPassedStoreAndWriteInterceptGuard() {
        assertTrue(BilingualRtlAndPreflightGovernor.validateOsArtifact("ANDROID", "app.apk").valid());
        assertTrue(BilingualRtlAndPreflightGovernor.validateOsArtifact("ANDROID", "app.aab").valid());
        assertTrue(BilingualRtlAndPreflightGovernor.validateOsArtifact("IOS", "app.ipa").valid());
        assertTrue(BilingualRtlAndPreflightGovernor.validateOsArtifact("IOS", "app.app").valid());

        var bad = BilingualRtlAndPreflightGovernor.validateOsArtifact("IOS", "app.apk");
        assertFalse(bad.valid());
        assertEquals("TOOL-001", bad.code());
        assertFalse(BilingualRtlAndPreflightGovernor.validateOsArtifact(null, "app.apk").valid());

        assertTrue(BilingualRtlAndPreflightGovernor.shouldTripInfraStop(new UnknownHostException("dns")));
        assertTrue(BilingualRtlAndPreflightGovernor.shouldTripInfraStop(new RuntimeException(new ConnectException("refused"))));
        assertTrue(BilingualRtlAndPreflightGovernor.shouldTripInfraStop(new RuntimeException("Error: socket hang up")));
        assertFalse(BilingualRtlAndPreflightGovernor.shouldTripInfraStop(new AssertionError("wrong text")));
        assertFalse(BilingualRtlAndPreflightGovernor.shouldTripInfraStop(null));

        byte[] apk = "apk-binary-v1".getBytes(StandardCharsets.UTF_8);
        String hash = BilingualRtlAndPreflightGovernor.sha256Hex(apk);
        assertEquals(hash, BilingualRtlAndPreflightGovernor.digestUtf8("apk-binary-v1"));
        assertTrue(BilingualRtlAndPreflightGovernor.evaluatePassedStoreSkip("t1", apk, Map.of("t1", hash)).skip());
        assertFalse(BilingualRtlAndPreflightGovernor.evaluatePassedStoreSkip(
                "t1", "v2".getBytes(StandardCharsets.UTF_8), Map.of("t1", hash)).skip());
        assertFalse(BilingualRtlAndPreflightGovernor.evaluatePassedStoreSkip("t1", null, null).skip());
        assertEquals("MISSING_ARTIFACT", BilingualRtlAndPreflightGovernor.evaluatePassedStoreSkip(
                "t1", new byte[0], Map.of("t1", BilingualRtlAndPreflightGovernor.sha256Hex(new byte[0]))).reason());
        assertFalse(BilingualRtlAndPreflightGovernor.evaluatePassedStoreSkip(null, apk, Map.of("t1", hash)).skip());

        var safeBadge = BilingualRtlAndPreflightGovernor.buildWriteInterceptBadge(true);
        assertEquals("NEVER_FORWARD_WRITES", safeBadge.mode());
        assertTrue(safeBadge.stagingSafe());
        var warnBadge = BilingualRtlAndPreflightGovernor.buildWriteInterceptBadge(false);
        assertEquals("PASSTHROUGH", warnBadge.mode());
        assertFalse(warnBadge.stagingSafe());
    }

    @Test
    void cwe93MimeSanitizerCidHtmlAndBudgetTrimmer() {
        String sanitized = CidStakeholderDigestPlanner.sanitizeMimeFilename("bad\r\nname\"x\\/y\u0007.zip");
        assertFalse(sanitized.contains("\r"));
        assertFalse(sanitized.contains("\n"));
        assertFalse(sanitized.contains("\""));
        assertFalse(sanitized.contains("\\"));
        assertFalse(sanitized.contains("/"));
        assertEquals("attachment.bin", CidStakeholderDigestPlanner.sanitizeMimeFilename("   "));
        assertEquals("attachment.bin", CidStakeholderDigestPlanner.sanitizeMimeFilename("\"\\\r\n"));
        assertEquals("attachment.bin", CidStakeholderDigestPlanner.sanitizeMimeFilename(".."));

        String html = CidStakeholderDigestPlanner.buildCidHtmlImages(List.of("Checkout <Error> & \"Quote\""));
        assertTrue(html.contains("cid:failure-0@shaft.local"));
        assertFalse(html.contains("data:"));
        assertTrue(html.contains("&lt;Error&gt;"));
        assertEquals("", CidStakeholderDigestPlanner.buildCidHtmlImages(List.of()));
        assertEquals("", CidStakeholderDigestPlanner.buildCidHtmlImages(null));

        long mb = 1024L * 1024L;
        DigestPlan skipped = CidStakeholderDigestPlanner.planAttachments(List.of(
                new AttachmentItem("huge.zip", "application/zip", 95 * mb)));
        assertTrue(skipped.skipEmail());
        assertEquals(List.of("huge.zip"), skipped.dropped());

        DigestPlan trimmed = CidStakeholderDigestPlanner.planAttachments(List.of(
                new AttachmentItem("summary.html", "text/html", 2 * mb),
                new AttachmentItem("allure-report.zip", "application/zip", 15 * mb),
                new AttachmentItem("failed-screenshots.zip", "application/zip", 12 * mb),
                new AttachmentItem("extra.log", "text/plain", 1 * mb)));
        assertFalse(trimmed.skipEmail());
        assertTrue(trimmed.totalBytes() <= 20 * mb);
        assertEquals(List.of("allure-report.zip"), trimmed.dropped());

        DigestPlan deepTrim = CidStakeholderDigestPlanner.planAttachments(List.of(
                new AttachmentItem("summary.html", "text/html", 12 * mb),
                new AttachmentItem("allure-report.zip", "application/zip", 15 * mb),
                new AttachmentItem("failed-screenshots.zip", "application/zip", 15 * mb),
                new AttachmentItem("trace.zip", "application/zip", 12 * mb)));
        assertFalse(deepTrim.skipEmail());
        assertTrue(deepTrim.totalBytes() <= 20 * mb);
        assertEquals(List.of("allure-report.zip", "failed-screenshots.zip", "trace.zip"), deepTrim.dropped());
    }
}
