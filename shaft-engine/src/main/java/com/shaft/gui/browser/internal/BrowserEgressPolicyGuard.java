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
        try {
            URI uri = URI.create(rawUrl);
            String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
            if (!"http".equals(scheme) && !"https".equals(scheme)) {
                return false;
            }
            String host = uri.getHost();
            if (host == null || host.isBlank()) {
                return false;
            }
            String normalizedHost = normalizeHost(host);
            boolean loopbackExplicitlyAllowed = allowedLoopbackHosts != null
                    && allowedLoopbackHosts.stream()
                    .map(BrowserEgressPolicyGuard::normalizeHost)
                    .anyMatch(normalizedHost::equals);
            for (InetAddress addr : InetAddress.getAllByName(normalizedHost)) {
                if (!isAddressAllowed(addr, loopbackExplicitlyAllowed)) {
                    return false;
                }
            }
            return true;
        } catch (Exception ex) {
            return false;
        }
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
                || matchesCidr(addr, 0xC0A80000L, 0xFFFF0000L) // 192.168.0.0/16
                || matchesCidr(addr, 0xC6120000L, 0xFFFE0000L) // 198.18.0.0/15 Benchmarking
                || b0 >= 224;                                  // multicast/reserved
    }

    private static boolean matchesCidr(long addr, long network, long mask) {
        return (addr & mask) == network;
    }

    private static boolean isPublicIpv6(byte[] b, boolean allowLoopback) {
        if (hasLeadingZeroBytes(b, 12)) {
            return isEmbeddedOrLoopbackIpv6(b, allowLoopback);
        }
        if (isIpv4Mapped(b) || isNat64(b)) {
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
        boolean ula = (h0 & 0xFE) == 0xFC;                          // fc00::/7 (incl. fd00:ec2::254)
        boolean linkLocal = h0 == 0xFE && (h1 & 0xC0) == 0x80;      // fe80::/10
        boolean multicast = h0 == 0xFF;
        boolean sixToFour = h0 == 0x20 && h1 == 0x02;               // 2002::/16
        boolean teredo = h0 == 0x20 && h1 == 0x01 && b[2] == 0 && b[3] == 0; // 2001::/32
        return ula || linkLocal || multicast || sixToFour || teredo;
    }

    private static boolean isIpv4Mapped(byte[] b) {
        return hasLeadingZeroBytes(b, 10) && (b[10] & 0xFF) == 0xFF && (b[11] & 0xFF) == 0xFF;
    }

    private static boolean isNat64(byte[] b) {
        // 64:ff9b::/96 and 64:ff9b:1::/48
        if ((b[0] & 0xFF) != 0x00 || (b[1] & 0xFF) != 0x64
                || (b[2] & 0xFF) != 0xFF || (b[3] & 0xFF) != 0x9B) {
            return false;
        }
        return (b[4] == 0 && b[5] == 0) || (b[4] == 0 && b[5] == 1);
    }

    private static String normalizeHost(String host) {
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
