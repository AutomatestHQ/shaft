package com.shaft.mcp;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECPoint;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * Optional JDK-stdlib RFC 9449 DPoP verifier ({@code SHA256withECDSAinP1363Format}) binding
 * signature verification directly to signed JWS header/payload claims ({@code typ=dpop+jwt},
 * {@code alg=ES256}, P-256 {@code jwk}, {@code jti}, {@code htm}, {@code htu}, {@code iat}, optional
 * {@code ath}), recording {@code jti} only after signature validation succeeds, and defaulting to
 * deny-all when no remote HTTP toolset allowlist is configured (#8565).
 */
public final class McpHttpDpopVerifier {
    private static final SecureRandom RNG = new SecureRandom();
    private static final JsonMapper MAPPER = JsonMapper.builder().build();
    private static final Pattern VALID_JTI = Pattern.compile("^[A-Za-z0-9_-]{22,128}$");
    private static final int MAX_REPLAY_ENTRIES = 10_000;

    private final Map<String, Long> seenJtis = new ConcurrentHashMap<>();
    private final long maxSkewSeconds;

    /** Creates a DPoP verifier with a bounded clock-skew / replay TTL window. */
    public McpHttpDpopVerifier(long maxSkewSeconds) {
        this.maxSkewSeconds = Math.max(5L, maxSkewSeconds);
    }

    /** Generates a 128-bit CSPRNG {@code jti} (never derived from auth codes or static hashes). */
    public static String generateJti() {
        byte[] nonce = new byte[16];
        RNG.nextBytes(nonce);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(nonce);
    }

    /**
     * Fails closed (default-deny) unless {@code toolset} is explicitly present in {@code explicitAllowlist}.
     */
    public static boolean isRemoteToolsetAllowed(String toolset, Set<String> explicitAllowlist) {
        if (toolset == null || toolset.isBlank() || explicitAllowlist == null || explicitAllowlist.isEmpty()) {
            return false;
        }
        return explicitAllowlist.contains(toolset);
    }

    /**
     * Verifies a compact RFC 9449 DPoP proof ({@code headerB64.payloadB64.sigB64}), binding the
     * ES256 P-256 signature directly to signed JWT header and payload claims before recording
     * {@code jti} in the bounded replay cache.
     */
    public boolean verifyCompactProof(
            PublicKey ecPublicKey,
            String compactJwt,
            String expectedHtm,
            String expectedHtu,
            String expectedAth) {
        if (!(ecPublicKey instanceof ECPublicKey ecKey) || compactJwt == null
                || expectedHtm == null || expectedHtu == null) {
            return false;
        }
        String[] parts = compactJwt.split("\\.", -1);
        if (parts.length != 3) {
            return false;
        }
        String signingInput = parts[0] + "." + parts[1];
        try {
            JsonNode header = MAPPER.readTree(decodeUrl(parts[0]));
            JsonNode payload = MAPPER.readTree(decodeUrl(parts[1]));
            if (!"dpop+jwt".equals(header.path("typ").asText(""))
                    || !"ES256".equals(header.path("alg").asText(""))) {
                return false;
            }
            if (header.has("jwk") && !jwkMatchesP256Key(header.path("jwk"), ecKey)) {
                return false;
            }
            String jti = payload.path("jti").asText("");
            String htm = payload.path("htm").asText("");
            String htu = payload.path("htu").asText("");
            long iat = payload.path("iat").asLong(Long.MIN_VALUE);
            long now = Instant.now().getEpochSecond();
            if (!VALID_JTI.matcher(jti).matches()
                    || iat < now - maxSkewSeconds || iat > now + maxSkewSeconds
                    || !expectedHtm.equalsIgnoreCase(htm)
                    || !expectedHtu.equals(htu)) {
                return false;
            }
            if (expectedAth != null && !expectedAth.isBlank()
                    && !expectedAth.equals(payload.path("ath").asText(""))) {
                return false;
            }
            Signature verifier = Signature.getInstance("SHA256withECDSAinP1363Format");
            verifier.initVerify(ecKey);
            verifier.update(signingInput.getBytes(StandardCharsets.UTF_8));
            if (!verifier.verify(decodeUrl(parts[2]))) {
                return false;
            }
            evictExpired(now);
            if (seenJtis.size() >= MAX_REPLAY_ENTRIES) {
                return false;
            }
            long expiresAt = iat + maxSkewSeconds;
            return seenJtis.putIfAbsent(jti, expiresAt) == null;
        } catch (GeneralSecurityException | tools.jackson.core.JacksonException | IllegalArgumentException ex) {
            return false;
        }
    }

    private void evictExpired(long now) {
        seenJtis.entrySet().removeIf(e -> e.getValue() < now);
    }

    private static boolean jwkMatchesP256Key(JsonNode jwk, ECPublicKey key) {
        if (!"EC".equals(jwk.path("kty").asText("")) || !"P-256".equals(jwk.path("crv").asText(""))) {
            return false;
        }
        try {
            byte[] jwkX = decodeUrl(jwk.path("x").asText(""));
            byte[] jwkY = decodeUrl(jwk.path("y").asText(""));
            ECPoint w = key.getW();
            byte[] keyX = toFixed32(w.getAffineX().toByteArray());
            byte[] keyY = toFixed32(w.getAffineY().toByteArray());
            return java.security.MessageDigest.isEqual(jwkX, keyX)
                    && java.security.MessageDigest.isEqual(jwkY, keyY);
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

    private static byte[] toFixed32(byte[] raw) {
        byte[] out = new byte[32];
        int srcPos = Math.max(0, raw.length - 32);
        int len = Math.min(raw.length, 32);
        System.arraycopy(raw, srcPos, out, 32 - len, len);
        return out;
    }

    private static byte[] decodeUrl(String b64) {
        return Base64.getUrlDecoder().decode(b64);
    }
}
