package com.shaft.capture.desktop;

import org.jspecify.annotations.Nullable;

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
import java.util.logging.Logger;

/**
 * Native Windows Win32/GDI+WDA frame source using JDK 25 FFM ({@code user32.dll}/{@code gdi32.dll})
 * supporting hardware HUD window exclusion via {@code SetWindowDisplayAffinity(hwnd, WDA_EXCLUDEFROMCAPTURE)}.
 */
public final class WindowsNativeFrameSource implements DesktopFrameCapturer.FrameSource {
    /** Win32 flag excluding a window from desktop capture (Windows 10 2004+). */
    public static final int WDA_EXCLUDEFROMCAPTURE = 0x00000011;
    private static final Logger LOG = Logger.getLogger(WindowsNativeFrameSource.class.getName());
    private static final long MAX_FRAME_BYTES = 256L * 1024L * 1024L;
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
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("win");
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

    private record WinHandles(
            MethodHandle getSystemMetrics,
            MethodHandle getDc,
            MethodHandle releaseDc,
            MethodHandle createCompatDc,
            MethodHandle createCompatBmp,
            MethodHandle selectObj,
            MethodHandle bitBlt,
            MethodHandle getDiBits,
            MethodHandle deleteObj,
            MethodHandle deleteDc) {
    }

    @Override
    public BufferedImage capture() {
        long start = System.nanoTime();
        BufferedImage image = isWindows() ? tryCaptureWin32() : null;
        if (image != null) {
            activeBackend = "win32-gdi-wda";
        } else {
            activeBackend = "robot-fallback";
            image = fallback.capture();
        }
        lastCaptureNanos.set(System.nanoTime() - start);
        return image;
    }

    private static @Nullable BufferedImage tryCaptureWin32() {
        try (Arena arena = Arena.ofConfined()) {
            WinHandles h = resolveWinHandles(arena);
            int vx = (int) h.getSystemMetrics().invokeExact(SM_XVIRTUALSCREEN);
            int vy = (int) h.getSystemMetrics().invokeExact(SM_YVIRTUALSCREEN);
            int width = (int) h.getSystemMetrics().invokeExact(SM_CXVIRTUALSCREEN);
            int height = (int) h.getSystemMetrics().invokeExact(SM_CYVIRTUALSCREEN);
            if (!isAllowedFrameSize(width, height)) {
                LOG.fine("Win32 capture rejected screen dimensions " + width + "x" + height);
                return null;
            }
            return captureGdiRegion(arena, h, vx, vy, width, height);
        } catch (Throwable ex) {
            LOG.fine("Win32 GDI capture failed; falling back to RobotFrameSource: " + ex.getMessage());
            return null;
        }
    }

    static boolean isAllowedFrameSize(int width, int height) {
        if (width <= 0 || height <= 0) {
            return false;
        }
        long pixels = (long) width * height;
        return pixels <= Integer.MAX_VALUE && pixels <= MAX_FRAME_BYTES / 4L;
    }

    private static WinHandles resolveWinHandles(Arena arena) {
        Linker linker = Linker.nativeLinker();
        SymbolLookup user32 = SymbolLookup.libraryLookup("user32", arena);
        SymbolLookup gdi32 = SymbolLookup.libraryLookup("gdi32", arena);
        return new WinHandles(
                downcall(linker, user32, "GetSystemMetrics", FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_INT)),
                downcall(linker, user32, "GetDC", FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS)),
                downcall(linker, user32, "ReleaseDC", FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS)),
                downcall(linker, gdi32, "CreateCompatibleDC", FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS)),
                downcall(linker, gdi32, "CreateCompatibleBitmap", FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS,
                        ValueLayout.JAVA_INT, ValueLayout.JAVA_INT)),
                downcall(linker, gdi32, "SelectObject", FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS)),
                downcall(linker, gdi32, "BitBlt", FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.JAVA_INT,
                        ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT,
                        ValueLayout.ADDRESS, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT)),
                downcall(linker, gdi32, "GetDIBits", FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS,
                        ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.ADDRESS,
                        ValueLayout.ADDRESS, ValueLayout.JAVA_INT)),
                downcall(linker, gdi32, "DeleteObject", FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS)),
                downcall(linker, gdi32, "DeleteDC", FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS)));
    }

    private static MethodHandle downcall(Linker linker, SymbolLookup lib, String name, FunctionDescriptor desc) {
        return linker.downcallHandle(lib.find(name).orElseThrow(), desc);
    }

    private static BufferedImage captureGdiRegion(
            Arena arena, WinHandles h, int vx, int vy, int width, int height) throws Throwable {
        MemorySegment screenDc = requireHandle((MemorySegment) h.getDc().invokeExact(MemorySegment.NULL), "GetDC returned NULL");
        MemorySegment memDc = MemorySegment.NULL;
        MemorySegment bmp = MemorySegment.NULL;
        MemorySegment oldObj = MemorySegment.NULL;
        try {
            memDc = requireHandle((MemorySegment) h.createCompatDc().invokeExact(screenDc), "CreateCompatibleDC returned NULL");
            bmp = requireHandle((MemorySegment) h.createCompatBmp().invokeExact(screenDc, width, height),
                    "CreateCompatibleBitmap returned NULL");
            oldObj = (MemorySegment) h.selectObj().invokeExact(memDc, bmp);
            if ((int) h.bitBlt().invokeExact(memDc, 0, 0, width, height, screenDc, vx, vy, SRCCOPY) == 0) {
                throw new IllegalStateException("BitBlt failed");
            }
            return readDibPixels(arena, h, memDc, bmp, width, height);
        } finally {
            releaseGdi(h, screenDc, memDc, bmp, oldObj);
        }
    }

    private static BufferedImage readDibPixels(
            Arena arena, WinHandles h, MemorySegment memDc, MemorySegment bmp, int width, int height) throws Throwable {
        // BITMAPINFOHEADER (40 bytes), negative biHeight for top-down RGB.
        MemorySegment bmi = arena.allocate(44L, 4L);
        bmi.set(ValueLayout.JAVA_INT, 0L, 40);
        bmi.set(ValueLayout.JAVA_INT, 4L, width);
        bmi.set(ValueLayout.JAVA_INT, 8L, -height);
        bmi.set(ValueLayout.JAVA_SHORT, 12L, (short) 1);
        bmi.set(ValueLayout.JAVA_SHORT, 14L, (short) 32);
        MemorySegment pixels = arena.allocate((long) width * height * 4L, 4L);
        if ((int) h.getDiBits().invokeExact(memDc, bmp, 0, height, pixels, bmi, DIB_RGB_COLORS) <= 0) {
            throw new IllegalStateException("GetDIBits failed");
        }
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        int[] dest = ((java.awt.image.DataBufferInt) image.getRaster().getDataBuffer()).getData();
        pixels.asByteBuffer().order(ByteOrder.nativeOrder()).asIntBuffer().get(dest);
        return image;
    }

    private static void releaseGdi(
            WinHandles h, MemorySegment screenDc, MemorySegment memDc, MemorySegment bmp, MemorySegment oldObj) throws Throwable {
        if (!memDc.equals(MemorySegment.NULL) && !oldObj.equals(MemorySegment.NULL)) {
            MemorySegment unused = (MemorySegment) h.selectObj().invokeExact(memDc, oldObj);
            if (unused.equals(MemorySegment.NULL)) {
                // Best-effort cleanup.
            }
        }
        deleteIfValid(h.deleteObj(), bmp);
        deleteIfValid(h.deleteDc(), memDc);
        int ignored = (int) h.releaseDc().invokeExact(MemorySegment.NULL, screenDc);
        if (ignored == 0) {
            // Best-effort cleanup.
        }
    }

    private static void deleteIfValid(MethodHandle deleter, MemorySegment handle) throws Throwable {
        if (!handle.equals(MemorySegment.NULL)) {
            int ignored = (int) deleter.invokeExact(handle);
            if (ignored == 0) {
                // Best-effort cleanup.
            }
        }
    }

    static MemorySegment requireHandle(MemorySegment seg, String msg) {
        if (seg.equals(MemorySegment.NULL)) {
            throw new IllegalStateException(msg);
        }
        return seg;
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
            return (w > 0 && h > 0) ? new Rectangle(vx, vy, w, h) : fallback.captureBounds();
        } catch (Throwable ex) {
            LOG.fine("Win32 bounds lookup failed; using fallback: " + ex.getMessage());
            return fallback.captureBounds();
        }
    }
}
