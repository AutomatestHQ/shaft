package com.shaft.security.internal;

import org.jspecify.annotations.Nullable;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.security.GeneralSecurityException;
import java.util.Locale;
import java.util.Set;

/**
 * Pure-JDK RFC 6238 TOTP generator reading raw secrets strictly out-of-band in memory
 * (zero external vault server, zero prompt exposure) (#8583).
 */
public final class LocalVaultTotpGenerator {
    private static final Set<String> SUPPORTED_ALGORITHMS = Set.of("HmacSHA1", "HmacSHA256", "HmacSHA512");

    private LocalVaultTotpGenerator() {
        throw new IllegalStateException("Utility class");
    }

    /** Generates a zero-padded RFC 6238 TOTP code for {@code epochSeconds}. */
    public static String generate(byte[] secret, long epochSeconds, long stepSeconds, int digits, @Nullable String algorithm) {
        validateInputs(secret, epochSeconds, stepSeconds, digits);
        String macAlgo = resolveAlgorithm(algorithm);
        long counter = Math.floorDiv(epochSeconds, stepSeconds);
        int otp = computeHotp(secret, counter, digits, macAlgo);
        return String.format(Locale.ROOT, "%0" + digits + "d", otp);
    }

    private static void validateInputs(byte[] secret, long epochSeconds, long stepSeconds, int digits) {
        if (secret == null || secret.length < 10) {
            throw new IllegalArgumentException("TOTP secret must be at least 10 bytes (80 bits).");
        }
        if (epochSeconds < 0L) {
            throw new IllegalArgumentException("TOTP epochSeconds must be >= 0.");
        }
        if (digits != 6 && digits != 8) {
            throw new IllegalArgumentException("TOTP digits must be 6 or 8.");
        }
        if (stepSeconds <= 0L) {
            throw new IllegalArgumentException("TOTP stepSeconds must be > 0.");
        }
    }

    private static String resolveAlgorithm(@Nullable String algorithm) {
        String macAlgo = (algorithm == null || algorithm.isBlank()) ? "HmacSHA1" : algorithm;
        if (!SUPPORTED_ALGORITHMS.contains(macAlgo)) {
            throw new IllegalArgumentException("Unsupported TOTP algorithm: " + macAlgo);
        }
        return macAlgo;
    }

    private static int computeHotp(byte[] secret, long counter, int digits, String macAlgo) {
        byte[] counterBytes = ByteBuffer.allocate(8).putLong(counter).array();
        try {
            Mac mac = Mac.getInstance(macAlgo);
            mac.init(new SecretKeySpec(secret, macAlgo));
            byte[] hash = mac.doFinal(counterBytes);
            int offset = hash[hash.length - 1] & 0x0F;
            int binary = ((hash[offset] & 0x7F) << 24)
                    | ((hash[offset + 1] & 0xFF) << 16)
                    | ((hash[offset + 2] & 0xFF) << 8)
                    | (hash[offset + 3] & 0xFF);
            return binary % (digits == 8 ? 100_000_000 : 1_000_000);
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("Unable to compute RFC 6238 TOTP.", ex);
        }
    }
}
