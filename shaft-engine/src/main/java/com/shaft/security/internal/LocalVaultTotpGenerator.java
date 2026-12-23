package com.shaft.security.internal;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.security.GeneralSecurityException;

/**
 * Pure-JDK RFC 6238 TOTP generator reading raw secrets strictly out-of-band in memory
 * (zero external vault server, zero prompt exposure) (#8583).
 */
public final class LocalVaultTotpGenerator {
    private LocalVaultTotpGenerator() {
        throw new IllegalStateException("Utility class");
    }

    /** Generates a zero-padded RFC 6238 TOTP code for {@code epochSeconds}. */
    public static String generate(byte[] secret, long epochSeconds, long stepSeconds, int digits, String algorithm) {
        if (secret == null || secret.length == 0) {
            throw new IllegalArgumentException("TOTP secret must not be empty.");
        }
        if (digits != 6 && digits != 8) {
            throw new IllegalArgumentException("TOTP digits must be 6 or 8.");
        }
        if (stepSeconds <= 0L) {
            throw new IllegalArgumentException("TOTP stepSeconds must be > 0.");
        }
        String macAlgo = (algorithm == null || algorithm.isBlank()) ? "HmacSHA1" : algorithm;
        if (!"HmacSHA1".equals(macAlgo) && !"HmacSHA256".equals(macAlgo) && !"HmacSHA512".equals(macAlgo)) {
            throw new IllegalArgumentException("Unsupported TOTP algorithm: " + macAlgo);
        }
        long counter = Math.floorDiv(epochSeconds, stepSeconds);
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
            int mod = digits == 8 ? 100_000_000 : 1_000_000;
            int otp = binary % mod;
            String format = "%0" + digits + "d";
            return String.format(java.util.Locale.ROOT, format, otp);
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("Unable to compute RFC 6238 TOTP.", ex);
        }
    }
}
