package com.shaft.validation.media;

import org.testng.Assert;
import org.testng.annotations.Test;

import java.awt.image.BufferedImage;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

public class VideoStutterAndShuffledDeterminismAssertionsTest {
    private static final AtomicInteger SEEK_PASS = new AtomicInteger();
    @Test
    public void ptsStutterAndShuffledSeekAreDeterministic() {
        Assert.assertTrue(VideoMediaAssertions.ptsMonotonic(new double[] {0.000, 0.033, 0.066}, 30.0));
        Assert.assertFalse(VideoMediaAssertions.ptsMonotonic(new double[] {0.000, 0.033, 0.020}, 30.0));

        List<BufferedImage> motion = VideoMediaAssertions.solidSequence(new int[] {10, 40, 70, 100, 130});
        Assert.assertFalse(VideoMediaAssertions.hasStutterSpike(motion));

        List<BufferedImage> stutter = VideoMediaAssertions.solidSequence(new int[] {10, 40, 40, 40, 180, 200});
        Assert.assertTrue(VideoMediaAssertions.hasStutterSpike(stutter));

        Assert.assertTrue(VideoMediaAssertions.shuffledSeekDeterministic(motion, 7L));
        SEEK_PASS.set(0);
        Assert.assertFalse(VideoMediaAssertions.shuffledSeekDeterministic(motion.size(), index -> {
            int seen = SEEK_PASS.getAndIncrement();
            if (seen >= motion.size() && index == 1) {
                return VideoMediaAssertions.solidSequence(new int[] {1}).getFirst();
            }
            return motion.get(index);
        }, 7L));
        Assert.assertTrue(VideoMediaAssertions.shuffledSeekDeterministic(motion.size(), motion::get, 7L));
        BufferedImage card = VideoMediaAssertions.timelineView(stutter, 4);
        Assert.assertTrue(card.getWidth() <= 1568);
        Assert.assertFalse(VideoMediaAssertions.ptsMonotonic(new double[] {0.0}, 30.0));
        Assert.assertFalse(VideoMediaAssertions.ptsMonotonic(new double[] {0.0, 0.033}, 0));
        Assert.assertFalse(VideoMediaAssertions.hasStutterSpike(VideoMediaAssertions.solidSequence(new int[] {1, 2})));
    }
}
