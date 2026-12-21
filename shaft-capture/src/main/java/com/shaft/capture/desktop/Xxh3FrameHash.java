package com.shaft.capture.desktop;

/**
 * Pure-Java XXH3-inspired 64-bit frame hash used for unchanged-frame short-circuit.
 * The mixer follows the public XXH3 64-bit avalanche constants without copying third-party sources.
 */
public final class Xxh3FrameHash {
    private static final long PRIME64_1 = 0x9E3779B185EBCA87L;
    private static final long PRIME64_2 = 0xC2B2AE3D27D4EB4FL;
    private static final long PRIME64_3 = 0x165667B19E3779F9L;
    private static final long PRIME64_4 = 0x85EBCA77C2B2AE63L;
    private static final long PRIME64_5 = 0x27D4EB2F165667C5L;

    private Xxh3FrameHash() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * Hashes frame bytes with the XXH3-inspired 64-bit mixer.
     *
     * @param bytes frame bytes
     * @return 64-bit hash
     */
    public static long hash64(byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            return avalanche(PRIME64_5);
        }
        long acc = PRIME64_5 + bytes.length;
        int i = 0;
        while (i + 8 <= bytes.length) {
            long k = readLong(bytes, i);
            acc ^= Long.rotateLeft(k * PRIME64_2, 31) * PRIME64_1;
            acc = Long.rotateLeft(acc, 27) * PRIME64_1 + PRIME64_4;
            i += 8;
        }
        while (i < bytes.length) {
            acc ^= (bytes[i] & 0xFFL) * PRIME64_5;
            acc = Long.rotateLeft(acc, 11) * PRIME64_1;
            i++;
        }
        return avalanche(acc);
    }

    private static long avalanche(long hash) {
        hash ^= hash >>> 33;
        hash *= PRIME64_2;
        hash ^= hash >>> 29;
        hash *= PRIME64_3;
        hash ^= hash >>> 32;
        return hash;
    }

    private static long readLong(byte[] bytes, int offset) {
        return (bytes[offset] & 0xFFL)
                | ((bytes[offset + 1] & 0xFFL) << 8)
                | ((bytes[offset + 2] & 0xFFL) << 16)
                | ((bytes[offset + 3] & 0xFFL) << 24)
                | ((bytes[offset + 4] & 0xFFL) << 32)
                | ((bytes[offset + 5] & 0xFFL) << 40)
                | ((bytes[offset + 6] & 0xFFL) << 48)
                | ((bytes[offset + 7] & 0xFFL) << 56);
    }
}
