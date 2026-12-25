package com.shaft.tools.io.internal;

import org.testng.Assert;
import org.testng.annotations.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

public class StateDiffFixtureExporterUnitTest {

    @Test
    public void exportsDeterministicStateDiffAndRedactsSecretsSymmetricallyOnFailure() {
        StateDiffFixtureExporter.StepSnapshot step1 = new StateDiffFixtureExporter.StepSnapshot(
                "login",
                Set.of("user", "password"),
                Set.of("session_id", "auth_token"),
                Map.of("user", "alice", "password", "SuperSecret1!", "page", "/login"),
                Map.of("user", "alice", "password", "SuperSecret1!", "page", "/dashboard", "auth_token", "tok_live_999"),
                false,
                null);
        StateDiffFixtureExporter.StepSnapshot step2 = new StateDiffFixtureExporter.StepSnapshot(
                "checkout",
                Set.of("page", "api_key"),
                Set.of("order_status"),
                Map.of("page", "/dashboard", "api_key", "sk-live-secret-9999999", "note", "Bearer eyJhbGciOiJIUzI1NiJ9"),
                Map.of("order_status", "FAILED"),
                true,
                "Payment error with AIzaSyLeakedKey1234567890");

        Map<String, StateDiffFixtureExporter.StateChange> diff =
                StateDiffFixtureExporter.diffState(step1.beforeState(), step1.afterState());
        Assert.assertEquals(diff.get("page").kind(), StateDiffFixtureExporter.DiffKind.MODIFIED);
        Assert.assertEquals(diff.get("auth_token").kind(), StateDiffFixtureExporter.DiffKind.ADDED);
        Assert.assertEquals(diff.get("auth_token").after(), "[REDACTED]");

        String json = StateDiffFixtureExporter.exportTestCaseJson("CheckoutFlow", List.of(step1, step2));
        Assert.assertTrue(json.contains("\"schema\":\"shaft.replay-fixture/v1\""));
        Assert.assertTrue(json.contains("\"testName\":\"CheckoutFlow\""));
        Assert.assertTrue(json.contains("\"REMOVED\""));
        Assert.assertFalse(json.contains("SuperSecret1!"));
        Assert.assertFalse(json.contains("tok_live_999"));
        Assert.assertFalse(json.contains("sk-live-secret-9999999"));
        Assert.assertFalse(json.contains("eyJhbGciOiJIUzI1NiJ9"));
        Assert.assertFalse(json.contains("AIzaSyLeakedKey1234567890"));

        String again = StateDiffFixtureExporter.exportTestCaseJson("CheckoutFlow", List.of(step1, step2));
        Assert.assertEquals(json, again);

        String preview = StateDiffFixtureExporter.toMcpPreview(json, 60);
        Assert.assertEquals(preview.length(), 60);
        Assert.assertTrue(preview.endsWith("...[truncated]"));
        Assert.assertEquals(StateDiffFixtureExporter.toMcpPreview(null, 100), "");
        Assert.assertEquals(StateDiffFixtureExporter.toMcpPreview("abc", 0), "abc");
        Assert.assertEquals(StateDiffFixtureExporter.toMcpPreview("0123456789abcdef", 5), "01234");
    }

    @Test
    public void rejectsBlankIdentifiers() {
        IllegalArgumentException stepEx = Assert.expectThrows(IllegalArgumentException.class,
                () -> new StateDiffFixtureExporter.StepSnapshot(" ", null, null, null, null, false, null));
        Assert.assertTrue(stepEx.getMessage().contains("blank"));
        IllegalArgumentException testEx = Assert.expectThrows(IllegalArgumentException.class,
                () -> StateDiffFixtureExporter.exportTestCaseJson(" ", List.of()));
        Assert.assertTrue(testEx.getMessage().contains("blank"));
    }
}
