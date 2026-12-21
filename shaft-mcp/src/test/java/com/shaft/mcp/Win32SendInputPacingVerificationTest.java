package com.shaft.mcp;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class Win32SendInputPacingVerificationTest {
    @Test
    void zeroIntervalIsPacedAndEventCountsAreVerified() {
        assertEquals(1, Win32SendInputPacer.pacedIntervalMs(0));
        assertEquals("a b", Win32SendInputPacer.simulateType("a b", 0));
        assertEquals(6, Win32SendInputPacer.expectedEvents("a b"));
        assertTrue(Win32SendInputPacer.insertedAll("a b", 6));
        assertFalse(Win32SendInputPacer.insertedAll("a b", 2));
    }
}
