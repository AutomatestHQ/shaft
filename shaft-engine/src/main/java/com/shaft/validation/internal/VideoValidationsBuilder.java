package com.shaft.validation.internal;

import com.shaft.validation.ValidationEnums;
import com.shaft.validation.media.VideoAssertion;
import com.shaft.validation.media.VideoFrameDecoder;
import com.shaft.validation.media.VideoMediaAssertions;

import java.awt.image.BufferedImage;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;

/**
 * Fluent video assertions over decoded frames and presentation timestamps.
 */
public final class VideoValidationsBuilder {
    private final ValidationEnums.ValidationCategory validationCategory;
    private final Path source;

    VideoValidationsBuilder(ValidationEnums.ValidationCategory validationCategory, Path source) {
        this.validationCategory = Objects.requireNonNull(validationCategory, "validationCategory");
        this.source = Objects.requireNonNull(source, "source");
    }

    /**
     * Asserts that presentation timestamps increase at the declared frame cadence.
     *
     * @param fps declared frames per second
     * @return video assertion terminal
     */
    public VideoAssertion ptsAreMonotonic(double fps) {
        boolean ok = VideoMediaAssertions.ptsMonotonic(VideoFrameDecoder.readPtsSeconds(source), fps);
        return new VideoAssertion(validationCategory, ok, "Video PTS values are not monotonic at " + fps + " fps.",
                source, 0);
    }

    /**
     * Asserts that decoded frames do not contain a held-frame stutter spike.
     *
     * @return video assertion terminal
     */
    public VideoAssertion hasNoStutterSpike() {
        List<BufferedImage> frames = VideoFrameDecoder.decodeFrames(source);
        boolean ok = frames.size() >= 4 && !VideoMediaAssertions.hasStutterSpike(frames);
        int failIndex = Math.max(0, frames.size() - 1);
        return new VideoAssertion(validationCategory, ok, "Video frames contain a stutter spike or fewer than 4 frames.",
                source, failIndex);
    }

    /**
     * Asserts that forward and shuffled seeks decode identical frames.
     *
     * @param seed shuffle seed
     * @return video assertion terminal
     */
    public VideoAssertion shuffledSeekIsDeterministic(long seed) {
        List<BufferedImage> frames = VideoFrameDecoder.decodeFrames(source);
        boolean ok = !frames.isEmpty() && VideoMediaAssertions.shuffledSeekDeterministic(frames, seed);
        int failIndex = Math.max(0, frames.size() / 2);
        return new VideoAssertion(validationCategory, ok, "Shuffled video seeks were not deterministic.",
                source, failIndex);
    }

    /**
     * Builds a compact timeline failure card for the decoded frames.
     *
     * @param failIndex failing frame index
     * @return timeline card
     */
    public BufferedImage timelineCard(int failIndex) {
        return VideoMediaAssertions.timelineView(VideoFrameDecoder.decodeFrames(source), failIndex);
    }
}
