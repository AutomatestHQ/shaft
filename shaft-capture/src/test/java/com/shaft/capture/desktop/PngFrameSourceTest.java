package com.shaft.capture.desktop;

import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class PngFrameSourceTest {
    @Test
    void decodesEncodedPngAndRejectsGarbage() throws IOException {
        BufferedImage frame = new BufferedImage(6, 4, BufferedImage.TYPE_INT_ARGB);
        frame.setRGB(1, 1, 0xFF336699);
        ByteArrayOutputStream encoded = new ByteArrayOutputStream();
        ImageIO.write(frame, "png", encoded);
        BufferedImage decoded = new PngFrameSource(encoded.toByteArray()).capture();
        assertEquals(6, decoded.getWidth());
        assertEquals(4, decoded.getHeight());
        assertEquals(0xFF336699, decoded.getRGB(1, 1));
        assertThrows(IllegalArgumentException.class, () -> new PngFrameSource(new byte[] {1, 2, 3}).capture());
        assertThrows(IllegalArgumentException.class, () -> new PngFrameSource(new byte[0]).capture());
        assertThrows(NullPointerException.class, () -> new PngFrameSource(null));
    }
}
