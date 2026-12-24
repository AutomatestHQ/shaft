package com.shaft.mcp;

import org.jspecify.annotations.Nullable;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.security.AlgorithmParameters;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.ECParameterSpec;
import java.security.spec.ECPoint;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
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
    private static final JsonMapper MAPPER = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .build();
    private static final Pattern VALID_JTI = Pattern.compile("^[A-Za-z0-9_-]{22,128}$");
    private static final Pattern CANONICAL_B64U = Pattern.compile("^[A-Za-z0-9_-]+$");
    private static final long MAX_ALLOWED_SKEW_SECONDS = 300L;
    private static final int MAX_REPLAY_ENTRIES_GLOBAL = 50_000;
    private static final int MAX_REPLAY_ENTRIES_PER_KEY = 1_000;
    private static final @Nullable ECParameterSpec P256_SPEC = loadP256Spec();

    private final Object replayLock = new Object();
    private final Map<String, Map<String, Long>> seenByKey = new ConcurrentHashMap<>();
    private final long maxSkewSeconds;

    /** Creates a DPoP verifier with a bounded clock-skew / replay TTL window ({@code 5..300s}). */
    public McpHttpDpopVerifier(long maxSkewSeconds) {
        this.maxSkewSeconds = Math.min(MAX_ALLOWED_SKEW_SECONDS, Math.max(5L, maxSkewSeconds));
    }

    private static @Nullable ECParameterSpec loadP256Spec() {
        try {
            AlgorithmParameters params = AlgorithmParameters.getInstance("EC");
            params.init(new ECGenParameterSpec("secp256r1"));
            return params.getParameterSpec(ECParameterSpec.class);
        } catch (GeneralSecurityException ex) {
            return null;
        }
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
        if (!(ecPublicKey instanceof ECPublicKey ecKey) || !isP256Key(ecKey)
                || !hasValidProofInputs(compactJwt, expectedHtm, expectedHtu, expectedAth)) {
            return false;
        }
        String[] parts = compactJwt.split("\\.", -1);
        if (parts.length != 3) {
            return false;
        }
        try {
            JsonNode header = MAPPER.readTree(decodeCanonicalUrl(parts[0]));
            JsonNode payload = MAPPER.readTree(decodeCanonicalUrl(parts[1]));
            long now = Instant.now().getEpochSecond();
            if (!validHeader(header, ecKey) || !validClaims(payload, expectedHtm, expectedHtu, expectedAth, now)) {
                return false;
            }
            if (!verifyEs256(ecKey, parts[0] + "." + parts[1], parts[2])) {
                return false;
            }
            return recordJti(keyThumbprint(ecKey), payload.path("jti").asText(""),
                    payload.path("iat").asLong(Long.MIN_VALUE), now);
        } catch (GeneralSecurityException | tools.jackson.core.JacksonException | IllegalArgumentException ex) {
            return false;
        }
    }

    private static boolean hasValidProofInputs(
            @Nullable String compactJwt,
            @Nullable String expectedHtm,
            @Nullable String expectedHtu,
            @Nullable String expectedAth) {
        return compactJwt != null
                && expectedHtm != null && !expectedHtm.isBlank()
                && expectedHtu != null && !expectedHtu.isBlank()
                && (expectedAth == null || !expectedAth.isBlank());
    }

    private static boolean isP256Key(ECPublicKey key) {
        if (P256_SPEC == null || key.getParams() == null) {
            return false;
        }
        ECParameterSpec actual = key.getParams();
        return P256_SPEC.getCurve().equals(actual.getCurve())
                && P256_SPEC.getGenerator().equals(actual.getGenerator())
                && P256_SPEC.getOrder().equals(actual.getOrder())
                && P256_SPEC.getCofactor() == actual.getCofactor();
    }

    private static boolean validHeader(JsonNode header, ECPublicKey ecKey) {
        if (header == null || !header.isObject() || header.has("crit") || !header.has("jwk")) {
            return false;
        }
        JsonNode typ = header.path("typ");
        JsonNode alg = header.path("alg");
        boolean basic = typ.isString() && "dpop+jwt".equals(typ.asText(""))
                && alg.isString() && "ES256".equals(alg.asText(""));
        return basic && jwkMatchesP256Key(header.path("jwk"), ecKey);
    }

    private boolean validClaims(
            JsonNode payload, String expectedHtm, String expectedHtu, @Nullable String expectedAth, long now) {
        if (payload == null || !payload.isObject()) {
            return false;
        }
        JsonNode jtiNode = payload.path("jti");
        JsonNode iatNode = payload.path("iat");
        JsonNode htmNode = payload.path("htm");
        JsonNode htuNode = payload.path("htu");
        if (!jtiNode.isString() || !iatNode.isIntegralNumber() || !iatNode.canConvertToLong()
                || !htmNode.isString() || !htuNode.isString()) {
            return false;
        }
        String jti = jtiNode.asText("");
        long iat = iatNode.asLong();
        boolean timing = VALID_JTI.matcher(jti).matches() && iat >= now - maxSkewSeconds && iat <= now + maxSkewSeconds;
        boolean target = expectedHtm.equalsIgnoreCase(htmNode.asText(""))
                && expectedHtu.equals(htuNode.asText(""));
        return timing && target && validAth(payload, expectedAth);
    }

    private static boolean validAth(JsonNode payload, @Nullable String expectedAth) {
        if (expectedAth == null) {
            return true;
        }
        JsonNode athNode = payload.path("ath");
        return !expectedAth.isBlank() && athNode.isString() && expectedAth.equals(athNode.asText(""));
    }

    private static boolean verifyEs256(ECPublicKey ecKey, String signingInput, String sigB64)
            throws GeneralSecurityException {
        Signature verifier = Signature.getInstance("SHA256withECDSAinP1363Format");
        verifier.initVerify(ecKey);
        verifier.update(signingInput.getBytes(StandardCharsets.UTF_8));
        return verifier.verify(decodeCanonicalUrl(sigB64));
    }

    private boolean recordJti(String keyId, String jti, long iat, long now) {
        // Atomic eviction + quota check + insert prevents orphan buckets and cap overshoot.
        // Per-key quota isolates noisy clients; global cap is intentionally high (50k) as a memory bound.
        synchronized (replayLock) {
            evictExpired(now);
            Map<String, Long> existing = seenByKey.get(keyId);
            if (existing != null && existing.size() >= MAX_REPLAY_ENTRIES_PER_KEY) {
                return false;
            }
            if (totalReplayEntries() >= MAX_REPLAY_ENTRIES_GLOBAL) {
                return false;
            }
            Map<String, Long> bucket = existing != null ? existing : new ConcurrentHashMap<>();
            if (bucket.putIfAbsent(jti, iat + maxSkewSeconds) != null) {
                return false;
            }
            seenByKey.putIfAbsent(keyId, bucket);
            return true;
        }
    }

    private int totalReplayEntries() {
        int total = 0;
        for (Map<String, Long> bucket : seenByKey.values()) {
            total += bucket.size();
        }
        return total;
    }

    private void evictExpired(long now) {
        seenByKey.entrySet().removeIf(entry -> {
            entry.getValue().entrySet().removeIf(j -> j.getValue() < now);
            return entry.getValue().isEmpty();
        });
    }

    private static String keyThumbprint(ECPublicKey key) throws GeneralSecurityException {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        ECPoint w = key.getW();
        md.update(toFixed32(w.getAffineX().toByteArray()));
        md.update(toFixed32(w.getAffineY().toByteArray()));
        return HexFormat.of().formatHex(md.digest());
    }

    private static boolean jwkMatchesP256Key(JsonNode jwk, ECPublicKey key) {
        if (jwk == null || !jwk.isObject() || jwk.has("d")
                || !jwk.path("kty").isString() || !jwk.path("crv").isString()
                || !jwk.path("x").isString() || !jwk.path("y").isString()) {
            return false;
        }
        if (!"EC".equals(jwk.path("kty").asText("")) || !"P-256".equals(jwk.path("crv").asText(""))) {
            return false;
        }
        try {
            byte[] jwkX = decodeCanonicalUrl(jwk.path("x").asText(""));
            byte[] jwkY = decodeCanonicalUrl(jwk.path("y").asText(""));
            ECPoint w = key.getW();
            byte[] keyX = toFixed32(w.getAffineX().toByteArray());
            byte[] keyY = toFixed32(w.getAffineY().toByteArray());
            return MessageDigest.isEqual(jwkX, keyX) && MessageDigest.isEqual(jwkY, keyY);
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

    private static byte[] decodeCanonicalUrl(String b64) {
        if (b64 == null || b64.isEmpty() || !CANONICAL_B64U.matcher(b64).matches()) {
            throw new IllegalArgumentException("Non-canonical base64url token");
        }
        byte[] decoded = Base64.getUrlDecoder().decode(b64);
        String roundTrip = Base64.getUrlEncoder().withoutPadding().encodeToString(decoded);
        if (!b64.equals(roundTrip)) {
            throw new IllegalArgumentException("Non-canonical base64url padding bits");
        }
        return decoded;
    }
}
