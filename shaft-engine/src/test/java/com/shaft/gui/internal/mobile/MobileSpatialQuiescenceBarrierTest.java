package com.shaft.gui.internal.mobile;

import org.testng.Assert;
import org.testng.annotations.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

public class MobileSpatialQuiescenceBarrierTest {
    @Test
    public void settlesOnTwoIdenticalHashesUnder500MsAndResolvesSpatialRelations() {
        List<String> frames = List.of("<frame id='1'/>", "<frame id='2'/>", "<frame id='2'/>");
        AtomicInteger idx = new AtomicInteger(0);
        MobileSpatialQuiescenceBarrier.SettleResult res = MobileSpatialQuiescenceBarrier.awaitQuiescence(
                () -> frames.get(Math.min(idx.getAndIncrement(), frames.size() - 1)), 500, 10);
        Assert.assertTrue(res.settled());
        Assert.assertEquals(res.polls(), 3);
        Assert.assertTrue(res.elapsedMs() < 500L);

        MobileSpatialQuiescenceBarrier.Bounds anchor = new MobileSpatialQuiescenceBarrier.Bounds("center", 100, 100, 40, 40);
        List<MobileSpatialQuiescenceBarrier.Bounds> peers = List.of(
                new MobileSpatialQuiescenceBarrier.Bounds("top", 100, 20, 40, 40),
                new MobileSpatialQuiescenceBarrier.Bounds("bottom", 100, 180, 40, 40),
                new MobileSpatialQuiescenceBarrier.Bounds("left", 20, 100, 40, 40),
                new MobileSpatialQuiescenceBarrier.Bounds("right", 180, 100, 40, 40));
        Assert.assertEquals(MobileSpatialQuiescenceBarrier.above(anchor, peers).orElseThrow().id(), "top");
        Assert.assertEquals(MobileSpatialQuiescenceBarrier.below(anchor, peers).orElseThrow().id(), "bottom");
        Assert.assertEquals(MobileSpatialQuiescenceBarrier.leftOf(anchor, peers).orElseThrow().id(), "left");
        Assert.assertEquals(MobileSpatialQuiescenceBarrier.rightOf(anchor, peers).orElseThrow().id(), "right");
        Assert.assertTrue(MobileSpatialQuiescenceBarrier.near(anchor, peers, 90.0).isPresent());
        Assert.assertTrue(MobileSpatialQuiescenceBarrier.near(anchor, peers, 10.0).isEmpty());

        AtomicInteger changing = new AtomicInteger(0);
        MobileSpatialQuiescenceBarrier.SettleResult timeout = MobileSpatialQuiescenceBarrier.awaitQuiescence(
                () -> "frame-" + changing.getAndIncrement(), 25, 5);
        Assert.assertFalse(timeout.settled());
        Assert.assertTrue(timeout.polls() >= 1);
        Assert.assertTrue(MobileSpatialQuiescenceBarrier.awaitQuiescence(() -> null, 50, 0).settled());
        Assert.assertTrue(MobileSpatialQuiescenceBarrier.above(anchor, List.of(anchor)).isEmpty());
        Assert.assertTrue(MobileSpatialQuiescenceBarrier.below(anchor, List.of(anchor)).isEmpty());
        Assert.assertTrue(MobileSpatialQuiescenceBarrier.leftOf(anchor, List.of(anchor)).isEmpty());
        Assert.assertTrue(MobileSpatialQuiescenceBarrier.rightOf(anchor, List.of(anchor)).isEmpty());
    }
}
