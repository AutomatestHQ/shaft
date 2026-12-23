package com.shaft.api.internal;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;

/**
 * Bounded-byte HTTP stream reader ignoring forged {@code Content-Length} headers (CVE-2026-107294)
 * and redacting exception spans when sensitive content capture is disabled (CVE-2026-107291) (#8577).
 */
public final class BoundedStreamReader {
    private BoundedStreamReader() {
        throw new IllegalStateException("Utility class");
    }

    /** Reads up to {@code maxBytes} from {@code in}, throwing {@link IllegalStateException} at {@code maxBytes + 1}. */
    public static byte[] readBounded(InputStream in, int maxBytes) throws IOException {
        if (maxBytes <= 0) {
            throw new IllegalArgumentException("maxBytes must be > 0");
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream(Math.min(maxBytes, 8_192));
        byte[] buf = new byte[(int) Math.min((long) maxBytes + 1L, 8_192L)];
        long total = 0L;
        int n;
        while ((n = in.read(buf)) != -1) {
            total += n;
            if (total > maxBytes) {
                throw new IllegalStateException("HTTP response exceeded hard byte limit of " + maxBytes);
            }
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    /** Scrubs exception details when {@code includeSensitiveContent} is {@code false}. */
    public static String redactExceptionMessage(Throwable error, boolean includeSensitiveContent) {
        if (error == null) {
            return "";
        }
        if (!includeSensitiveContent) {
            return error.getClass().getSimpleName() + ": [REDACTED]";
        }
        String msg = error.getMessage();
        return error.getClass().getSimpleName() + (msg == null || msg.isBlank() ? "" : ": " + msg);
    }
}
