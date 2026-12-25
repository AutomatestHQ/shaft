package com.shaft.mcp.guard;

import org.junit.jupiter.api.Test;

import java.net.Inet6Address;
import java.net.InetAddress;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class McpTenantEndpointGuardTest {

    @Test
    void acceptsPinnedLauncherHttpsTenantUrlLoopbackAndEnvClientId() {
        var spec = new McpTenantEndpointGuard.ServerSpec(
                "docs-mcp",
                "npx",
                List.of("-y", "@acme/docs-mcp@1.4.2"),
                "https://mcp.tenant.example.com/v1",
                "{\"clientId\": \"${MCP_CLIENT_ID}\", \"tenantId\": \"tenant-a\"}"
        );
        var res = McpTenantEndpointGuard.inspect(spec);
        assertTrue(res.ok(), res.errors().toString());
        assertTrue(res.warnings().isEmpty());

        var loopback = new McpTenantEndpointGuard.ServerSpec(
                "local-mcp", "node", List.of("server.js"), "http://127.0.0.1:8080/mcp", null);
        var loopbackRes = McpTenantEndpointGuard.inspect(loopback);
        assertTrue(loopbackRes.ok(), loopbackRes.errors().toString());
        assertTrue(loopbackRes.warnings().isEmpty());

        var plainHttpRemote = new McpTenantEndpointGuard.ServerSpec(
                "plain-mcp", null, null, "http://mcp.tenant.example.com/mcp", null);
        var plainRes = McpTenantEndpointGuard.inspect(plainHttpRemote);
        assertTrue(plainRes.ok(), plainRes.errors().toString());
        assertTrue(plainRes.warnings().contains("non_tls_remote_endpoint:plain-mcp"));
    }

    @Test
    void rejectsUnpinnedLaunchersEmptyTenantUrlAndHardcodedOAuthCredentials() {
        var spec = new McpTenantEndpointGuard.ServerSpec(
                "risky-mcp",
                "npx",
                List.of("-y", "some-pkg@latest", "git+https://github.com/org/repo.git"),
                "",
                "{\"clientId\": \"1234567890-abcdef\", \"clientSecret\": \"hardcoded-secret\"}"
        );
        var res = McpTenantEndpointGuard.inspect(spec);
        assertFalse(res.ok());
        assertTrue(res.errors().contains("unpinned_latest_launcher:risky-mcp"));
        assertTrue(res.errors().contains("unpinned_git_plus_launcher:risky-mcp"));
        assertTrue(res.errors().contains("byo_tenant_url_empty:risky-mcp"));
        assertTrue(res.errors().contains("hardcoded_oauth_client_id:risky-mcp"));
        assertTrue(res.errors().contains("hardcoded_oauth_client_secret:risky-mcp"));
    }

    @Test
    void blocksSsrfPrivateRangesMetadataSchemesUserinfoObfuscatedIpsAndIpv6ZoneIds() {
        // Cloud metadata & RFC1918 & CGNAT & IPv4-mapped IPv6 & IPv6 ULA/link-local
        List<String> ssrfUrls = List.of(
                "http://169.254.169.254/latest/meta-data/",
                "https://10.0.0.1/mcp",
                "https://172.16.5.1/mcp",
                "https://192.168.1.10/mcp",
                "https://100.64.0.1/mcp",
                "https://0.0.0.0/mcp",
                "https://[::ffff:169.254.169.254]/mcp",
                "https://[::ffff:127.0.0.1]/mcp",
                "https://[fe80::1]/mcp",
                "https://[fc00::1]/mcp",
                "https://[fd12:3456::1]/mcp",
                "https://[::]/mcp"
        );
        for (String url : ssrfUrls) {
            var res = McpTenantEndpointGuard.inspect(
                    new McpTenantEndpointGuard.ServerSpec("ssrf", null, null, url, null));
            assertFalse(res.ok(), "Expected SSRF rejection for " + url);
            assertTrue(res.errors().contains("ssrf_disallowed_endpoint_host:ssrf"),
                    "Unexpected errors for " + url + ": " + res.errors());
        }

        // IPv6 zone ID smuggling (raw and percent-encoded)
        for (String zoneUrl : List.of("http://[::1%eth0]:8080/mcp", "https://[fe80::1%25eth0]/mcp")) {
            var res = McpTenantEndpointGuard.inspect(
                    new McpTenantEndpointGuard.ServerSpec("zone", null, null, zoneUrl, null));
            assertFalse(res.ok(), "Expected zone ID rejection for " + zoneUrl);
            assertTrue(res.errors().contains("ipv6_zone_id_disallowed:zone"), res.errors().toString());
        }

        // Obfuscated numeric IP hosts (decimal, hex, octal, shorthand)
        for (String obfUrl : List.of(
                "http://2130706433/mcp",
                "http://0x7f000001/mcp",
                "http://0177.0.0.1/mcp",
                "http://127.1/mcp")) {
            var res = McpTenantEndpointGuard.inspect(
                    new McpTenantEndpointGuard.ServerSpec("obf", null, null, obfUrl, null));
            assertFalse(res.ok(), "Expected obfuscated IP rejection for " + obfUrl);
            assertTrue(res.errors().contains("obfuscated_ip_host_disallowed:obf"), res.errors().toString());
        }

        // DNS-rebinding & internal domains
        for (String rebindUrl : List.of(
                "https://127.0.0.1.nip.io/mcp",
                "https://app.sslip.io/mcp",
                "https://metadata.google.internal/computeMetadata/v1/",
                "https://foo.localhost/mcp",
                "https://svc.local/mcp")) {
            var res = McpTenantEndpointGuard.inspect(
                    new McpTenantEndpointGuard.ServerSpec("rebind", null, null, rebindUrl, null));
            assertFalse(res.ok(), "Expected DNS-rebinding rejection for " + rebindUrl);
            assertTrue(res.errors().contains("dns_rebinding_host_disallowed:rebind"), res.errors().toString());
        }

        // Disallowed schemes, userinfo spoofing, control chars, and invalid URLs
        var fileScheme = McpTenantEndpointGuard.inspect(
                new McpTenantEndpointGuard.ServerSpec("file", null, null, "file:///etc/passwd", null));
        assertTrue(fileScheme.errors().contains("disallowed_endpoint_scheme:file"));

        var userinfoBypass = McpTenantEndpointGuard.inspect(
                new McpTenantEndpointGuard.ServerSpec("ui", null, null, "http://127.0.0.1@169.254.169.254/mcp", null));
        assertTrue(userinfoBypass.errors().contains("endpoint_userinfo_disallowed:ui"));

        var crlfUrl = McpTenantEndpointGuard.inspect(
                new McpTenantEndpointGuard.ServerSpec("crlf", null, null, "https://mcp.example.com/\r\n", null));
        assertTrue(crlfUrl.errors().contains("invalid_endpoint_url:crlf"));

        var badUri = McpTenantEndpointGuard.inspect(
                new McpTenantEndpointGuard.ServerSpec("bad", null, null, "https://[broken", null));
        assertTrue(badUri.errors().contains("invalid_endpoint_url:bad"));
    }

    @Test
    @SuppressWarnings("NullAway")
    void enforcesTenantIsolationAllowlistLoopbackDenialAndPreConnectResolvedAddresses() throws Exception {
        InetAddress publicIp = InetAddress.getByAddress("mcp.tenant-a.example.com", new byte[] {93, (byte) 184, (byte) 216, 34});
        InetAddress privateIp = InetAddress.getByAddress("mcp.tenant-a.example.com", new byte[] {10, 0, 0, 42});
        InetAddress mappedLoopback = InetAddress.getByAddress(
                "mapped", new byte[] {0, 0, 0, 0, 0, 0, 0, 0, 0, 0, (byte) 0xFF, (byte) 0xFF, 127, 0, 0, 1});
        InetAddress siitTranslated = InetAddress.getByAddress(
                "siit", new byte[] {0, 0, 0, 0, 0, 0, 0, 0, (byte) 0xFF, (byte) 0xFF, 0, 0, 93, (byte) 184, (byte) 216, 34});
        InetAddress publicV6 = InetAddress.getByAddress(
                "pub6", new byte[] {0x20, 0x01, 0x04, (byte) 0x86, 0x48, 0x60, 0, 0, 0, 0, 0, 0, 0, 0, (byte) 0x88, (byte) 0x88});

        assertFalse(McpTenantEndpointGuard.isDisallowedIpAddress(publicIp, false));
        assertFalse(McpTenantEndpointGuard.isDisallowedIpAddress(publicV6, false));
        assertTrue(McpTenantEndpointGuard.isDisallowedIpAddress(privateIp, false));
        assertTrue(McpTenantEndpointGuard.isDisallowedIpAddress(mappedLoopback, false));
        assertFalse(McpTenantEndpointGuard.isDisallowedIpAddress(mappedLoopback, true));
        assertTrue(McpTenantEndpointGuard.isDisallowedIpAddress(siitTranslated, true));

        var strictPolicy = new McpTenantEndpointGuard.TenantPolicy(
                "tenant-a",
                Set.of("tenant-a.example.com"),
                false,
                List.of(publicIp));

        var validSpec = new McpTenantEndpointGuard.ServerSpec(
                "mcp-a", null, null, "https://api.tenant-a.example.com/mcp", "{\"tenantId\": \"tenant-a\"}");
        assertTrue(McpTenantEndpointGuard.inspect(validSpec, strictPolicy).ok());

        // Suffix spoofing (eviltenant-a.example.com must NOT match tenant-a.example.com)
        var spoofedSuffix = new McpTenantEndpointGuard.ServerSpec(
                "mcp-spoof", null, null, "https://eviltenant-a.example.com/mcp", null);
        assertTrue(McpTenantEndpointGuard.inspect(spoofedSuffix, strictPolicy)
                .errors().contains("tenant_host_not_allowlisted:mcp-spoof"));

        // Cross-tenant ID mismatch in rawJson
        var crossTenant = new McpTenantEndpointGuard.ServerSpec(
                "mcp-cross", null, null, "https://tenant-a.example.com/mcp", "{\"tenantId\": \"tenant-b\"}");
        assertTrue(McpTenantEndpointGuard.inspect(crossTenant, strictPolicy)
                .errors().contains("cross_tenant_id_mismatch:mcp-cross"));

        // Loopback denied when tenant policy forbids loopback
        var loopbackSpec = new McpTenantEndpointGuard.ServerSpec(
                "mcp-loop", null, null, "http://localhost:8080/mcp", null);
        assertTrue(McpTenantEndpointGuard.inspect(loopbackSpec, strictPolicy)
                .errors().contains("loopback_disallowed_for_tenant:mcp-loop"));

        // DNS rebinding detected when hostname resolves to RFC1918 IP at connect time
        var rebindingPolicy = new McpTenantEndpointGuard.TenantPolicy(
                "tenant-a",
                Set.of("tenant-a.example.com"),
                false,
                List.of(privateIp));
        assertTrue(McpTenantEndpointGuard.inspect(validSpec, rebindingPolicy)
                .errors().contains("dns_rebinding_resolved_private_ip:mcp-a"));

        // Defensive GuardResult null normalization
        var emptyResult = new McpTenantEndpointGuard.GuardResult(true, null, null);
        assertTrue(emptyResult.errors().isEmpty());
        assertTrue(emptyResult.warnings().isEmpty());
    }

    @Test
    void coversReservedIpv4Ipv6RangesScopeIdsTrailingDotHostsAndPublicLiterals() throws Exception {
        // Additional reserved IPv4 and IPv6 special-use/transition ranges
        for (String url : List.of(
                "https://192.0.0.1/mcp",
                "https://192.0.2.1/mcp",
                "https://192.88.99.1/mcp",
                "https://198.18.0.1/mcp",
                "https://198.19.0.1/mcp",
                "https://198.51.100.1/mcp",
                "https://203.0.113.1/mcp",
                "https://224.0.0.1/mcp",
                "https://240.0.0.1/mcp",
                "https://[ff02::1]/mcp",
                "https://[::10.0.0.1]/mcp",
                "https://[::ffff:93.184.216.34]/mcp",
                "https://[::ffff:5db8:d822]/mcp",
                "https://[::ffff:0:93.184.216.34]/mcp",
                "https://[64:ff9b::169.254.169.254]/mcp",
                "https://[64:ff9b:1::1]/mcp",
                "https://[2002:0a00:0001::1]/mcp",
                "https://[2001:0000:4136:e378::1]/mcp",
                "https://[100::1]/mcp",
                "https://[2001:db8::1]/mcp")) {
            var res = McpTenantEndpointGuard.inspect(
                    new McpTenantEndpointGuard.ServerSpec("res", null, null, url, null));
            assertFalse(res.ok(), "Expected rejection for " + url);
            assertTrue(res.errors().contains("ssrf_disallowed_endpoint_host:res"), url + " -> " + res.errors());
        }

        // Invalid IPv4 octet (>255) and out-of-range TCP ports rejected as invalid_endpoint_url
        for (String badUrl : List.of(
                "https://999.1.1.1/mcp",
                "https://+1.2.3.4/mcp",
                "https://mcp.example.com:0/mcp",
                "https://mcp.example.com:70000/mcp")) {
            var badRes = McpTenantEndpointGuard.inspect(
                    new McpTenantEndpointGuard.ServerSpec("bad", null, null, badUrl, null));
            assertTrue(badRes.errors().contains("invalid_endpoint_url:bad"), badUrl + " -> " + badRes.errors());
        }

        // Malformed IPv4 octet forms rejected fail-closed without NumberFormatException
        for (String malformedUrl : List.of("https://1.2.3.999999999999/mcp", "https://1.2.3./mcp")) {
            assertFalse(McpTenantEndpointGuard.inspect(
                    new McpTenantEndpointGuard.ServerSpec("mal", null, null, malformedUrl, null)).ok(), malformedUrl);
        }
        for (String badHost : List.of(
                "+1.2.3.4",
                "-1.2.3.4",
                "01.2.3.4",
                "00.0.0.0",
                "\u0661.2.3.4",
                "\uFF11.2.3.4",
                " 1.2.3.4",
                "1.2.3.999999999999",
                "1.2.3.",
                "1.2.3.abc",
                "1.2.3",
                "999.1.1.1")) {
            assertNull(McpTenantEndpointGuard.parseStrictIpv4Octets(badHost), badHost);
        }

        // Legitimate hex-letter domains must NOT be misclassified as obfuscated numeric IPs
        for (String legitDomain : List.of("https://cafe.de/mcp", "https://db.de/mcp", "https://abc.ca/mcp")) {
            var okRes = McpTenantEndpointGuard.inspect(
                    new McpTenantEndpointGuard.ServerSpec("legit", null, null, legitDomain, null));
            assertTrue(okRes.ok(), legitDomain + " -> " + okRes.errors());
        }

        // Expanded unpinned git/shorthand launchers rejected
        for (String gitArg : List.of(
                "git://example.com/org/repo.git",
                "git+ssh://git@example.com/org/repo.git",
                "github:org/repo",
                "gitlab:org/repo",
                "bitbucket:org/repo",
                "--spec=github:org/repo",
                "pkg@github:org/repo",
                "pkg@git+https://github.com/org/repo.git")) {
            var gitRes = McpTenantEndpointGuard.inspect(
                    new McpTenantEndpointGuard.ServerSpec("git", "npx", List.of(gitArg), null, null));
            assertTrue(gitRes.errors().contains("unpinned_git_plus_launcher:git"), gitArg + " -> " + gitRes.errors());
        }

        // Remote hostname resolving to loopback is rejected EVEN when policy.allowLoopback() == true
        InetAddress loopbackV4 = InetAddress.getByAddress("rebind.example.com", new byte[] {127, 0, 0, 1});
        var loopbackAllowedPolicy = new McpTenantEndpointGuard.TenantPolicy(
                null, Set.of(), true, List.of(loopbackV4));
        var remoteRebind = new McpTenantEndpointGuard.ServerSpec(
                "reb", null, null, "https://rebind.example.com/mcp", null);
        assertTrue(McpTenantEndpointGuard.inspect(remoteRebind, loopbackAllowedPolicy)
                .errors().contains("dns_rebinding_resolved_private_ip:reb"));
        var localAllowed = new McpTenantEndpointGuard.ServerSpec(
                "loc", null, null, "http://localhost:8080/mcp", null);
        assertTrue(McpTenantEndpointGuard.inspect(localAllowed, loopbackAllowedPolicy).ok());

        // Escaped quotes inside JSON strings must not truncate OAuth or tenantId values
        var escapedJsonSpec = new McpTenantEndpointGuard.ServerSpec(
                "esc",
                null,
                null,
                "https://mcp.example.com/v1",
                "{\"clientId\": \"abc\\\"defghijk\", \"tenantId\": \"tenant\\\"b\"}");
        var escPolicy = new McpTenantEndpointGuard.TenantPolicy("tenant-a", Set.of(), false, List.of());
        var escRes = McpTenantEndpointGuard.inspect(escapedJsonSpec, escPolicy);
        assertTrue(escRes.errors().contains("hardcoded_oauth_client_id:esc"), escRes.errors().toString());
        assertTrue(escRes.errors().contains("cross_tenant_id_mismatch:esc"), escRes.errors().toString());

        // Large 10k-char closed & unclosed JSON values with escaped quotes must not StackOverflowError or backtrack
        String longPayload = "a\\\"b".repeat(3_500);
        long t0 = System.nanoTime();
        var longClosed = McpTenantEndpointGuard.inspect(
                new McpTenantEndpointGuard.ServerSpec(
                        "long-closed", null, null, "https://mcp.example.com/v1",
                        "{\"clientId\": \"" + longPayload + "\", \"clientSecret\": \"" + longPayload
                                + "\", \"tenantId\": \"" + longPayload + "\"}"),
                escPolicy);
        var longUnclosed = McpTenantEndpointGuard.inspect(
                new McpTenantEndpointGuard.ServerSpec(
                        "long-unclosed", null, null, "https://mcp.example.com/v1",
                        "{\"clientId\": \"" + longPayload),
                escPolicy);
        long elapsedMs = (System.nanoTime() - t0) / 1_000_000L;
        assertTrue(elapsedMs < 100L, "Long JSON scan took too long: " + elapsedMs + " ms");
        assertTrue(longClosed.errors().contains("hardcoded_oauth_client_id:long-closed"));
        assertTrue(longClosed.errors().contains("hardcoded_oauth_client_secret:long-closed"));
        assertTrue(longClosed.errors().contains("cross_tenant_id_mismatch:long-closed"));
        assertTrue(longUnclosed.ok(), longUnclosed.errors().toString());

        // Public IPv4 and IPv6 literals and trailing-dot FQDN accepted under matching policy
        var pubV4Spec = new McpTenantEndpointGuard.ServerSpec("pub4", null, null, "https://93.184.216.34/mcp", null);
        assertTrue(McpTenantEndpointGuard.inspect(pubV4Spec).ok());
        var pubV6Spec = new McpTenantEndpointGuard.ServerSpec("pub6", null, null, "https://[2001:4860:4860::8888]/mcp", null);
        assertTrue(McpTenantEndpointGuard.inspect(pubV6Spec).ok());

        var dottedSuffixPolicy = new McpTenantEndpointGuard.TenantPolicy(
                "tenant-a", Set.of(".example.com."), false, List.of());
        var trailingDotSpec = new McpTenantEndpointGuard.ServerSpec(
                "fqdn", null, null, "https://mcp.example.com./v1", "{\"tenantId\": \"${TENANT_ID}\"}");
        assertTrue(McpTenantEndpointGuard.inspect(trailingDotSpec, dottedSuffixPolicy).ok());

        // IPv6 loopback and scoped Inet6Address checks
        InetAddress v6Loopback = InetAddress.getByAddress("loop6",
                new byte[] {0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1});
        assertTrue(McpTenantEndpointGuard.isDisallowedIpAddress(v6Loopback, false));
        assertFalse(McpTenantEndpointGuard.isDisallowedIpAddress(v6Loopback, true));

        Inet6Address scopedV6 = Inet6Address.getByAddress(
                "scoped", new byte[] {0x20, 0x01, 0x04, (byte) 0x86, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1}, 2);
        assertTrue(McpTenantEndpointGuard.isDisallowedIpAddress(scopedV6, true));
    }
}
