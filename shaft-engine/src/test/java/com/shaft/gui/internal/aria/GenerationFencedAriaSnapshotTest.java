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

    @Test
    public void coversDefaultsMalformedRefsAndSpillWithoutDirectory() throws Exception {
        Assert.expectThrows(IllegalArgumentException.class, () -> new GenerationFencedAriaSnapshot(100, null));
        GenerationFencedAriaSnapshot mgr = new GenerationFencedAriaSnapshot(256, null);
        Assert.assertEquals(mgr.currentGeneration(), 0L);

        GenerationFencedAriaSnapshot.FrameFragment normalized = new GenerationFencedAriaSnapshot.FrameFragment(" ", null, null);
        Assert.assertEquals(normalized.framePath(), "root");
        Assert.assertEquals(normalized.yaml(), "");
        Assert.assertTrue(normalized.refs().isEmpty());

        GenerationFencedAriaSnapshot.SnapshotEnvelope empty = mgr.publish(null);
        Assert.assertEquals(empty.generation(), 1L);
        Assert.assertFalse(empty.spilled());

        GenerationFencedAriaSnapshot.SnapshotEnvelope spilled = mgr.publish(List.of(
                new GenerationFencedAriaSnapshot.FrameFragment("root", "x".repeat(400), List.of(" ", "e5"))));
        Assert.assertTrue(spilled.spilled());
        Assert.assertNull(spilled.spillPath());
        Assert.assertTrue(spilled.inlineYaml().length() <= 256);
        Assert.assertEquals(mgr.requireCurrentRef("gen=2:e5"), "root");

        Assert.expectThrows(IllegalStateException.class, () -> mgr.requireCurrentRef(null));
        Assert.expectThrows(IllegalStateException.class, () -> mgr.requireCurrentRef("bad"));
        Assert.expectThrows(IllegalStateException.class, () -> mgr.requireCurrentRef("gen=:e1"));
        Assert.expectThrows(IllegalStateException.class, () -> mgr.requireCurrentRef("gen=abc:e1"));
        Assert.expectThrows(IllegalStateException.class, () -> mgr.requireCurrentRef("gen=2:"));
        Assert.expectThrows(IllegalStateException.class, () -> mgr.requireCurrentRef("g=2:e1"));
        GenerationFencedAriaSnapshot defaultMgr = new GenerationFencedAriaSnapshot();
        Assert.assertEquals(defaultMgr.currentGeneration(), 0L);
        Assert.assertFalse(mgr.publish(List.of(new GenerationFencedAriaSnapshot.FrameFragment(
                "root", "ok", List.of(" ", "")))).spilled());

        // Failed spill must not advance generation or mutate active refs.
        Path fileNotDir = Files.createTempFile("shaft-aria-not-dir", ".tmp");
        try {
            GenerationFencedAriaSnapshot failing = new GenerationFencedAriaSnapshot(256, fileNotDir);
            Assert.expectThrows(java.io.IOException.class, () -> failing.publish(List.of(
                    new GenerationFencedAriaSnapshot.FrameFragment("root", "y".repeat(400), List.of("e1")))));
            Assert.assertEquals(failing.currentGeneration(), 0L);
        } finally {
            Files.deleteIfExists(fileNotDir);
        }
    }
}
