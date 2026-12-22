package com.shaft.capture.desktop;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Objects;

/**
 * Frame source that decodes one encoded PNG for {@link DesktopFrameCapturer}.
 */
public final class PngFrameSource implements DesktopFrameCapturer.FrameSource {
    private final byte[] png;

    /**
     * Copies the encoded PNG bytes.
     *
     * @param png encoded PNG bytes
     */
    public PngFrameSource(byte[] png) {
        this.png = Objects.requireNonNull(png, "png").clone();
    }

    /**
     * Decodes the PNG into a desktop frame.
     *
     * @return decoded frame
     */
    @Override
    public BufferedImage capture() {
        try {
            BufferedImage image = ImageIO.read(new ByteArrayInputStream(png));
            if (Objects.isNull(image)) {
                throw new IllegalArgumentException("PNG frame could not be decoded.");
            }
            return image;
        } catch (IOException exception) {
            throw new IllegalArgumentException("PNG frame could not be decoded.", exception);
        }
    }
}
