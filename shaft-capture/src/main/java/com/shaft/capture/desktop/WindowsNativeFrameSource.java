package com.shaft.capture.desktop;

import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.nio.ByteOrder;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Native Windows Win32/GDI+WDA frame source using JDK 25 FFM ({@code user32.dll}/{@code gdi32.dll})
 * supporting hardware HUD window exclusion via {@code SetWindowDisplayAffinity(hwnd, WDA_EXCLUDEFROMCAPTURE)}.
 */
public final class WindowsNativeFrameSource implements DesktopFrameCapturer.FrameSource {
    /** Win32 flag excluding a window from desktop capture (Windows 10 2004+). */
    public static final int WDA_EXCLUDEFROMCAPTURE = 0x00000011;
    private static final int SM_XVIRTUALSCREEN = 76;
    private static final int SM_YVIRTUALSCREEN = 77;
    private static final int SM_CXVIRTUALSCREEN = 78;
    private static final int SM_CYVIRTUALSCREEN = 79;
    private static final int SRCCOPY = 0x00CC0020;
    private static final int DIB_RGB_COLORS = 0;

    private final DesktopFrameCapturer.FrameSource fallback;
    private final AtomicLong lastCaptureNanos = new AtomicLong(-1L);
    private volatile String activeBackend = "robot-fallback";

    /** Creates a Windows native frame source with {@link RobotFrameSource} fallback. */
    public WindowsNativeFrameSource() {
        this(new RobotFrameSource());
    }

    /**
     * Creates a Windows native frame source with an explicit fallback.
     *
     * @param fallback fallback frame source
     */
    public WindowsNativeFrameSource(DesktopFrameCapturer.FrameSource fallback) {
        this.fallback = fallback;
    }

    /** Returns {@code true} when running on Windows. */
    public static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    }

    /** Returns the backend used on the most recent capture. */
    public String backendName() {
        return activeBackend;
    }

    /** Returns the duration of the most recent capture in nanoseconds, or {@code -1}. */
    public long lastCaptureNanos() {
        return lastCaptureNanos.get();
    }

    /**
     * Calls Win32 {@code SetWindowDisplayAffinity(hwnd, WDA_EXCLUDEFROMCAPTURE)} to exclude a HUD
     * window natively from screen capture.
     *
     * @param hwnd native Windows window handle
     * @return {@code true} when the OS applied the exclusion affinity
     */
    public static boolean excludeWindowFromCapture(long hwnd) {
        if (!isWindows() || hwnd == 0L) {
            return false;
        }
        try (Arena arena = Arena.ofConfined()) {
            Linker linker = Linker.nativeLinker();
            SymbolLookup user32 = SymbolLookup.libraryLookup("user32", arena);
            MethodHandle setAffinity = linker.downcallHandle(
                    user32.find("SetWindowDisplayAffinity").orElseThrow(),
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.JAVA_INT));
            int ok = (int) setAffinity.invokeExact(MemorySegment.ofAddress(hwnd), WDA_EXCLUDEFROMCAPTURE);
            return ok != 0;
        } catch (Throwable ex) {
            return false;
        }
    }

    @Override
    public BufferedImage capture() {
        long start = System.nanoTime();
        if (!isWindows()) {
            activeBackend = "robot-fallback";
            BufferedImage img = fallback.capture();
            lastCaptureNanos.set(System.nanoTime() - start);
            return img;
        }
        try (Arena arena = Arena.ofConfined()) {
            Linker linker = Linker.nativeLinker();
            SymbolLookup user32 = SymbolLookup.libraryLookup("user32", arena);
            SymbolLookup gdi32 = SymbolLookup.libraryLookup("gdi32", arena);

            MethodHandle getSystemMetrics = linker.downcallHandle(
                    user32.find("GetSystemMetrics").orElseThrow(),
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_INT));
            MethodHandle getDc = linker.downcallHandle(
                    user32.find("GetDC").orElseThrow(),
                    FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS));
            MethodHandle releaseDc = linker.downcallHandle(
                    user32.find("ReleaseDC").orElseThrow(),
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS));
            MethodHandle createCompatDc = linker.downcallHandle(
                    gdi32.find("CreateCompatibleDC").orElseThrow(),
                    FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS));
            MethodHandle createCompatBmp = linker.downcallHandle(
                    gdi32.find("CreateCompatibleBitmap").orElseThrow(),
                    FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS,
                            ValueLayout.JAVA_INT, ValueLayout.JAVA_INT));
            MethodHandle selectObj = linker.downcallHandle(
                    gdi32.find("SelectObject").orElseThrow(),
                    FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS));
            MethodHandle bitBlt = linker.downcallHandle(
                    gdi32.find("BitBlt").orElseThrow(),
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.JAVA_INT,
                            ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT,
                            ValueLayout.ADDRESS, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT));
            MethodHandle getDiBits = linker.downcallHandle(
                    gdi32.find("GetDIBits").orElseThrow(),
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS,
                            ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS, ValueLayout.JAVA_INT));
            MethodHandle deleteObj = linker.downcallHandle(
                    gdi32.find("DeleteObject").orElseThrow(),
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS));
            MethodHandle deleteDc = linker.downcallHandle(
                    gdi32.find("DeleteDC").orElseThrow(),
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS));

            int vx = (int) getSystemMetrics.invokeExact(SM_XVIRTUALSCREEN);
            int vy = (int) getSystemMetrics.invokeExact(SM_YVIRTUALSCREEN);
            int width = (int) getSystemMetrics.invokeExact(SM_CXVIRTUALSCREEN);
            int height = (int) getSystemMetrics.invokeExact(SM_CYVIRTUALSCREEN);
            if (width <= 0 || height <= 0 || (long) width * height > Integer.MAX_VALUE) {
                activeBackend = "robot-fallback";
                BufferedImage img = fallback.capture();
                lastCaptureNanos.set(System.nanoTime() - start);
                return img;
            }
            MemorySegment screenDc = (MemorySegment) getDc.invokeExact(MemorySegment.NULL);
            if (screenDc.equals(MemorySegment.NULL)) {
                throw new IllegalStateException("GetDC returned NULL");
            }
            MemorySegment memDc = MemorySegment.NULL;
            MemorySegment bmp = MemorySegment.NULL;
            MemorySegment oldObj = MemorySegment.NULL;
            try {
                memDc = (MemorySegment) createCompatDc.invokeExact(screenDc);
                if (memDc.equals(MemorySegment.NULL)) {
                    throw new IllegalStateException("CreateCompatibleDC returned NULL");
                }
                bmp = (MemorySegment) createCompatBmp.invokeExact(screenDc, width, height);
                if (bmp.equals(MemorySegment.NULL)) {
                    throw new IllegalStateException("CreateCompatibleBitmap returned NULL");
                }
                oldObj = (MemorySegment) selectObj.invokeExact(memDc, bmp);
                int copied = (int) bitBlt.invokeExact(memDc, 0, 0, width, height, screenDc, vx, vy, SRCCOPY);
                if (copied == 0) {
                    throw new IllegalStateException("BitBlt failed");
                }
                // BITMAPINFOHEADER (40 bytes), negative biHeight for top-down RGB.
                MemorySegment bmi = arena.allocate(44L, 4L);
                bmi.set(ValueLayout.JAVA_INT, 0L, 40);
                bmi.set(ValueLayout.JAVA_INT, 4L, width);
                bmi.set(ValueLayout.JAVA_INT, 8L, -height);
                bmi.set(ValueLayout.JAVA_SHORT, 12L, (short) 1);
                bmi.set(ValueLayout.JAVA_SHORT, 14L, (short) 32);
                MemorySegment pixels = arena.allocate((long) width * height * 4L, 4L);
                int lines = (int) getDiBits.invokeExact(memDc, bmp, 0, height, pixels, bmi, DIB_RGB_COLORS);
                if (lines <= 0) {
                    throw new IllegalStateException("GetDIBits failed");
                }
                int[] rgb = new int[width * height];
                pixels.asByteBuffer().order(ByteOrder.nativeOrder()).asIntBuffer().get(rgb);
                BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
                image.setRGB(0, 0, width, height, rgb, 0, width);
                activeBackend = "win32-gdi-wda";
                lastCaptureNanos.set(System.nanoTime() - start);
                return image;
            } finally {
                if (!memDc.equals(MemorySegment.NULL) && !oldObj.equals(MemorySegment.NULL)) {
                    MemorySegment ignored = (MemorySegment) selectObj.invokeExact(memDc, oldObj);
                    if (ignored == null) {
                        // Cleanup complete.
                    }
                }
                if (!bmp.equals(MemorySegment.NULL)) {
                    int ignored = (int) deleteObj.invokeExact(bmp);
                    if (ignored == 0) {
                        // Cleanup complete.
                    }
                }
                if (!memDc.equals(MemorySegment.NULL)) {
                    int ignored = (int) deleteDc.invokeExact(memDc);
                    if (ignored == 0) {
                        // Cleanup complete.
                    }
                }
                int ignored = (int) releaseDc.invokeExact(MemorySegment.NULL, screenDc);
                if (ignored == 0) {
                    // Cleanup complete.
                }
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
        if (!isWindows()) {
            return fallback.captureBounds();
        }
        try (Arena arena = Arena.ofConfined()) {
            Linker linker = Linker.nativeLinker();
            SymbolLookup user32 = SymbolLookup.libraryLookup("user32", arena);
            MethodHandle gsm = linker.downcallHandle(user32.find("GetSystemMetrics").orElseThrow(),
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_INT));
            int vx = (int) gsm.invokeExact(SM_XVIRTUALSCREEN);
            int vy = (int) gsm.invokeExact(SM_YVIRTUALSCREEN);
            int w = (int) gsm.invokeExact(SM_CXVIRTUALSCREEN);
            int h = (int) gsm.invokeExact(SM_CYVIRTUALSCREEN);
            return (w > 0 && h > 0) ? new Rectangle(vx, vy, w, h) : new Rectangle();
        } catch (Throwable ex) {
            return fallback.captureBounds();
        }
    }
}
