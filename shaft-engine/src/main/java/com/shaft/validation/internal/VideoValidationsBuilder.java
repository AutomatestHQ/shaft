package com.shaft.validation.internal;

import com.shaft.validation.ValidationEnums;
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
     * @return validation executor
     */
    public ValidationsExecutor ptsAreMonotonic(double fps) {
        boolean ok = VideoMediaAssertions.ptsMonotonic(VideoFrameDecoder.readPtsSeconds(source), fps);
        return new ValidationsBuilder(validationCategory).object(ok).isEqualTo(true);
    }

    /**
     * Asserts that decoded frames do not contain a held-frame stutter spike.
     *
     * @return validation executor
     */
    public ValidationsExecutor hasNoStutterSpike() {
        List<BufferedImage> frames = VideoFrameDecoder.decodeFrames(source);
        boolean ok = frames.size() >= 4 && !VideoMediaAssertions.hasStutterSpike(frames);
        return new ValidationsBuilder(validationCategory).object(ok).isEqualTo(true);
    }

    /**
     * Asserts that forward and shuffled seeks decode identical frames.
     *
     * @param seed shuffle seed
     * @return validation executor
     */
    public ValidationsExecutor shuffledSeekIsDeterministic(long seed) {
        List<BufferedImage> frames = VideoFrameDecoder.decodeFrames(source);
        boolean ok = !frames.isEmpty() && VideoMediaAssertions.shuffledSeekDeterministic(frames, seed);
        return new ValidationsBuilder(validationCategory).object(ok).isEqualTo(true);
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
