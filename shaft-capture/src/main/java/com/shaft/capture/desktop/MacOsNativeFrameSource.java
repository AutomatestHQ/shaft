package com.shaft.capture.desktop;

import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemoryLayout;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.StructLayout;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.VarHandle;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Native macOS CoreGraphics frame source using JDK 25 FFM ({@code CGWindowListCreateImage} /
 * {@code CGDisplayBounds}) with {@link RobotFrameSource} fallback when unavailable.
 */
public final class MacOsNativeFrameSource implements DesktopFrameCapturer.FrameSource {
    private static final String CORE_GRAPHICS =
            "/System/Library/Frameworks/CoreGraphics.framework/CoreGraphics";
    private static final String CORE_FOUNDATION =
            "/System/Library/Frameworks/CoreFoundation.framework/CoreFoundation";
    private static final int K_CG_WINDOW_LIST_OPTION_ON_SCREEN_ONLY = 1;
    private static final int K_CG_NULL_WINDOW_ID = 0;
    private static final int K_CG_WINDOW_IMAGE_DEFAULT = 0;
    private static final StructLayout CG_POINT = MemoryLayout.structLayout(
            ValueLayout.JAVA_DOUBLE.withName("x"),
            ValueLayout.JAVA_DOUBLE.withName("y"));
    private static final StructLayout CG_SIZE = MemoryLayout.structLayout(
            ValueLayout.JAVA_DOUBLE.withName("width"),
            ValueLayout.JAVA_DOUBLE.withName("height"));
    private static final StructLayout CG_RECT = MemoryLayout.structLayout(
            CG_POINT.withName("origin"),
            CG_SIZE.withName("size"));
    private static final VarHandle RECT_X = CG_RECT.varHandle(
            MemoryLayout.PathElement.groupElement("origin"),
            MemoryLayout.PathElement.groupElement("x"));
    private static final VarHandle RECT_Y = CG_RECT.varHandle(
            MemoryLayout.PathElement.groupElement("origin"),
            MemoryLayout.PathElement.groupElement("y"));
    private static final VarHandle RECT_W = CG_RECT.varHandle(
            MemoryLayout.PathElement.groupElement("size"),
            MemoryLayout.PathElement.groupElement("width"));
    private static final VarHandle RECT_H = CG_RECT.varHandle(
            MemoryLayout.PathElement.groupElement("size"),
            MemoryLayout.PathElement.groupElement("height"));

    private final DesktopFrameCapturer.FrameSource fallback;
    private final AtomicLong lastCaptureNanos = new AtomicLong(-1L);
    private volatile String activeBackend = "robot-fallback";

    /** Creates a macOS CoreGraphics frame source with {@link RobotFrameSource} fallback. */
    public MacOsNativeFrameSource() {
        this(new RobotFrameSource());
    }

    /**
     * Creates a macOS CoreGraphics frame source with an explicit fallback.
     *
     * @param fallback fallback frame source
     */
    public MacOsNativeFrameSource(DesktopFrameCapturer.FrameSource fallback) {
        this.fallback = fallback;
    }

    /** Returns {@code true} when running on macOS. */
    public static boolean isMacOs() {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        return os.contains("mac") || os.contains("darwin");
    }

    /** Returns the active backend label from the most recent capture. */
    public String backendName() {
        return activeBackend;
    }

    /** Returns the duration of the most recent capture in nanoseconds, or {@code -1}. */
    public long lastCaptureNanos() {
        return lastCaptureNanos.get();
    }

    @Override
    public BufferedImage capture() {
        long start = System.nanoTime();
        if (!isMacOs()) {
            activeBackend = "robot-fallback";
            BufferedImage img = fallback.capture();
            lastCaptureNanos.set(System.nanoTime() - start);
            return img;
        }
        try (Arena arena = Arena.ofConfined()) {
            Linker linker = Linker.nativeLinker();
            SymbolLookup cg = SymbolLookup.libraryLookup(CORE_GRAPHICS, arena);
            SymbolLookup cf = SymbolLookup.libraryLookup(CORE_FOUNDATION, arena);

            MethodHandle mainDisplayId = linker.downcallHandle(
                    cg.find("CGMainDisplayID").orElseThrow(),
                    FunctionDescriptor.of(ValueLayout.JAVA_INT));
            MethodHandle displayBounds = linker.downcallHandle(
                    cg.find("CGDisplayBounds").orElseThrow(),
                    FunctionDescriptor.of(CG_RECT, ValueLayout.JAVA_INT));
            MethodHandle createImage = linker.downcallHandle(
                    cg.find("CGWindowListCreateImage").orElseThrow(),
                    FunctionDescriptor.of(ValueLayout.ADDRESS, CG_RECT,
                            ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT));
            MethodHandle imgWidth = linker.downcallHandle(
                    cg.find("CGImageGetWidth").orElseThrow(),
                    FunctionDescriptor.of(ValueLayout.JAVA_LONG, ValueLayout.ADDRESS));
            MethodHandle imgHeight = linker.downcallHandle(
                    cg.find("CGImageGetHeight").orElseThrow(),
                    FunctionDescriptor.of(ValueLayout.JAVA_LONG, ValueLayout.ADDRESS));
            MethodHandle imgBpr = linker.downcallHandle(
                    cg.find("CGImageGetBytesPerRow").orElseThrow(),
                    FunctionDescriptor.of(ValueLayout.JAVA_LONG, ValueLayout.ADDRESS));
            MethodHandle dataProvider = linker.downcallHandle(
                    cg.find("CGImageGetDataProvider").orElseThrow(),
                    FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS));
            MethodHandle copyData = linker.downcallHandle(
                    cg.find("CGDataProviderCopyData").orElseThrow(),
                    FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS));
            MethodHandle cgRelease = linker.downcallHandle(
                    cg.find("CGImageRelease").orElseThrow(),
                    FunctionDescriptor.ofVoid(ValueLayout.ADDRESS));
            MethodHandle cfDataPtr = linker.downcallHandle(
                    cf.find("CFDataGetBytePtr").orElseThrow(),
                    FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS));
            MethodHandle cfDataLen = linker.downcallHandle(
                    cf.find("CFDataGetLength").orElseThrow(),
                    FunctionDescriptor.of(ValueLayout.JAVA_LONG, ValueLayout.ADDRESS));
            MethodHandle cfRelease = linker.downcallHandle(
                    cf.find("CFRelease").orElseThrow(),
                    FunctionDescriptor.ofVoid(ValueLayout.ADDRESS));

            int displayId = (int) mainDisplayId.invokeExact();
            MemorySegment bounds = (MemorySegment) displayBounds.invokeExact(arena, displayId);
            MemorySegment cgImg = (MemorySegment) createImage.invokeExact(
                    bounds, K_CG_WINDOW_LIST_OPTION_ON_SCREEN_ONLY, K_CG_NULL_WINDOW_ID, K_CG_WINDOW_IMAGE_DEFAULT);
            if (cgImg.equals(MemorySegment.NULL)) {
                activeBackend = "robot-fallback";
                BufferedImage img = fallback.capture();
                lastCaptureNanos.set(System.nanoTime() - start);
                return img;
            }
            MemorySegment cfData = MemorySegment.NULL;
            try {
                int w = (int) (long) imgWidth.invokeExact(cgImg);
                int h = (int) (long) imgHeight.invokeExact(cgImg);
                int bpr = (int) (long) imgBpr.invokeExact(cgImg);
                if (w <= 0 || h <= 0 || bpr <= 0 || (long) w * h > Integer.MAX_VALUE) {
                    throw new IllegalStateException("Invalid CGImage dimensions");
                }
                MemorySegment provider = (MemorySegment) dataProvider.invokeExact(cgImg);
                if (provider.equals(MemorySegment.NULL)) {
                    throw new IllegalStateException("CGImageGetDataProvider returned NULL");
                }
                cfData = (MemorySegment) copyData.invokeExact(provider);
                if (cfData.equals(MemorySegment.NULL)) {
                    throw new IllegalStateException("CGDataProviderCopyData returned NULL");
                }
                long len = (long) cfDataLen.invokeExact(cfData);
                if (len <= 0) {
                    throw new IllegalStateException("CFDataGetLength returned empty buffer");
                }
                MemorySegment rawPtr = (MemorySegment) cfDataPtr.invokeExact(cfData);
                if (rawPtr.equals(MemorySegment.NULL)) {
                    throw new IllegalStateException("CFDataGetBytePtr returned NULL");
                }
                MemorySegment ptr = rawPtr.reinterpret(len);
                int[] rgb = new int[w * h];
                for (int y = 0; y < h; y++) {
                    long rowOffset = (long) y * bpr;
                    for (int x = 0; x < w; x++) {
                        long pxOffset = rowOffset + (long) x * 4L;
                        if (pxOffset + 3L < len) {
                            int b = ptr.get(ValueLayout.JAVA_BYTE, pxOffset) & 0xFF;
                            int g = ptr.get(ValueLayout.JAVA_BYTE, pxOffset + 1L) & 0xFF;
                            int r = ptr.get(ValueLayout.JAVA_BYTE, pxOffset + 2L) & 0xFF;
                            rgb[y * w + x] = (r << 16) | (g << 8) | b;
                        }
                    }
                }
                BufferedImage image = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
                image.setRGB(0, 0, w, h, rgb, 0, w);
                activeBackend = "coregraphics";
                lastCaptureNanos.set(System.nanoTime() - start);
                return image;
            } finally {
                if (!cfData.equals(MemorySegment.NULL)) {
                    cfRelease.invokeExact(cfData);
                }
                cgRelease.invokeExact(cgImg);
            }
        } catch (Throwable ex) {
            activeBackend = "robot-fallback";
            BufferedImage img = fallback.capture();
            lastCaptureNanos.set(System.nanoTime() - start);
            return img;
        }
    }

    @Override
    public Rectangle captureBounds() {
        if (!isMacOs()) {
            return fallback.captureBounds();
        }
        try (Arena arena = Arena.ofConfined()) {
            Linker linker = Linker.nativeLinker();
            SymbolLookup cg = SymbolLookup.libraryLookup(CORE_GRAPHICS, arena);
            MethodHandle mainDisplayId = linker.downcallHandle(
                    cg.find("CGMainDisplayID").orElseThrow(),
                    FunctionDescriptor.of(ValueLayout.JAVA_INT));
            MethodHandle displayBounds = linker.downcallHandle(
                    cg.find("CGDisplayBounds").orElseThrow(),
                    FunctionDescriptor.of(CG_RECT, ValueLayout.JAVA_INT));
            int displayId = (int) mainDisplayId.invokeExact();
            MemorySegment bounds = (MemorySegment) displayBounds.invokeExact(arena, displayId);
            int x = (int) Math.round((double) RECT_X.get(bounds, 0L));
            int y = (int) Math.round((double) RECT_Y.get(bounds, 0L));
            int w = (int) Math.round((double) RECT_W.get(bounds, 0L));
            int h = (int) Math.round((double) RECT_H.get(bounds, 0L));
            return (w > 0 && h > 0) ? new Rectangle(x, y, w, h) : new Rectangle();
        } catch (Throwable ex) {
            return fallback.captureBounds();
        }
    }
}
