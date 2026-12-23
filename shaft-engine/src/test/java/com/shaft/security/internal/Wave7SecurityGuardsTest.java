package com.shaft.security.internal;

import com.shaft.api.internal.BoundedStreamReader;
import com.shaft.gui.browser.internal.BrowserEgressPolicyGuard;
import com.shaft.validation.internal.TenantScopeAndCitationValidator;
import com.shaft.validation.internal.WebArtifactSecurityAssertions;
import org.testng.Assert;
import org.testng.annotations.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;

public class Wave7SecurityGuardsTest {
    @Test
    public void boundedStreamReaderRejectsOverflowAndRedactsExceptions() throws Exception {
        byte[] ok = BoundedStreamReader.readBounded(new ByteArrayInputStream("hello".getBytes(StandardCharsets.UTF_8)), 5);
        Assert.assertEquals(new String(ok, StandardCharsets.UTF_8), "hello");
        Assert.expectThrows(IllegalStateException.class, () ->
                BoundedStreamReader.readBounded(new ByteArrayInputStream("123456".getBytes(StandardCharsets.UTF_8)), 5));
        RuntimeException boom = new RuntimeException("db-password=secret");
        Assert.assertEquals(BoundedStreamReader.redactExceptionMessage(boom, false), "RuntimeException: [REDACTED]");
        Assert.assertTrue(BoundedStreamReader.redactExceptionMessage(boom, true).contains("db-password"));
    }

    @Test
    public void webArtifactAndTenantScopeValidatorsCatchSeededDefects() {
        List<String> issues = WebArtifactSecurityAssertions.checkSvgResponseHeaders(Map.of(
                "Content-Type", "image/svg+xml",
                "Set-Cookie", "sid=abc"));
        Assert.assertEquals(issues.size(), 3);
        Assert.assertTrue(WebArtifactSecurityAssertions.checkSvgResponseHeaders(Map.of(
                "Content-Security-Policy", "sandbox",
                "X-Content-Type-Options", "nosniff",
                "Set-Cookie", "sid=abc; HttpOnly")).isEmpty());
        Assert.assertTrue(WebArtifactSecurityAssertions.hasWildcardPostMessage("window.parent.postMessage(x, '*')"));
        Assert.assertFalse(WebArtifactSecurityAssertions.hasWildcardPostMessage("window.parent.postMessage(x, 'https://app.test')"));
        Assert.assertFalse(WebArtifactSecurityAssertions.isPublicHttpUrl("http://127.0.0.1:8080/a"));

        Assert.assertFalse(TenantScopeAndCitationValidator.delimiterCollisionPairs().isEmpty());
        Assert.assertEquals(
                TenantScopeAndCitationValidator.uncitedClaims(
                        Map.of("c1", List.of("e1"), "c2", List.of("missing")), Set.of("e1")),
                List.of("c2"));
    }

    @Test
    public void browserEgressPolicyBlocksMetadataWireServerAndPrivateHosts() throws Exception {
        Assert.assertFalse(BrowserEgressPolicyGuard.isEgressAllowed("http://169.254.169.254/latest/meta-data/", Set.of()));
        Assert.assertFalse(BrowserEgressPolicyGuard.isEgressAllowed("http://168.63.129.16/machine", Set.of()));
        Assert.assertFalse(BrowserEgressPolicyGuard.isEgressAllowed("http://100.64.0.1/", Set.of()));
        Assert.assertFalse(BrowserEgressPolicyGuard.isEgressAllowed("http://0.1.2.3/", Set.of()));
        Assert.assertFalse(BrowserEgressPolicyGuard.isEgressAllowed("http://[::a9fe:a9fe]/", Set.of()));
        Assert.assertFalse(BrowserEgressPolicyGuard.isEgressAllowed("http://[fd00:ec2::254]/", Set.of()));
        Assert.assertFalse(BrowserEgressPolicyGuard.isEgressAllowed("http://[64:ff9b::169.254.169.254]/", Set.of()));
        Assert.assertFalse(BrowserEgressPolicyGuard.isEgressAllowed("http://[2002:a9fe:a9fe::]/", Set.of()));
        Assert.assertFalse(BrowserEgressPolicyGuard.isEgressAllowed("http://[::127.0.0.1]/", Set.of()));
        Assert.assertFalse(BrowserEgressPolicyGuard.isEgressAllowed("http://127.0.0.1:8080/", Set.of()));
        Assert.assertTrue(BrowserEgressPolicyGuard.isEgressAllowed("http://127.0.0.1:8080/", Set.of("127.0.0.1")));
        Assert.assertTrue(BrowserEgressPolicyGuard.isEgressAllowed("http://[::1]:8080/", Set.of("[::1]")));
        Assert.assertFalse(BrowserEgressPolicyGuard.isEgressAllowed("http://10.0.0.5/internal", Set.of()));
        Assert.assertFalse(BrowserEgressPolicyGuard.isEgressAllowed("file:///etc/passwd", Set.of()));
        Assert.assertFalse(BrowserEgressPolicyGuard.isPublicAddress(java.net.InetAddress.getByName("100.64.0.1")));
        Assert.assertTrue(BrowserEgressPolicyGuard.isPublicAddress(java.net.InetAddress.getByName("93.184.216.34")));
        Assert.assertFalse(WebArtifactSecurityAssertions.checkSvgResponseHeaders(
                Map.of("Content-Security-Policy", "sandbox allow-scripts allow-same-origin", "X-Content-Type-Options", "nosniff"),
                List.of("a=1; HttpOnly", "b=2")).isEmpty());
        Assert.assertTrue(WebArtifactSecurityAssertions.hasWildcardPostMessage("parent.postMessage({a:1,b:2}, '*')"));
        Assert.assertFalse(com.shaft.gui.internal.perf.CoreWebVitalsGate.evaluate(
                new com.shaft.gui.internal.perf.CoreWebVitalsGate.CwvSnapshot(Double.NaN, null, 100, null, 50, null),
                0.1, 2500, 200).passed());
        Assert.assertTrue(com.shaft.gui.internal.dom.CasePreservingDomExtractor.extractorScript().contains("type==='password'"));
    }

    @Test
    public void totpMatchesRfc6238AppendixBVector() {
        byte[] sha1Key = "12345678901234567890".getBytes(StandardCharsets.US_ASCII);
        Assert.assertEquals(LocalVaultTotpGenerator.generate(sha1Key, 59L, 30L, 8, "HmacSHA1"), "94287082");
        Assert.assertEquals(LocalVaultTotpGenerator.generate(sha1Key, 1111111109L, 30L, 8, "HmacSHA1"), "07081804");
        Assert.assertEquals(LocalVaultTotpGenerator.generate(sha1Key, 1234567890L, 30L, 8, "HmacSHA1"), "89005924");
    }
}
