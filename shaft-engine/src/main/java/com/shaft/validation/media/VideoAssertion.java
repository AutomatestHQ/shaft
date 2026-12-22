package com.shaft.validation.media;

import com.shaft.tools.io.internal.AllureAttachments;
import com.shaft.validation.ValidationEnums;

import javax.annotation.Nullable;
import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.file.Path;
import java.util.List;

/**
 * Terminal result of one fluent video assertion.
 *
 * <p>This type stays outside the SHAFT validations builder cycle so video checks
 * can run without importing {@code ValidationsBuilder}.</p>
 */
public final class VideoAssertion {
    private final ValidationEnums.ValidationCategory validationCategory;
    private final boolean passed;
    private final String message;
    @Nullable
    private final Path source;
    private final int failIndex;

    /**
     * Creates one video assertion terminal.
     *
     * @param validationCategory hard assert or soft verify
     * @param passed whether the media check passed
     * @param message failure text
     */
    public VideoAssertion(ValidationEnums.ValidationCategory validationCategory, boolean passed, String message) {
        this(validationCategory, passed, message, null, 0);
    }

    /**
     * Creates one video assertion terminal that can attach a timeline card on failure.
     *
     * @param validationCategory hard assert or soft verify
     * @param passed whether the media check passed
     * @param message failure text
     * @param source media path used to build the failure card, or {@code null}
     * @param failIndex failing frame index for the timeline card
     */
    public VideoAssertion(ValidationEnums.ValidationCategory validationCategory, boolean passed, String message,
                          @Nullable Path source, int failIndex) {
        this.validationCategory = validationCategory;
        this.passed = passed;
        this.message = message;
        this.source = source;
        this.failIndex = failIndex;
    }

    /**
     * Runs the assertion. Hard asserts fail the test immediately. Soft verifies
     * throw the same error so a failed media check is never silent.
     *
     * @throws AssertionError when the media check failed
     */
    public void perform() {
        if (passed) {
            return;
        }
        attachTimelineCard();
        throw new AssertionError(message + " [" + validationCategory + "]");
    }

    private void attachTimelineCard() {
        if (source == null) {
            return;
        }
        try {
            List<BufferedImage> frames = VideoFrameDecoder.decodeFrames(source);
            if (frames.isEmpty()) {
                return;
            }
            BufferedImage card = VideoMediaAssertions.timelineView(frames, failIndex);
            ByteArrayOutputStream encoded = new ByteArrayOutputStream();
            if (ImageIO.write(card, "png", encoded)) {
                AllureAttachments.add("timeline_view", "image/png", encoded.toByteArray(), ".png");
            }
        } catch (Exception ignored) {
            // Failure cards are best-effort evidence; the assertion error still fails the test.
        }
    }
}
