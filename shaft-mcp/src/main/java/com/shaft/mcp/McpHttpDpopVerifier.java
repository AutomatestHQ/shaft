package com.shaft.mcp;

import org.jspecify.annotations.Nullable;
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
            @Nullable String expectedAth) {
        if (!(ecPublicKey instanceof ECPublicKey ecKey) || compactJwt == null
                || expectedHtm == null || expectedHtu == null) {
            return false;
        }
        String[] parts = compactJwt.split("\\.", -1);
        if (parts.length != 3) {
            return false;
        }
        try {
            JsonNode header = MAPPER.readTree(decodeUrl(parts[0]));
            JsonNode payload = MAPPER.readTree(decodeUrl(parts[1]));
            long now = Instant.now().getEpochSecond();
            if (!validHeader(header, ecKey) || !validClaims(payload, expectedHtm, expectedHtu, expectedAth, now)) {
                return false;
            }
            if (!verifyEs256(ecKey, parts[0] + "." + parts[1], parts[2])) {
                return false;
            }
            return recordJti(payload.path("jti").asText(""), payload.path("iat").asLong(Long.MIN_VALUE), now);
        } catch (GeneralSecurityException | tools.jackson.core.JacksonException | IllegalArgumentException ex) {
            return false;
        }
    }

    private static boolean validHeader(JsonNode header, ECPublicKey ecKey) {
        boolean basic = "dpop+jwt".equals(header.path("typ").asText(""))
                && "ES256".equals(header.path("alg").asText(""));
        return basic && (!header.has("jwk") || jwkMatchesP256Key(header.path("jwk"), ecKey));
    }

    private boolean validClaims(
            JsonNode payload, String expectedHtm, String expectedHtu, @Nullable String expectedAth, long now) {
        String jti = payload.path("jti").asText("");
        long iat = payload.path("iat").asLong(Long.MIN_VALUE);
        boolean timing = VALID_JTI.matcher(jti).matches() && iat >= now - maxSkewSeconds && iat <= now + maxSkewSeconds;
        boolean target = expectedHtm.equalsIgnoreCase(payload.path("htm").asText(""))
                && expectedHtu.equals(payload.path("htu").asText(""));
        boolean athOk = expectedAth == null || expectedAth.isBlank()
                || expectedAth.equals(payload.path("ath").asText(""));
        return timing && target && athOk;
    }

    private static boolean verifyEs256(ECPublicKey ecKey, String signingInput, String sigB64)
            throws GeneralSecurityException {
        Signature verifier = Signature.getInstance("SHA256withECDSAinP1363Format");
        verifier.initVerify(ecKey);
        verifier.update(signingInput.getBytes(StandardCharsets.UTF_8));
        return verifier.verify(decodeUrl(sigB64));
    }

    private boolean recordJti(String jti, long iat, long now) {
        evictExpired(now);
        if (seenJtis.size() >= MAX_REPLAY_ENTRIES) {
            return false;
        }
        return seenJtis.putIfAbsent(jti, iat + maxSkewSeconds) == null;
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
