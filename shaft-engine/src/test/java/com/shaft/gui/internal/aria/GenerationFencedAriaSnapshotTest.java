package com.shaft.gui.internal.aria;

import org.testng.Assert;
import org.testng.annotations.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

public class GenerationFencedAriaSnapshotTest {
    @Test
    public void fencesStaleRefsAndPreservesPortalNestingWithBoundedSpill() throws Exception {
        Path spillDir = Files.createTempDirectory("shaft-aria-spill");
        GenerationFencedAriaSnapshot mgr = new GenerationFencedAriaSnapshot(512, spillDir);

        GenerationFencedAriaSnapshot.SnapshotEnvelope gen1 = mgr.publish(List.of(
                new GenerationFencedAriaSnapshot.FrameFragment("root", "- button \"Open\" [ref=e1]\n", List.of("e1")),
                new GenerationFencedAriaSnapshot.FrameFragment("root/iframe[0]/portal[0]",
                        "- textbox \"Email\" [ref=e2]\n", List.of("e2"))));
        Assert.assertEquals(gen1.generation(), 1L);
        Assert.assertFalse(gen1.spilled());
        Assert.assertEquals(mgr.requireCurrentRef("gen=1:e2"), "root/iframe[0]/portal[0]");

        String hugeYaml = "- listitem \"Row\"\n".repeat(120);
        GenerationFencedAriaSnapshot.SnapshotEnvelope gen2 = mgr.publish(List.of(
                new GenerationFencedAriaSnapshot.FrameFragment("root", hugeYaml, List.of("e9"))));
        Assert.assertEquals(gen2.generation(), 2L);
        Assert.assertTrue(gen2.spilled());
        Assert.assertTrue(gen2.inlineYaml().length() <= 512);
        Assert.assertNotNull(gen2.spillPath());
        Assert.assertTrue(Files.isRegularFile(gen2.spillPath()));
        Assert.assertEquals(mgr.requireCurrentRef("gen=2:e9"), "root");

        Assert.expectThrows(IllegalStateException.class, () -> mgr.requireCurrentRef("gen=1:e1"));
        Assert.expectThrows(IllegalStateException.class, () -> mgr.requireCurrentRef("gen=2:missing"));
    }
}
