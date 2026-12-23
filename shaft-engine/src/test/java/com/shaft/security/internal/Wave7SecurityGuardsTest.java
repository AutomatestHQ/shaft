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
        Assert.expectThrows(IllegalArgumentException.class,
                () -> BoundedStreamReader.readBounded(new ByteArrayInputStream(new byte[1]), 0));
        Assert.assertEquals(BoundedStreamReader.redactExceptionMessage(null, true), "");
        Assert.assertEquals(BoundedStreamReader.redactExceptionMessage(new RuntimeException(" "), true), "RuntimeException");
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
        Assert.assertTrue(TenantScopeAndCitationValidator.uncitedClaims(null, null).isEmpty());
        Map<String, List<String>> emptyRefs = new java.util.HashMap<>();
        emptyRefs.put("c3", null);
        emptyRefs.put("c4", List.of());
        Assert.assertEquals(TenantScopeAndCitationValidator.uncitedClaims(emptyRefs, Set.of()).size(), 2);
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
        Assert.assertEquals(LocalVaultTotpGenerator.generate(sha1Key, 59L, 30L, 6, null).length(), 6);
        Assert.assertEquals(LocalVaultTotpGenerator.generate(sha1Key, 59L, 30L, 8, "HmacSHA256").length(), 8);
        Assert.assertEquals(LocalVaultTotpGenerator.generate(sha1Key, 59L, 30L, 8, "HmacSHA512").length(), 8);
        Assert.expectThrows(IllegalArgumentException.class,
                () -> LocalVaultTotpGenerator.generate(new byte[0], 59L, 30L, 6, "HmacSHA1"));
        Assert.expectThrows(IllegalArgumentException.class,
                () -> LocalVaultTotpGenerator.generate(sha1Key, 59L, 30L, 7, "HmacSHA1"));
        Assert.expectThrows(IllegalArgumentException.class,
                () -> LocalVaultTotpGenerator.generate(sha1Key, 59L, 0L, 6, "HmacSHA1"));
        Assert.expectThrows(IllegalArgumentException.class,
                () -> LocalVaultTotpGenerator.generate(sha1Key, 59L, 30L, 6, "MD5"));
    }

    @Test
    public void coversEgressCidrMatrixAndCoreWebVitalsBranches() throws Exception {
        Assert.assertFalse(BrowserEgressPolicyGuard.isEgressAllowed("http://172.16.0.1/", Set.of()));
        Assert.assertFalse(BrowserEgressPolicyGuard.isEgressAllowed("http://192.168.1.1/", Set.of()));
        Assert.assertFalse(BrowserEgressPolicyGuard.isEgressAllowed("http://198.18.0.1/", Set.of()));
        Assert.assertFalse(BrowserEgressPolicyGuard.isEgressAllowed("http://224.0.0.1/", Set.of()));
        Assert.assertFalse(BrowserEgressPolicyGuard.isEgressAllowed("http://[::]/", Set.of()));
        Assert.assertFalse(BrowserEgressPolicyGuard.isEgressAllowed("http://[::ffff:127.0.0.1]/", Set.of()));
        Assert.assertTrue(BrowserEgressPolicyGuard.isEgressAllowed("http://[::ffff:93.184.216.34]/", Set.of()));
        Assert.assertFalse(BrowserEgressPolicyGuard.isEgressAllowed("http://[fe80::1]/", Set.of()));
        Assert.assertFalse(BrowserEgressPolicyGuard.isEgressAllowed("http://[ff02::1]/", Set.of()));
        Assert.assertFalse(BrowserEgressPolicyGuard.isEgressAllowed("http://[2001:0::1]/", Set.of()));
        Assert.assertFalse(BrowserEgressPolicyGuard.isEgressAllowed("http://[64:ff9b:1::10.0.0.1]/", Set.of()));
        Assert.assertFalse(BrowserEgressPolicyGuard.isEgressAllowed("http:///no-host", Set.of()));
        Assert.assertFalse(BrowserEgressPolicyGuard.isEgressAllowed("://bad", Set.of()));

        var okCwv = com.shaft.gui.internal.perf.CoreWebVitalsGate.evaluate(
                new com.shaft.gui.internal.perf.CoreWebVitalsGate.CwvSnapshot(0.05, "#hero", 1200, "#img", 80, "#btn"),
                0.1, 2500, 200);
        Assert.assertTrue(okCwv.passed());
        var failCwv = com.shaft.gui.internal.perf.CoreWebVitalsGate.evaluate(
                new com.shaft.gui.internal.perf.CoreWebVitalsGate.CwvSnapshot(0.3, "#shift", 3000, "#lcp", 400, "#inp"),
                0.1, 2500, 200);
        Assert.assertFalse(failCwv.passed());
        Assert.assertEquals(failCwv.violations().size(), 3);
        Assert.assertFalse(com.shaft.gui.internal.perf.CoreWebVitalsGate.evaluate(null, 0.1, 2500, 200).passed());

        // WebArtifactSecurityAssertions edge cases.
        Assert.assertEquals(WebArtifactSecurityAssertions.checkSvgResponseHeaders(null, null).size(), 2);
        Map<String, String> badCsp = new java.util.HashMap<>();
        badCsp.put(null, "ignored");
        badCsp.put("Content-Security-Policy", null);
        badCsp.put("X-Content-Type-Options", "text/plain");
        Assert.assertEquals(WebArtifactSecurityAssertions.checkSvgResponseHeaders(badCsp, List.of(" ", "sid=1; Path=/")).size(), 3);
        Assert.assertTrue(WebArtifactSecurityAssertions.checkSvgResponseHeaders(Map.of(
                "Content-Security-Policy", "sandbox allow-scripts",
                "X-Content-Type-Options", "nosniff"), List.of("sid=1; HttpOnly")).isEmpty());
        Assert.assertFalse(WebArtifactSecurityAssertions.hasWildcardPostMessage(null));
        Assert.assertFalse(WebArtifactSecurityAssertions.isPublicHttpUrl("ftp://93.184.216.34/"));
        Assert.assertFalse(WebArtifactSecurityAssertions.isPublicHttpUrl("http:///no-host"));
        Assert.assertFalse(WebArtifactSecurityAssertions.isPublicHttpUrl("://bad"));
        Assert.assertTrue(WebArtifactSecurityAssertions.isPublicHttpUrl("https://93.184.216.34/"));

        // BrowserEgressPolicyGuard public boundary neighbors + null inputs.
        Assert.assertFalse(BrowserEgressPolicyGuard.isEgressAllowed(null, null));
        Assert.assertTrue(BrowserEgressPolicyGuard.isEgressAllowed("http://100.63.255.255/", null));
        Assert.assertTrue(BrowserEgressPolicyGuard.isEgressAllowed("http://172.15.0.1/", Set.of()));
        Assert.assertTrue(BrowserEgressPolicyGuard.isEgressAllowed("http://172.32.0.1/", Set.of()));
        Assert.assertTrue(BrowserEgressPolicyGuard.isEgressAllowed("http://192.167.0.1/", Set.of()));
        Assert.assertTrue(BrowserEgressPolicyGuard.isEgressAllowed("http://198.17.0.1/", Set.of()));
        Assert.assertTrue(BrowserEgressPolicyGuard.isEgressAllowed("http://198.20.0.1/", Set.of()));
        Assert.assertTrue(BrowserEgressPolicyGuard.isEgressAllowed("http://168.63.129.17/", Set.of()));
        Assert.assertTrue(BrowserEgressPolicyGuard.isEgressAllowed("http://169.253.0.1/", Set.of()));
        Assert.assertTrue(BrowserEgressPolicyGuard.isEgressAllowed("http://223.255.255.1/", Set.of()));
        Assert.assertFalse(BrowserEgressPolicyGuard.isEgressAllowed("http://[::ffff:169.254.169.254]/", Set.of()));
        Assert.assertTrue(BrowserEgressPolicyGuard.isEgressAllowed("http://[64:ff9b::93.184.216.34]/", Set.of()));
        Assert.assertTrue(BrowserEgressPolicyGuard.isEgressAllowed("http://[2001:4860:4860::8888]/", Set.of()));
        Assert.assertTrue(BrowserEgressPolicyGuard.isPublicAddress(java.net.InetAddress.getByName("2001:4860:4860::8888")));
        Assert.assertFalse(BrowserEgressPolicyGuard.isPublicAddress(null));
        Assert.assertFalse(BrowserEgressPolicyGuard.isEgressAllowed("https://[fe80::1%eth0]/", Set.of()));
        Assert.assertFalse(BrowserEgressPolicyGuard.isEgressAllowed("http://198.19.0.1/", Set.of()));
        Assert.assertFalse(BrowserEgressPolicyGuard.isEgressAllowed("http://172.31.255.1/", Set.of()));
        Assert.assertTrue(BrowserEgressPolicyGuard.isEgressAllowed("http://[::1%25eth0]/", Set.of("[::1]")));
        // assert-justified: security review HIGH-7 blocks RFC 8215 local NAT64 64:ff9b:1::/48.
        Assert.assertFalse(BrowserEgressPolicyGuard.isEgressAllowed("http://[64:ff9b:1::93.184.216.34]/", Set.of()));
        Assert.assertFalse(BrowserEgressPolicyGuard.isEgressAllowed("http://[64:ff9b::10.0.0.1]/", Set.of()));
        Assert.assertTrue(BrowserEgressPolicyGuard.isEgressAllowed("http://[64:ff9b:2::1]/", Set.of()));
        Assert.assertTrue(BrowserEgressPolicyGuard.isPublicAddress(java.net.InetAddress.getByName("64:ff9b:2::1")));
        Assert.assertTrue(BrowserEgressPolicyGuard.isPublicAddress(java.net.InetAddress.getByName("0:0:0:0:0:fffe::1")));
        Assert.assertTrue(BrowserEgressPolicyGuard.isPublicAddress(java.net.InetAddress.getByName("2001:1::1")));
        Assert.assertFalse(BrowserEgressPolicyGuard.isPublicAddress(java.net.InetAddress.getByName("2002:5db8:d822::1")));
        Assert.assertTrue(BrowserEgressPolicyGuard.isPublicAddress(java.net.InetAddress.getByName("fe00::1")));
        Assert.assertFalse(BrowserEgressPolicyGuard.isPublicAddress(java.net.InetAddress.getByName("fe80::1")));
        Assert.assertFalse(BrowserEgressPolicyGuard.isPublicAddress(java.net.InetAddress.getByName("fec0::1")));
        Assert.assertFalse(BrowserEgressPolicyGuard.isPublicAddress(java.net.InetAddress.getByName("::ffff:0:93.184.216.34")));
        Assert.assertFalse(BrowserEgressPolicyGuard.isPublicAddress(java.net.InetAddress.getByName("192.0.0.1")));
        Assert.assertFalse(BrowserEgressPolicyGuard.isPublicAddress(java.net.InetAddress.getByName("192.0.2.1")));
        Assert.assertFalse(BrowserEgressPolicyGuard.isPublicAddress(java.net.InetAddress.getByName("198.51.100.1")));
        Assert.assertFalse(BrowserEgressPolicyGuard.isPublicAddress(java.net.InetAddress.getByName("203.0.113.1")));
        Assert.assertFalse(BrowserEgressPolicyGuard.isPublicAddress(java.net.InetAddress.getByName("2001:db8::1")));
        Assert.assertFalse(BrowserEgressPolicyGuard.isPublicAddress(java.net.InetAddress.getByName("2001:2::1")));
        Assert.assertFalse(BrowserEgressPolicyGuard.isPublicAddress(java.net.InetAddress.getByName("0100::1")));
        Assert.assertEquals(BrowserEgressPolicyGuard.resolveAllowedAddresses("http://93.184.216.34/", Set.of()).length, 1);
        Assert.assertEquals(BrowserEgressPolicyGuard.resolveAllowedAddresses("http://192.0.2.1/", Set.of()).length, 0);
        Assert.assertFalse(BrowserEgressPolicyGuard.isEgressAllowed("http://[::1/", Set.of()));
        Assert.assertFalse(BrowserEgressPolicyGuard.isEgressAllowed("mailto:a@example.org", Set.of()));
        Assert.assertFalse(BrowserEgressPolicyGuard.isEgressAllowed("http://[93.184.216.34", Set.of()));
        Assert.assertFalse(BrowserEgressPolicyGuard.isPublicAddress(java.net.InetAddress.getByName("::0.0.1.0")));
        Assert.assertTrue(BrowserEgressPolicyGuard.isPublicAddress(java.net.InetAddress.getByName("::93.184.216.34")));
        Assert.assertTrue(BrowserEgressPolicyGuard.isPublicAddress(java.net.InetAddress.getByName("0:0:0:0:0:fffe:1:1")));
        Assert.assertTrue(BrowserEgressPolicyGuard.isPublicAddress(java.net.InetAddress.getByName("0065:ff9b::1")));
        Assert.assertTrue(BrowserEgressPolicyGuard.isPublicAddress(java.net.InetAddress.getByName("64:ff9b:0100::1")));
        Assert.assertFalse(WebArtifactSecurityAssertions.checkSvgResponseHeaders(
                Map.of("Content-Security-Policy", "default-src 'none'", "X-Content-Type-Options", "nosniff"),
                List.of("sid=1; HttpOnly")).isEmpty());
        Assert.assertTrue(WebArtifactSecurityAssertions.hasWildcardPostMessage("win.postMessage(payload, `*`)"));
        Assert.assertFalse(WebArtifactSecurityAssertions.isPublicHttpUrl("http://"));
        Assert.assertTrue(new com.shaft.gui.internal.perf.CoreWebVitalsGate.CwvVerdict(true, null).violations().isEmpty());
        Assert.assertFalse(com.shaft.gui.internal.perf.CoreWebVitalsGate.evaluate(
                new com.shaft.gui.internal.perf.CoreWebVitalsGate.CwvSnapshot(-1.0, null, 100, null, 50, null),
                0.1, 2500, 200).passed());
        Assert.assertFalse(com.shaft.gui.internal.perf.CoreWebVitalsGate.evaluate(
                new com.shaft.gui.internal.perf.CoreWebVitalsGate.CwvSnapshot(0.05, null, 100, null, 50, null),
                Double.NaN, 2500, 200).passed());
        byte[] sha1Key = "12345678901234567890".getBytes(StandardCharsets.US_ASCII);
        Assert.assertEquals(LocalVaultTotpGenerator.generate(sha1Key, 59L, 30L, 6, " ").length(), 6);
        Assert.expectThrows(IllegalArgumentException.class,
                () -> LocalVaultTotpGenerator.generate(null, 59L, 30L, 6, "HmacSHA1"));
        Assert.expectThrows(IllegalArgumentException.class,
                () -> LocalVaultTotpGenerator.generate(new byte[5], 59L, 30L, 6, "HmacSHA1"));
        Assert.expectThrows(IllegalArgumentException.class,
                () -> LocalVaultTotpGenerator.generate(sha1Key, -1L, 30L, 6, "HmacSHA1"));

        // Pass-7 partial-branch coverage for BrowserEgressPolicyGuard.
        Assert.assertEquals(BrowserEgressPolicyGuard.resolveAllowedAddresses("", Set.of()).length, 0);
        Assert.assertEquals(BrowserEgressPolicyGuard.resolveAllowedAddresses("http://", Set.of()).length, 0);
        Assert.assertEquals(BrowserEgressPolicyGuard.resolveAllowedAddresses("http://invalid.invalid.nonexistent/", Set.of()).length, 0);
        Assert.assertFalse(BrowserEgressPolicyGuard.isEgressAllowed("http://[::1]:8080/", Set.of()));
        Assert.assertTrue(BrowserEgressPolicyGuard.isPublicAddress(java.net.InetAddress.getByName("0101::1")));
        Assert.assertTrue(BrowserEgressPolicyGuard.isPublicAddress(java.net.InetAddress.getByName("0100:0:0:1::1")));
        Assert.assertTrue(BrowserEgressPolicyGuard.isPublicAddress(java.net.InetAddress.getByName("2001:0db9::1")));
        Assert.assertTrue(BrowserEgressPolicyGuard.isPublicAddress(java.net.InetAddress.getByName("2001:2:1::1")));
        Assert.assertTrue(BrowserEgressPolicyGuard.isPublicAddress(java.net.InetAddress.getByName("fe40::1")));
        Assert.assertTrue(BrowserEgressPolicyGuard.isPublicAddress(java.net.InetAddress.getByName("64:ff9b::1:93.184.216.34")));
        Assert.assertTrue(BrowserEgressPolicyGuard.isPublicAddress(java.net.InetAddress.getByName("64:ff9b:0000:0001::1")));
    }
}
