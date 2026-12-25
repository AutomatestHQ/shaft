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
        Files.writeString(src, """
                public class LoginPage {
                  private static final By LOGIN_BUTTON = By.id("login");
                  @BeforeEach void setup() {}
                  @Tool(name = "click") public void annotatedMethod() {}
                  public void login() {}
                  public void pay() {}
                }
                """);
        Files.writeString(temp.resolve("LoginFlowTest.java"),
                "class LoginFlowTest {\n  @" + "Test void verifiesLogin() { new LoginPage().login(); }\n}\n");
        Path gitDir = Files.createDirectories(temp.resolve(".git"));
        Files.writeString(gitDir.resolve("IgnoredLogin.java"), "public class IgnoredLogin { public void login() {} }\n");
        String packet = ShaftCodeExploreSlicer.explore(temp, "login", 6, 16_000);
        assertTrue(packet.length() <= 16_000);
        assertTrue(packet.contains("LoginPage"));
        assertTrue(packet.contains("[locator]"));
        assertTrue(packet.contains("[fixture]"));
        assertTrue(packet.contains("annotatedMethod()"), packet);
        assertTrue(packet.contains("public void login()"), packet);
        assertTrue(packet.contains("public void pay()"), packet);
        assertTrue(packet.contains("dependentTests: LoginFlowTest.java"));
        org.junit.jupiter.api.Assertions.assertFalse(packet.contains("IgnoredLogin"));
        String viaService = new CodingPartnerService(McpWorkspacePolicy.of(temp))
                .shaftCodeExplore("login", 6, 16_000);
        assertTrue(viaService.contains("LoginPage"));
        assertTrue(viaService.length() <= 16_000);
        String again = ShaftCodeExploreSlicer.explore(temp, "login", 6, 16_000);
        assertTrue(packet.equals(again));
        assertTrue(packet.contains("login"));

        Files.writeString(temp.resolve("notes.txt"), "login");
        Files.writeString(temp.resolve("Other.java"), "public class Other { public void pay() {} }\n");
        String blank = ShaftCodeExploreSlicer.explore(temp, " ", 1, 40);
        assertTrue(blank.length() <= 40);
        Path plain = Files.createDirectories(temp.resolve("plain"));
        Files.writeString(plain.resolve("Checkout.java"), "public class Checkout { public void pay() {} }\n");
        String missingQuery = ShaftCodeExploreSlicer.explore(plain, "no-such-symbol-xyz", 6, 16_000);
        assertTrue(missingQuery.contains("no matching"));
        assertTrue(ShaftCodeExploreSlicer.explore(null, "login", 0, 0).contains("missing"));
        assertTrue(ShaftCodeExploreSlicer.explore(temp, null, 6, 16_000).contains("LoginPage")
                || ShaftCodeExploreSlicer.explore(temp, null, 6, 16_000).contains("Other"));
    }

    @Test
    void whitespaceHeavySourceStaysLinearWithoutRedos() throws Exception {
        Path stressDir = Files.createDirectories(temp.resolve("stress"));
        Files.writeString(stressDir.resolve("SlowPage.java"),
                "   \n".repeat(25_000) + "public class SlowPage { public void login() {} }\n");
        long startNanos = System.nanoTime();
        String packet = ShaftCodeExploreSlicer.explore(stressDir, "login", 6, 16_000);
        long elapsedMs = (System.nanoTime() - startNanos) / 1_000_000L;
        assertTrue(packet.contains("public void login()"), packet);
        assertTrue(elapsedMs < 500L, "slicing whitespace-heavy file took too long: " + elapsedMs + "ms");
    }
}
