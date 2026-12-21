package com.shaft.doctor;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

class DoctorTimeoutEnvelopeTest {
    @Test
    void passFailAndTimeoutStatusesAreStructured() {
        assertEquals("PASS", DoctorTimeoutEnvelope.run("ok", Duration.ofSeconds(2), () -> true).get("status"));
        assertEquals("FAIL", DoctorTimeoutEnvelope.run("bad", Duration.ofSeconds(2), () -> false).get("status"));
        Map<String, Object> timeout = DoctorTimeoutEnvelope.run("slow", Duration.ofMillis(50), () -> {
            Thread.sleep(500);
            return true;
        });
        assertEquals("TIMEOUT_INCOMPLETE", timeout.get("status"));
        assertEquals(120_000L, DoctorTimeoutEnvelope.DEFAULT_TIMEOUT.toMillis());
    }
}
