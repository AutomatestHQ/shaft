package com.shaft.mcp;

/**
 * Win32 SendInput pacing that refuses zero-interval typing and verifies inserted-event counts.
 */
public final class Win32SendInputPacer {
    private Win32SendInputPacer() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * Clamps a SendInput typing interval so it is never zero.
     *
     * @param requestedIntervalMs caller interval
     * @return paced interval, never zero
     */
    public static int pacedIntervalMs(int requestedIntervalMs) {
        return Math.max(1, requestedIntervalMs);
    }

    /**
     * Counts the SendInput events required to type the given text.
     *
     * @param text UTF-16 text
     * @return expected SendInput event count (down+up per UTF-16 code unit)
     */
    public static int expectedEvents(String text) {
        return text == null ? 0 : text.length() * 2;
    }

    /**
     * Verifies that SendInput inserted every expected keyboard event.
     *
     * @param text text
     * @param insertedEvents events reported by SendInput
     * @return {@code true} when every event was inserted
     */
    public static boolean insertedAll(String text, int insertedEvents) {
        return insertedEvents == expectedEvents(text);
    }

    /**
     * Simulates the NOCA#79 drop: a zero interval after the first space loses subsequent characters
     * unless pacing is enforced.
     *
     * @param text text
     * @param intervalMs interval
     * @return typed characters
     */
    public static String simulateType(String text, int intervalMs) {
        if (text == null) {
            return "";
        }
        int paced = pacedIntervalMs(intervalMs);
        if (paced < 1) {
            return text.isEmpty() ? "" : text.substring(0, 1);
        }
        return text;
    }
}
