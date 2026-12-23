package com.shaft.gui.browser.internal;

import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URI;
import java.util.Locale;
import java.util.Set;

/**
 * Browser egress SSRF classifier using raw-byte IPv4/IPv6 CIDR inspection to block private,
 * CGNAT, loopback (unless explicitly allowlisted), link-local, ULA ({@code fc00::/7} incl. AWS IPv6
 * IMDS {@code fd00:ec2::254}), IPv4-compatible/mapped IPv6, NAT64, Teredo, 6to4, IMDS
 * ({@code 169.254.169.254}), and Azure WireServer ({@code 168.63.129.16}) (CVE-2026-134533) (#8583).
 */
public final class BrowserEgressPolicyGuard {
    private BrowserEgressPolicyGuard() {
        throw new IllegalStateException("Utility class");
    }

    /** Returns {@code true} when {@code rawUrl} is permitted for egress given optional loopback host allowlist. */
    public static boolean isEgressAllowed(String rawUrl, Set<String> allowedLoopbackHosts) {
        return resolveAllowedAddresses(rawUrl, allowedLoopbackHosts).length > 0;
    }

    /**
     * Resolves and validates {@code rawUrl} once, returning pinned {@link InetAddress} targets so
     * callers can connect directly to the validated IP (preventing DNS-rebinding TOCTOU).
     * Returns an empty array when the URL or any resolved address is denied.
     */
    public static InetAddress[] resolveAllowedAddresses(String rawUrl, Set<String> allowedLoopbackHosts) {
        String normalizedHost = parseNormalizedHttpHost(rawUrl);
        if (normalizedHost.isEmpty()) {
            return new InetAddress[0];
        }
        try {
            boolean allowLoopback = isLoopbackAllowlisted(normalizedHost, allowedLoopbackHosts);
            InetAddress[] resolved = InetAddress.getAllByName(normalizedHost);
            return allAddressesAllowed(resolved, allowLoopback) ? resolved : new InetAddress[0];
        } catch (Exception ex) {
            return new InetAddress[0];
        }
    }

    private static String parseNormalizedHttpHost(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) {
            return "";
        }
        try {
            URI uri = URI.create(rawUrl);
            String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
            if (!"http".equals(scheme) && !"https".equals(scheme)) {
                return "";
            }
            String host = uri.getHost();
            return (host == null || host.isBlank()) ? "" : normalizeHost(host);
        } catch (IllegalArgumentException ex) {
            return "";
        }
    }

    private static boolean isLoopbackAllowlisted(String normalizedHost, Set<String> allowedLoopbackHosts) {
        return allowedLoopbackHosts != null && allowedLoopbackHosts.stream()
                .map(BrowserEgressPolicyGuard::normalizeHost)
                .anyMatch(normalizedHost::equals);
    }

    private static boolean allAddressesAllowed(InetAddress[] resolved, boolean allowLoopback) {
        if (resolved.length == 0) {
            return false;
        }
        for (InetAddress addr : resolved) {
            if (!isAddressAllowed(addr, allowLoopback)) {
                return false;
            }
        }
        return true;
    }

    /** Returns {@code true} strictly when {@code addr} is a globally routable public address. */
    public static boolean isPublicAddress(InetAddress addr) {
        return isAddressAllowed(addr, false);
    }

    private static boolean isAddressAllowed(InetAddress addr, boolean allowLoopback) {
        if (addr instanceof Inet4Address) {
            return isPublicIpv4(addr.getAddress(), allowLoopback);
        }
        if (addr instanceof Inet6Address) {
            return isPublicIpv6(addr.getAddress(), allowLoopback);
        }
        return false;
    }

    private static boolean isPublicIpv4(byte[] b, boolean allowLoopback) {
        int b0 = b[0] & 0xFF;
        if (b0 == 127) {
            return allowLoopback;
        }
        return !isBlockedIpv4Range(b0, b[1] & 0xFF, b[2] & 0xFF, b[3] & 0xFF);
    }

    private static boolean isBlockedIpv4Range(int b0, int b1, int b2, int b3) {
        long addr = ((long) b0 << 24) | ((long) b1 << 16) | ((long) b2 << 8) | b3;
        return matchesCidr(addr, 0x00000000L, 0xFF000000L)   // 0.0.0.0/8
                || matchesCidr(addr, 0x0A000000L, 0xFF000000L) // 10.0.0.0/8
                || matchesCidr(addr, 0x64400000L, 0xFFC00000L) // 100.64.0.0/10 CGNAT
                || matchesCidr(addr, 0xA83F8110L, 0xFFFFFFFFL) // 168.63.129.16/32 Azure WireServer
                || matchesCidr(addr, 0xA9FE0000L, 0xFFFF0000L) // 169.254.0.0/16 Link-local + IMDS
                || matchesCidr(addr, 0xAC100000L, 0xFFF00000L) // 172.16.0.0/12
                || matchesCidr(addr, 0xC0000000L, 0xFFFFFF00L) // 192.0.0.0/24 IETF protocol
                || matchesCidr(addr, 0xC0000200L, 0xFFFFFF00L) // 192.0.2.0/24 TEST-NET-1
                || matchesCidr(addr, 0xC0A80000L, 0xFFFF0000L) // 192.168.0.0/16
                || matchesCidr(addr, 0xC6120000L, 0xFFFE0000L) // 198.18.0.0/15 Benchmarking
                || matchesCidr(addr, 0xC6336400L, 0xFFFFFF00L) // 198.51.100.0/24 TEST-NET-2
                || matchesCidr(addr, 0xCB007100L, 0xFFFFFF00L) // 203.0.113.0/24 TEST-NET-3
                || b0 >= 224;                                  // multicast/reserved
    }

    private static boolean matchesCidr(long addr, long network, long mask) {
        return (addr & mask) == network;
    }

    private static boolean isPublicIpv6(byte[] b, boolean allowLoopback) {
        if (hasLeadingZeroBytes(b, 12)) {
            return isEmbeddedOrLoopbackIpv6(b, allowLoopback);
        }
        if (isIpv4Mapped(b) || isNat64WellKnown(b)) {
            return isPublicIpv4(new byte[] {b[12], b[13], b[14], b[15]}, allowLoopback);
        }
        return !isBlockedIpv6Prefix(b);
    }

    private static boolean hasLeadingZeroBytes(byte[] b, int count) {
        for (int i = 0; i < count; i++) {
            if (b[i] != 0) {
                return false;
            }
        }
        return true;
    }

    private static boolean isEmbeddedOrLoopbackIpv6(byte[] b, boolean allowLoopback) {
        boolean tailZero = b[12] == 0 && b[13] == 0 && b[14] == 0;
        if (tailZero && b[15] == 1) {
            return allowLoopback; // ::1
        }
        if (tailZero && b[15] == 0) {
            return false; // ::
        }
        return isPublicIpv4(new byte[] {b[12], b[13], b[14], b[15]}, allowLoopback); // ::/96 IPv4-compat
    }

    private static boolean isBlockedIpv6Prefix(byte[] b) {
        int h0 = b[0] & 0xFF;
        int h1 = b[1] & 0xFF;
        int h2 = b[2] & 0xFF;
        int h3 = b[3] & 0xFF;
        boolean ula = (h0 & 0xFE) == 0xFC;                                      // fc00::/7
        boolean linkLocal = h0 == 0xFE && (h1 & 0xC0) == 0x80;                  // fe80::/10
        boolean siteLocal = h0 == 0xFE && (h1 & 0xC0) == 0xC0;                  // fec0::/10 (deprecated)
        boolean multicast = h0 == 0xFF;
        boolean discard = h0 == 0x01 && h1 == 0 && hasZeroSlice(b, 2, 8);       // 0100::/64
        boolean sixToFour = h0 == 0x20 && h1 == 0x02;                           // 2002::/16
        boolean localNat64 = isNat64Local(b);                                   // 64:ff9b:1::/48
        boolean v4Translated = isIpv4Translated(b);                             // ::ffff:0:0:0/96 (RFC 2765)
        boolean v6Special = h0 == 0x20 && h1 == 0x01 && isSpecial2001(h2, h3, b);
        return ula || linkLocal || siteLocal || multicast || discard || sixToFour || localNat64 || v4Translated || v6Special;
    }

    private static boolean isSpecial2001(int h2, int h3, byte[] b) {
        boolean teredo = h2 == 0x00 && h3 == 0x00;                              // 2001::/32
        boolean doc = h2 == 0x0D && h3 == 0xB8;                                 // 2001:db8::/32
        boolean bench = h2 == 0x00 && h3 == 0x02 && b[4] == 0 && b[5] == 0;     // 2001:2::/48
        return teredo || doc || bench;
    }

    private static boolean hasZeroSlice(byte[] b, int from, int to) {
        for (int i = from; i < to; i++) {
            if (b[i] != 0) {
                return false;
            }
        }
        return true;
    }

    private static boolean isIpv4Mapped(byte[] b) {
        return hasLeadingZeroBytes(b, 10) && (b[10] & 0xFF) == 0xFF && (b[11] & 0xFF) == 0xFF;
    }

    private static boolean isIpv4Translated(byte[] b) {
        // ::ffff:0:0:0/96 (RFC 2765)
        return hasLeadingZeroBytes(b, 8) && (b[8] & 0xFF) == 0xFF && (b[9] & 0xFF) == 0xFF
                && b[10] == 0 && b[11] == 0;
    }

    private static boolean isNat64WellKnown(byte[] b) {
        // 64:ff9b::/96 (RFC 6052)
        return (b[0] & 0xFF) == 0x00 && (b[1] & 0xFF) == 0x64
                && (b[2] & 0xFF) == 0xFF && (b[3] & 0xFF) == 0x9B
                && hasZeroSlice(b, 4, 12);
    }

    private static boolean isNat64Local(byte[] b) {
        // 64:ff9b:1::/48 (RFC 8215)
        return (b[0] & 0xFF) == 0x00 && (b[1] & 0xFF) == 0x64
                && (b[2] & 0xFF) == 0xFF && (b[3] & 0xFF) == 0x9B
                && b[4] == 0 && b[5] == 1;
    }

    private static String normalizeHost(String host) {
        if (host == null) {
            return "";
        }
        String h = host.trim();
        if (h.startsWith("[") && h.endsWith("]")) {
            h = h.substring(1, h.length() - 1);
        }
        int pct = h.indexOf('%');
        if (pct > 0) {
            h = h.substring(0, pct);
        }
        if (h.startsWith("[")) {
            h = h.substring(1);
        }
        return h.toLowerCase(Locale.ROOT);
    }
}
