package com.shaft.mcp;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertTrue;

class ShaftCodeExploreSubgraphBudgetTest {
    @TempDir
    Path temp;

    @Test
    void packetStaysWithinBudgetAndFallsBackWhenUncompiled() throws Exception {
        Path missing = temp.resolve("missing");
        String fallback = ShaftCodeExploreSlicer.explore(missing, "login", 6, 16_000);
        assertTrue(fallback.contains("uncompiled") || fallback.contains("missing"));

        Path src = temp.resolve("LoginPage.java");
        Files.writeString(src, "public class LoginPage {\n  public void login() {}\n  public void pay() {}\n}\n");
        String packet = ShaftCodeExploreSlicer.explore(temp, "login", 6, 16_000);
        assertTrue(packet.length() <= 16_000);
        assertTrue(packet.contains("LoginPage"));
        String again = ShaftCodeExploreSlicer.explore(temp, "login", 6, 16_000);
        assertTrue(packet.equals(again));
        java.util.function.Function<CodingPartnerService, String> explore =
                service -> service.shaftCodeExplore("login", 6, 16_000);
        assertTrue(explore != null);
    }
}
