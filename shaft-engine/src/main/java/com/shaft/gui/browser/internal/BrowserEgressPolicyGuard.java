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
        int b1 = b[1] & 0xFF;
        int b2 = b[2] & 0xFF;
        int b3 = b[3] & 0xFF;
        if (b0 == 127) {
            return allowLoopback;
        }
        if (b0 == 0 || b0 == 10 || b0 >= 224) {
            return false;
        }
        if (b0 == 100 && b1 >= 64 && b1 <= 127) {
            return false; // RFC 6598 CGNAT
        }
        if (b0 == 168 && b1 == 63 && b2 == 129 && b3 == 16) {
            return false; // Azure WireServer
        }
        if (b0 == 169 && b1 == 254) {
            return false; // Link-local + IMDS
        }
        if (b0 == 172 && b1 >= 16 && b1 <= 31) {
            return false;
        }
        if (b0 == 192 && b1 == 168) {
            return false;
        }
        return !(b0 == 198 && (b1 == 18 || b1 == 19)); // Benchmarking 198.18.0.0/15
    }

    private static boolean isPublicIpv6(byte[] b, boolean allowLoopback) {
        boolean allZero12 = true;
        for (int i = 0; i < 12; i++) {
            if (b[i] != 0) {
                allZero12 = false;
                break;
            }
        }
        if (allZero12) {
            if (b[12] == 0 && b[13] == 0 && b[14] == 0 && b[15] == 1) {
                return allowLoopback; // ::1
            }
            if (b[12] == 0 && b[13] == 0 && b[14] == 0 && b[15] == 0) {
                return false; // ::
            }
            return isPublicIpv4(new byte[] {b[12], b[13], b[14], b[15]}, allowLoopback); // ::/96 IPv4-compat
        }
        if (isIpv4Mapped(b) || isNat64(b)) {
            return isPublicIpv4(new byte[] {b[12], b[13], b[14], b[15]}, allowLoopback);
        }
        int h0 = b[0] & 0xFF;
        int h1 = b[1] & 0xFF;
        if ((h0 & 0xFE) == 0xFC) {
            return false; // fc00::/7 ULA (incl. fd00:ec2::254)
        }
        if (h0 == 0xFE && (h1 & 0xC0) == 0x80) {
            return false; // fe80::/10 link-local
        }
        if (h0 == 0xFF) {
            return false; // multicast
        }
        if (h0 == 0x20 && h1 == 0x02) {
            return false; // 2002::/16 6to4
        }
        return !(h0 == 0x20 && h1 == 0x01 && b[2] == 0 && b[3] == 0); // 2001::/32 Teredo
    }

    private static boolean isIpv4Mapped(byte[] b) {
        for (int i = 0; i < 10; i++) {
            if (b[i] != 0) {
                return false;
            }
        }
        return (b[10] & 0xFF) == 0xFF && (b[11] & 0xFF) == 0xFF;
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
