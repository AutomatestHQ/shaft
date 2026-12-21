package com.shaft.capture.desktop;

import java.awt.AWTException;
import java.awt.GraphicsEnvironment;
import java.awt.Rectangle;
import java.awt.Robot;
import java.awt.Toolkit;
import java.awt.image.BufferedImage;

/**
 * Live AWT screen source. Headless CI keeps using {@link DesktopFrameCapturer.MockFrameSource}.
 */
public final class RobotFrameSource implements DesktopFrameCapturer.FrameSource {
    /**
     * Captures the current virtual-desktop frame.
     *
     * @return latest screen frame
     */
    @Override
    public BufferedImage capture() {
        if (GraphicsEnvironment.isHeadless()) {
            throw new IllegalStateException("Headless environment has no active display for live capture.");
        }
        try {
            Robot robot = new Robot();
            Rectangle bounds = new Rectangle(Toolkit.getDefaultToolkit().getScreenSize());
            return robot.createScreenCapture(bounds);
        } catch (AWTException exception) {
            throw new IllegalStateException("Live desktop capture failed.", exception);
        }
    }
}
