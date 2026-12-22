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
            return robot.createScreenCapture(virtualDesktopBounds());
        } catch (AWTException exception) {
            throw new IllegalStateException("Live desktop capture failed.", exception);
        }
    }

    /**
     * Returns the virtual-desktop rectangle used for the live capture.
     *
     * @return virtual-desktop bounds
     */
    @Override
    public Rectangle captureBounds() {
        return virtualDesktopBounds();
    }

    static Rectangle virtualDesktopBounds() {
        Rectangle[] screens = new Rectangle[0];
        if (!GraphicsEnvironment.isHeadless()) {
            var devices = GraphicsEnvironment.getLocalGraphicsEnvironment().getScreenDevices();
            screens = new Rectangle[devices.length];
            for (int i = 0; i < devices.length; i++) {
                screens[i] = devices[i].getDefaultConfiguration().getBounds();
            }
        }
        Rectangle fallback = GraphicsEnvironment.isHeadless()
                ? new Rectangle()
                : new Rectangle(Toolkit.getDefaultToolkit().getScreenSize());
        return unionBounds(screens, fallback);
    }

    static Rectangle unionBounds(Rectangle[] screens, Rectangle fallback) {
        Rectangle bounds = new Rectangle();
        if (screens != null) {
            for (Rectangle screen : screens) {
                if (screen != null) {
                    bounds = bounds.union(screen);
                }
            }
        }
        if (bounds.isEmpty()) {
            return fallback == null ? new Rectangle() : new Rectangle(fallback);
        }
        return bounds;
    }
}
