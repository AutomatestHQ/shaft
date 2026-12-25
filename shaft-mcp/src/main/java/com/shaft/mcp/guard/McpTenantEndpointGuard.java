package com.shaft.mcp.guard;

import org.jspecify.annotations.Nullable;

import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure-Java 25 MCP configuration and tenant endpoint preflight guard (+0 Maven runtime deps).
 *
 * <p>Rejects unpinned {@code @latest} and {@code git+} launchers, diagnoses empty BYO-tenant
 * {@code "url": ""} placeholders before socket connect, blocks SSRF, DNS-rebinding domains,
 * obfuscated numeric IP literals, IPv6 {@code %zone_id} smuggling, URL userinfo, disallowed
 * schemes, hardcoded OAuth client credentials, and cross-tenant endpoint/resolved-IP escapes.</p>
 */
public final class McpTenantEndpointGuard {
    private static final Pattern UNPINNED_LATEST = Pattern.compile("(?i)@latest\\b");
    private static final Pattern GIT_PLUS_SPEC = Pattern.compile(
            "(?i)(?:^|[\\s=@])(?:git\\+[a-z0-9+.-]+://|git://|(?:github|gitlab|bitbucket):[^\\s]+)");
    private static final Pattern OAUTH_CLIENT_ID_FIELD =
            Pattern.compile("\"client(?:Id|_id)\"\\s*:\\s*\"([^\"\\\\]*+(?:\\\\.[^\"\\\\]*+)*+)\"");
    private static final Pattern OAUTH_CLIENT_SECRET_FIELD =
            Pattern.compile("\"client(?:Secret|_secret)\"\\s*:\\s*\"([^\"\\\\]*+(?:\\\\.[^\"\\\\]*+)*+)\"");
    private static final Pattern TENANT_ID_FIELD =
            Pattern.compile("\"tenant(?:Id|_id)\"\\s*:\\s*\"([^\"\\\\]*+(?:\\\\.[^\"\\\\]*+)*+)\"");
    private static final Pattern ENV_PLACEHOLDER = Pattern.compile("^\\$\\{[A-Z0-9_]+}$");
    private static final Pattern DECIMAL_OR_HEX_INT = Pattern.compile("^(?:0[xX][0-9a-fA-F]+|[0-9]+)$");
    private static final Pattern DOTTED_NUMERIC = Pattern.compile(
            "^(?:0[xX][0-9a-fA-F]+|[0-9]+)(?:\\.(?:0[xX][0-9a-fA-F]+|[0-9]+)){1,3}$");
    private static final Pattern STRICT_IPV4 = Pattern.compile(
            "^(?:0|[1-9][0-9]{0,2})(?:\\.(?:0|[1-9][0-9]{0,2})){3}$");
    private static final int MAX_PORT = 65_535;
    private static final int IPV4_LOOPBACK_NETWORK = 0x7F000000;
    private static final int IPV4_LOOPBACK_MASK = 0xFF000000;
    private static final int[][] DISALLOWED_IPV4_CIDRS = {
            {0x00000000, 0xFF000000}, // 0.0.0.0/8 (this network / unspecified)
            {0x0A000000, 0xFF000000}, // 10.0.0.0/8 (RFC1918)
            {0x64400000, 0xFFC00000}, // 100.64.0.0/10 (CGNAT RFC6598)
            {0xA9FE0000, 0xFFFF0000}, // 169.254.0.0/16 (link-local / cloud metadata)
            {0xAC100000, 0xFFF00000}, // 172.16.0.0/12 (RFC1918)
            {0xC0000000, 0xFFFFFF00}, // 192.0.0.0/24 (IETF protocol assignments)
            {0xC0000200, 0xFFFFFF00}, // 192.0.2.0/24 (TEST-NET-1)
            {0xC0586300, 0xFFFFFF00}, // 192.88.99.0/24 (6to4 relay anycast)
            {0xC0A80000, 0xFFFF0000}, // 192.168.0.0/16 (RFC1918)
            {0xC6120000, 0xFFFE0000}, // 198.18.0.0/15 (benchmarking)
            {0xC6336400, 0xFFFFFF00}, // 198.51.100.0/24 (TEST-NET-2)
            {0xCB007100, 0xFFFFFF00}, // 203.0.113.0/24 (TEST-NET-3)
            {0xE0000000, 0xE0000000}  // 224.0.0.0/3 (multicast + reserved >= 224)
    };
    private static final byte[][] DISALLOWED_IPV6_PREFIXES = {
            {0x00, 0x64, (byte) 0xFF, (byte) 0x9B, 0, 0, 0, 0, 0, 0, 0, 0}, // 64:ff9b::/96 (NAT64 well-known)
            {0x00, 0x64, (byte) 0xFF, (byte) 0x9B, 0x00, 0x01},             // 64:ff9b:1::/48 (NAT64 local-use)
            {0x01, 0x00, 0, 0, 0, 0, 0, 0},                                 // 100::/64 (discard-only)
            {0x20, 0x01, 0x00, 0x00},                                       // 2001:0000::/32 (Teredo)
            {0x20, 0x01, 0x0D, (byte) 0xB8},                                // 2001:db8::/32 (documentation)
            {0x20, 0x02},                                                   // 2002::/16 (6to4)
            {0, 0, 0, 0, 0, 0, 0, 0, 0, 0, (byte) 0xFF, (byte) 0xFF},       // ::ffff:0:0/96 (IPv4-mapped)
            {0, 0, 0, 0, 0, 0, 0, 0, (byte) 0xFF, (byte) 0xFF, 0, 0}        // ::ffff:0:0:0/96 (IPv4-translated)
    };

    private static final Set<String> METADATA_AND_REBIND_EXACT = Set.of(
            "metadata.google.internal",
            "metadata",
            "instance-data",
            "instance-data.ec2.internal");
    private static final List<String> REBIND_OR_INTERNAL_SUFFIXES = List.of(
            ".nip.io",
            ".sslip.io",
            ".xip.io",
            ".localtest.me",
            ".lvh.me",
            ".local",
            ".internal",
            ".localhost");

    private McpTenantEndpointGuard() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * MCP server configuration descriptor inspected prior to launch or connection.
     *
     * @param name server identifier
     * @param command optional process launcher executable
     * @param args optional process launcher arguments
     * @param url optional remote/local endpoint URL
     * @param rawJson optional raw JSON configuration payload
     */
    public record ServerSpec(
            String name,
            @Nullable String command,
            @Nullable List<String> args,
            @Nullable String url,
            @Nullable String rawJson) {
        /** Normalizes optional argument lists to immutable copies. */
        public ServerSpec {
            Objects.requireNonNull(name, "name");
            args = args == null ? List.of() : List.copyOf(args);
        }
    }

    /**
     * Optional tenant isolation and pre-connect DNS resolution policy.
     *
     * @param tenantId expected tenant identifier for cross-tenant verification (optional)
     * @param allowedHostSuffixes permitted DNS host suffixes enforced on strict label boundaries (optional)
     * @param allowLoopback whether loopback endpoints ({@code 127.0.0.1}, {@code localhost}, {@code ::1}) are allowed
     * @param resolvedAddresses optional pre-connect resolved IP addresses to verify against private/SSRF ranges
     */
    public record TenantPolicy(
            @Nullable String tenantId,
            @Nullable Set<String> allowedHostSuffixes,
            boolean allowLoopback,
            @Nullable List<InetAddress> resolvedAddresses) {
        /** Normalizes collection fields to immutable copies. */
        public TenantPolicy {
            allowedHostSuffixes = allowedHostSuffixes == null ? Set.of() : Set.copyOf(allowedHostSuffixes);
            resolvedAddresses = resolvedAddresses == null ? List.of() : List.copyOf(resolvedAddresses);
        }
    }

    /**
     * Deterministic guard inspection outcome.
     *
     * @param ok {@code true} when zero blocking errors were found
     * @param errors immutable list of blocking error codes
     * @param warnings immutable list of non-blocking advisory warnings
     */
    public record GuardResult(boolean ok, List<String> errors, List<String> warnings) {
        /** Normalizes error and warning lists to immutable copies. */
        public GuardResult {
            errors = errors == null ? List.of() : List.copyOf(errors);
            warnings = warnings == null ? List.of() : List.copyOf(warnings);
        }
    }

    /**
     * Inspects an MCP server specification with default loopback-tolerant endpoint policy.
     *
     * @param spec server specification to validate
     * @return structured {@link GuardResult}
     */
    public static GuardResult inspect(ServerSpec spec) {
        return inspect(spec, new TenantPolicy(null, Set.of(), true, List.of()));
    }

    /**
     * Inspects an MCP server specification under an explicit tenant isolation and DNS-rebinding policy.
     *
     * @param spec server specification to validate
     * @param policy tenant allowlist, loopback policy, and optional pre-connect resolved IP addresses
     * @return structured {@link GuardResult}
     */
    public static GuardResult inspect(ServerSpec spec, TenantPolicy policy) {
        Objects.requireNonNull(spec, "spec");
        Objects.requireNonNull(policy, "policy");
        List<String> errors = new ArrayList<>();
        List<String> warnings = new ArrayList<>();

        inspectLauncher(spec, errors);
        boolean urlIsCanonicalLoopback = inspectUrl(spec, policy, errors, warnings);
        inspectRawJson(spec, policy, errors);
        inspectResolvedAddresses(spec.name(), policy, urlIsCanonicalLoopback, errors);

        return new GuardResult(errors.isEmpty(), List.copyOf(errors), List.copyOf(warnings));
    }

    /**
     * Verifies whether a resolved {@link InetAddress} is disallowed for untrusted remote egress
     * (covering loopback, link-local/metadata, RFC1918, CGNAT, IPv6 ULA, multicast, unspecified,
     * and IPv4-mapped IPv6 addresses).
     *
     * @param address resolved IP address
     * @param allowLoopback whether loopback addresses are permitted
     * @return {@code true} when the address must be blocked
     */
    public static boolean isDisallowedIpAddress(InetAddress address, boolean allowLoopback) {
        Objects.requireNonNull(address, "address");
        if (address instanceof Inet6Address inet6 && inet6.getScopeId() != 0) {
            return true;
        }
        byte[] raw = address.getAddress();
        if (raw.length == 4) {
            return isDisallowedIpv4Bytes(raw, allowLoopback);
        }
        if (raw.length == 16) {
            return isDisallowedIpv6Bytes(raw, address, allowLoopback);
        }
        return true;
    }

    private static void inspectLauncher(ServerSpec spec, List<String> errors) {
        String launcher = (spec.command() == null ? "" : spec.command()) + " "
                + String.join(" ", spec.args() == null ? List.of() : spec.args());
        if (UNPINNED_LATEST.matcher(launcher).find()) {
            errors.add("unpinned_latest_launcher:" + spec.name());
        }
        if (GIT_PLUS_SPEC.matcher(launcher).find()) {
            errors.add("unpinned_git_plus_launcher:" + spec.name());
        }
    }

    private static boolean inspectUrl(
            ServerSpec spec, TenantPolicy policy, List<String> errors, List<String> warnings) {
        String rawUrl = spec.url();
        if (rawUrl == null) {
            return false;
        }
        String trimmed = rawUrl.trim();
        if (trimmed.isEmpty()) {
            errors.add("byo_tenant_url_empty:" + spec.name());
            return false;
        }
        if (hasControlChars(rawUrl)) {
            errors.add("invalid_endpoint_url:" + spec.name());
            return false;
        }
        URI uri = parseStrictUri(trimmed, spec.name(), errors);
        if (uri == null) {
            return false;
        }
        return inspectParsedUri(uri, spec.name(), policy, errors, warnings);
    }

    private static @Nullable URI parseStrictUri(String trimmed, String name, List<String> errors) {
        if (hasZoneIdInAuthority(trimmed)) {
            errors.add("ipv6_zone_id_disallowed:" + name);
            return null;
        }
        try {
            return new URI(trimmed);
        } catch (URISyntaxException ex) {
            errors.add("invalid_endpoint_url:" + name);
            return null;
        }
    }

    private static boolean inspectParsedUri(
            URI uri, String name, TenantPolicy policy, List<String> errors, List<String> warnings) {
        String scheme = validateSchemeUserInfoAndPort(uri, name, errors);
        if (scheme == null) {
            return false;
        }
        String host = extractNormalizedHost(uri, name, errors);
        if (host == null) {
            return false;
        }
        return inspectEndpointHost(host, scheme, name, policy, errors, warnings);
    }

    private static @Nullable String validateSchemeUserInfoAndPort(URI uri, String name, List<String> errors) {
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!"https".equals(scheme) && !"http".equals(scheme)) {
            errors.add("disallowed_endpoint_scheme:" + name);
            return null;
        }
        if (uri.getRawUserInfo() != null) {
            errors.add("endpoint_userinfo_disallowed:" + name);
            return null;
        }
        int port = uri.getPort();
        if (port != -1 && (port < 1 || port > MAX_PORT)) {
            errors.add("invalid_endpoint_url:" + name);
            return null;
        }
        return scheme;
    }

    private static boolean inspectEndpointHost(
            String host, String scheme, String name, TenantPolicy policy, List<String> errors, List<String> warnings) {
        if (isCanonicalLoopbackHost(host)) {
            if (!policy.allowLoopback()) {
                errors.add("loopback_disallowed_for_tenant:" + name);
            }
            return true;
        }
        if (checkHostSsrfAndRebinding(host, name, errors)) {
            return false;
        }
        enforceTenantHostAllowlist(host, name, policy, errors);
        if ("http".equals(scheme)) {
            warnings.add("non_tls_remote_endpoint:" + name);
        }
        return false;
    }

    private static @Nullable String extractNormalizedHost(URI uri, String name, List<String> errors) {
        String host = uri.getHost();
        if (host == null || host.isBlank()) {
            classifyMissingHost(uri.getRawAuthority(), name, errors);
            return null;
        }
        if (host.indexOf('%') >= 0) {
            errors.add("ipv6_zone_id_disallowed:" + name);
            return null;
        }
        String lower = host.toLowerCase(Locale.ROOT);
        while (lower.endsWith(".")) {
            lower = lower.substring(0, lower.length() - 1);
        }
        if (lower.isEmpty()) {
            errors.add("invalid_endpoint_url:" + name);
            return null;
        }
        return lower;
    }

    private static void classifyMissingHost(@Nullable String rawAuthority, String name, List<String> errors) {
        if (rawAuthority != null && !rawAuthority.isBlank()) {
            int colon = rawAuthority.indexOf(':');
            String candidate = (colon >= 0 ? rawAuthority.substring(0, colon) : rawAuthority)
                    .toLowerCase(Locale.ROOT);
            if (STRICT_IPV4.matcher(candidate).matches() && parseStrictIpv4Octets(candidate) == null) {
                errors.add("invalid_endpoint_url:" + name);
                return;
            }
            if (DECIMAL_OR_HEX_INT.matcher(candidate).matches() || DOTTED_NUMERIC.matcher(candidate).matches()) {
                errors.add("obfuscated_ip_host_disallowed:" + name);
                return;
            }
        }
        errors.add("invalid_endpoint_url:" + name);
    }

    private static boolean checkHostSsrfAndRebinding(String host, String name, List<String> errors) {
        if (host.startsWith("[") && host.endsWith("]")) {
            return checkIpv6LiteralHost(host.substring(1, host.length() - 1), name, errors);
        }
        if (DECIMAL_OR_HEX_INT.matcher(host).matches()) {
            errors.add("obfuscated_ip_host_disallowed:" + name);
            return true;
        }
        if (DOTTED_NUMERIC.matcher(host).matches()) {
            return checkDottedNumericHost(host, name, errors);
        }
        if (METADATA_AND_REBIND_EXACT.contains(host) || hasRebindOrInternalSuffix(host)) {
            errors.add("dns_rebinding_host_disallowed:" + name);
            return true;
        }
        return false;
    }

    private static boolean checkDottedNumericHost(String host, String name, List<String> errors) {
        if (!STRICT_IPV4.matcher(host).matches()) {
            errors.add("obfuscated_ip_host_disallowed:" + name);
            return true;
        }
        byte[] octets = parseStrictIpv4Octets(host);
        if (octets == null) {
            errors.add("invalid_endpoint_url:" + name);
            return true;
        }
        if (isDisallowedIpv4Bytes(octets, false)) {
            errors.add("ssrf_disallowed_endpoint_host:" + name);
            return true;
        }
        return false;
    }

    private static boolean checkIpv6LiteralHost(String bareIpv6, String name, List<String> errors) {
        if (bareIpv6.indexOf('%') >= 0) {
            errors.add("ipv6_zone_id_disallowed:" + name);
            return true;
        }
        try {
            InetAddress addr = InetAddress.getByName(bareIpv6);
            if (addr instanceof Inet4Address || isDisallowedIpAddress(addr, false)) {
                errors.add("ssrf_disallowed_endpoint_host:" + name);
                return true;
            }
            return false;
        } catch (Exception ex) {
            errors.add("invalid_endpoint_url:" + name);
            return true;
        }
    }

    private static void enforceTenantHostAllowlist(
            String host, String name, TenantPolicy policy, List<String> errors) {
        Set<String> suffixes = policy.allowedHostSuffixes();
        if (suffixes == null || suffixes.isEmpty()) {
            return;
        }
        for (String rawSuffix : suffixes) {
            String suffix = normalizeSuffix(rawSuffix);
            if (!suffix.isEmpty() && (host.equals(suffix) || host.endsWith("." + suffix))) {
                return;
            }
        }
        errors.add("tenant_host_not_allowlisted:" + name);
    }

    private static void inspectRawJson(ServerSpec spec, TenantPolicy policy, List<String> errors) {
        String rawJson = spec.rawJson();
        if (rawJson == null || rawJson.isBlank()) {
            return;
        }
        if (hasHardcodedLiteral(OAUTH_CLIENT_ID_FIELD, rawJson, 6)) {
            errors.add("hardcoded_oauth_client_id:" + spec.name());
        }
        if (hasHardcodedLiteral(OAUTH_CLIENT_SECRET_FIELD, rawJson, 1)) {
            errors.add("hardcoded_oauth_client_secret:" + spec.name());
        }
        checkDeclaredTenantId(rawJson, spec.name(), policy.tenantId(), errors);
    }

    private static boolean hasHardcodedLiteral(Pattern pattern, String json, int minLength) {
        Matcher matcher = pattern.matcher(json);
        while (matcher.find()) {
            String value = matcher.group(1).trim();
            if (value.length() >= minLength && !ENV_PLACEHOLDER.matcher(value).matches()) {
                return true;
            }
        }
        return false;
    }

    private static void checkDeclaredTenantId(
            String json, String name, @Nullable String expectedTenantId, List<String> errors) {
        if (expectedTenantId == null || expectedTenantId.isBlank()) {
            return;
        }
        Matcher matcher = TENANT_ID_FIELD.matcher(json);
        while (matcher.find()) {
            String declared = matcher.group(1).trim();
            if (!declared.isEmpty() && !ENV_PLACEHOLDER.matcher(declared).matches()
                    && !declared.equals(expectedTenantId)) {
                errors.add("cross_tenant_id_mismatch:" + name);
                return;
            }
        }
    }

    private static void inspectResolvedAddresses(
            String name, TenantPolicy policy, boolean urlIsCanonicalLoopback, List<String> errors) {
        List<InetAddress> resolved = policy.resolvedAddresses();
        if (resolved == null || resolved.isEmpty()) {
            return;
        }
        boolean allowLoopback = policy.allowLoopback() && urlIsCanonicalLoopback;
        for (InetAddress address : resolved) {
            if (address == null || isDisallowedIpAddress(address, allowLoopback)) {
                errors.add("dns_rebinding_resolved_private_ip:" + name);
                return;
            }
        }
    }

    private static boolean isCanonicalLoopbackHost(String host) {
        return "127.0.0.1".equals(host) || "localhost".equals(host) || "[::1]".equals(host);
    }

    private static boolean hasRebindOrInternalSuffix(String host) {
        for (String suffix : REBIND_OR_INTERNAL_SUFFIXES) {
            if (host.endsWith(suffix)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasControlChars(String raw) {
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c < 0x20 || c == 0x7F) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasZoneIdInAuthority(String trimmedUrl) {
        int schemeEnd = trimmedUrl.indexOf("://");
        if (schemeEnd < 0) {
            return false;
        }
        int authStart = schemeEnd + 3;
        int authEnd = findAuthorityEnd(trimmedUrl, authStart);
        String authority = trimmedUrl.substring(authStart, authEnd);
        int openBracket = authority.indexOf('[');
        int closeBracket = authority.indexOf(']');
        if (openBracket >= 0 && closeBracket > openBracket) {
            return authority.substring(openBracket + 1, closeBracket).indexOf('%') >= 0;
        }
        return false;
    }

    private static int findAuthorityEnd(String url, int start) {
        for (int i = start; i < url.length(); i++) {
            char c = url.charAt(i);
            if (c == '/' || c == '?' || c == '#') {
                return i;
            }
        }
        return url.length();
    }

    static byte @Nullable [] parseStrictIpv4Octets(String host) {
        String[] parts = host.split("\\.", -1);
        if (parts.length != 4) {
            return null;
        }
        byte[] octets = new byte[4];
        for (int i = 0; i < 4; i++) {
            int val = parseIpv4Octet(parts[i]);
            if (val < 0) {
                return null;
            }
            octets[i] = (byte) val;
        }
        return octets;
    }

    private static int parseIpv4Octet(String segment) {
        int len = segment.length();
        if (len == 0 || len > 3 || (len > 1 && segment.charAt(0) == '0')) {
            return -1;
        }
        int val = 0;
        for (int i = 0; i < len; i++) {
            char c = segment.charAt(i);
            if (c < '0' || c > '9') {
                return -1;
            }
            val = val * 10 + (c - '0');
        }
        return val <= 255 ? val : -1;
    }

    private static boolean isDisallowedIpv4Bytes(byte[] raw, boolean allowLoopback) {
        int ip = ((raw[0] & 0xFF) << 24)
                | ((raw[1] & 0xFF) << 16)
                | ((raw[2] & 0xFF) << 8)
                | (raw[3] & 0xFF);
        if ((ip & IPV4_LOOPBACK_MASK) == IPV4_LOOPBACK_NETWORK) {
            return !allowLoopback;
        }
        for (int[] cidr : DISALLOWED_IPV4_CIDRS) {
            if ((ip & cidr[1]) == cidr[0]) {
                return true;
            }
        }
        return false;
    }

    private static boolean isDisallowedIpv6Bytes(byte[] raw, InetAddress address, boolean allowLoopback) {
        if (hasDisallowedIpv6Prefix(raw)) {
            return true;
        }
        byte[] compatV4 = extractIpv4Compatible(raw);
        if (compatV4 != null) {
            return isDisallowedIpv4Bytes(compatV4, false);
        }
        if (address.isLoopbackAddress()) {
            return !allowLoopback;
        }
        int first = raw[0] & 0xFF;
        boolean uniqueLocal = (first & 0xFE) == 0xFC;
        return uniqueLocal
                || address.isAnyLocalAddress()
                || address.isLinkLocalAddress()
                || address.isSiteLocalAddress()
                || address.isMulticastAddress()
                || (address instanceof Inet4Address);
    }

    private static boolean hasDisallowedIpv6Prefix(byte[] raw) {
        for (byte[] prefix : DISALLOWED_IPV6_PREFIXES) {
            if (matchesPrefix(raw, prefix)) {
                return true;
            }
        }
        return false;
    }

    private static boolean matchesPrefix(byte[] raw, byte[] prefix) {
        for (int i = 0; i < prefix.length; i++) {
            if (raw[i] != prefix[i]) {
                return false;
            }
        }
        return true;
    }

    private static byte @Nullable [] extractIpv4Compatible(byte[] raw) {
        for (int i = 0; i < 12; i++) {
            if (raw[i] != 0) {
                return null;
            }
        }
        boolean isZeroOrLoopback = raw[12] == 0 && raw[13] == 0 && raw[14] == 0 && (raw[15] == 0 || raw[15] == 1);
        if (isZeroOrLoopback) {
            return null;
        }
        return new byte[] {raw[12], raw[13], raw[14], raw[15]};
    }

    private static String normalizeSuffix(@Nullable String rawSuffix) {
        if (rawSuffix == null) {
            return "";
        }
        String normalized = rawSuffix.trim().toLowerCase(Locale.ROOT);
        while (normalized.startsWith(".")) {
            normalized = normalized.substring(1);
        }
        while (normalized.endsWith(".")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        return normalized;
    }
}
