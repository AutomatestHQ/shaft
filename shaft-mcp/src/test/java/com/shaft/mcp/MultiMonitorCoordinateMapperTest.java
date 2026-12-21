package com.shaft.mcp;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MultiMonitorCoordinateMapperTest {
    @Test
    void roundTripIsBijectiveWithinOnePixelOnNegativeOriginLayouts() {
        MultiMonitorCoordinateMapper mapper = new MultiMonitorCoordinateMapper(List.of(
                new MultiMonitorCoordinateMapper.Monitor("left", -1920, 0, 1920, 1080, 1.25),
                new MultiMonitorCoordinateMapper.Monitor("primary", 0, 0, 2560, 1440, 1.5)));
        int[] physical = mapper.toPhysical(0.0, 0.5);
        double[] normalized = mapper.toNormalized(physical[0], physical[1]);
        int[] again = mapper.toPhysical(normalized[0], normalized[1]);
        assertTrue(Math.abs(again[0] - physical[0]) <= 1);
        assertTrue(Math.abs(again[1] - physical[1]) <= 1);
        assertEquals(mapper.geometryDigest(), mapper.geometryDigest());
        assertEquals(-1920, mapper.toPhysical(0.0, 0.0)[0]);
    }
}
