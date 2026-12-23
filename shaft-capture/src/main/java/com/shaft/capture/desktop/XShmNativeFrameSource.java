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
 * Native Linux X11 MIT-SHM ({@code libX11} + {@code libXext}) frame source using JDK 25 FFM.
 * Falls back cleanly to {@link RobotFrameSource} when not on Linux X11 or when MIT-SHM is absent.
 */
public final class XShmNativeFrameSource implements DesktopFrameCapturer.FrameSource, AutoCloseable {
    private static final int Z_PIXMAP = 2;
    private static final int IPC_PRIVATE = 0;
    private static final int IPC_CREAT = 01000;
    private static final int IPC_RMID = 0;
    private static final int PERM_OWNER_RW = 0600;
    private static final long XIMAGE_DATA_OFFSET = 16L;
    private static final long XIMAGE_BYTES_PER_LINE_OFFSET = 44L;
    private static final long XIMAGE_BPP_OFFSET = 48L;
    private static final long XSHM_SIZE = 32L;
    private static final long XSHM_SHMID_OFFSET = 8L;
    private static final long XSHM_SHMADDR_OFFSET = 16L;
    private static final long XSHM_READ_ONLY_OFFSET = 24L;

    private final DesktopFrameCapturer.FrameSource fallback;
    private final AtomicLong lastCaptureNanos = new AtomicLong(-1L);
    private volatile String activeBackend = "uninitialized";
    private volatile boolean nativeReady;
    private volatile boolean closed;

    private Arena arena;
    private MemorySegment display;
    private MemorySegment xImage;
    private MemorySegment shmInfo;
    private MemorySegment shmAddr;
    private int shmId = -1;
    private boolean shmAttached;
    private int width;
    private int height;
    private long rootWindow;
    private MethodHandle shmGetImage;
    private MethodHandle shmDetach;
    private MethodHandle destroyImage;
    private MethodHandle closeDisplay;
    private MethodHandle shmdt;
    private MethodHandle shmctl;
    private int[] pixelScratch;

    /** Creates an XShm frame source with {@link RobotFrameSource} fallback. */
    public XShmNativeFrameSource() {
        this(new RobotFrameSource());
    }

    /**
     * Creates an XShm frame source with an explicit fallback frame source.
     *
     * @param fallback fallback used when MIT-SHM is unavailable
     */
    public XShmNativeFrameSource(DesktopFrameCapturer.FrameSource fallback) {
        this.fallback = fallback;
        this.nativeReady = tryInitialize();
        this.activeBackend = this.nativeReady ? "xshm" : "robot-fallback";
    }

    /** Returns {@code true} when live MIT-SHM shared-memory capture is active. */
    public boolean isNativeAvailable() {
        return nativeReady && !closed;
    }

    /** Returns the active backend label ({@code "xshm"} or {@code "robot-fallback"}). */
    public String backendName() {
        return activeBackend;
    }

    /** Returns the most recent frame capture duration in nanoseconds, or {@code -1}. */
    public long lastCaptureNanos() {
        return lastCaptureNanos.get();
    }

    @Override
    public synchronized BufferedImage capture() {
        long start = System.nanoTime();
        if (!nativeReady || closed) {
            BufferedImage img = fallback.capture();
            lastCaptureNanos.set(System.nanoTime() - start);
            return img;
        }
        try {
            int ok = (int) shmGetImage.invokeExact(display, rootWindow, xImage, 0, 0, -1L);
            if (ok == 0) {
                activeBackend = "robot-fallback";
                BufferedImage img = fallback.capture();
                lastCaptureNanos.set(System.nanoTime() - start);
                return img;
            }
            int bytesPerLine = xImage.get(ValueLayout.JAVA_INT_UNALIGNED, XIMAGE_BYTES_PER_LINE_OFFSET);
            int bpp = xImage.get(ValueLayout.JAVA_INT_UNALIGNED, XIMAGE_BPP_OFFSET);
            if (bytesPerLine <= 0 || width <= 0 || height <= 0 || (long) bytesPerLine > Long.MAX_VALUE / height) {
                throw new IllegalStateException("Invalid XShm image stride/dimensions");
            }
            long totalBytes = (long) bytesPerLine * height;
            MemorySegment view = shmAddr.reinterpret(totalBytes);
            BufferedImage img = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
            long pixelCount = (long) width * height;
            if (pixelCount > Integer.MAX_VALUE) {
                throw new IllegalStateException("Frame exceeds int array capacity");
            }
            if (pixelScratch == null || pixelScratch.length != (int) pixelCount) {
                pixelScratch = new int[(int) pixelCount];
            }
            if (bpp == 32 && bytesPerLine == width * 4) {
                view.asByteBuffer().order(ByteOrder.nativeOrder()).asIntBuffer().get(pixelScratch);
            } else {
                int stridePx = Math.max(1, bytesPerLine / 4);
                for (int y = 0; y < height; y++) {
                    long rowOffset = (long) y * stridePx * 4L;
                    for (int x = 0; x < width; x++) {
                        pixelScratch[y * width + x] = view.get(ValueLayout.JAVA_INT_UNALIGNED, rowOffset + x * 4L);
                    }
                }
            }
            img.setRGB(0, 0, width, height, pixelScratch, 0, width);
            activeBackend = "xshm";
            lastCaptureNanos.set(System.nanoTime() - start);
            return img;
        } catch (Throwable ex) {
            nativeReady = false;
            activeBackend = "robot-fallback";
            BufferedImage img = fallback.capture();
            lastCaptureNanos.set(System.nanoTime() - start);
            return img;
        }
    }

    @Override
    public synchronized Rectangle captureBounds() {
        return nativeReady && width > 0 && height > 0 ? new Rectangle(0, 0, width, height) : fallback.captureBounds();
    }

    private synchronized boolean tryInitialize() {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        String disp = System.getenv("DISPLAY");
        String wayland = System.getenv("WAYLAND_DISPLAY");
        if (!os.contains("linux") || disp == null || disp.isBlank() || (wayland != null && !wayland.isBlank())) {
            return false;
        }
        try {
            arena = Arena.ofShared();
            Linker linker = Linker.nativeLinker();
            SymbolLookup x11 = SymbolLookup.libraryLookup("libX11.so.6", arena);
            SymbolLookup xext = SymbolLookup.libraryLookup("libXext.so.6", arena);
            SymbolLookup libc = linker.defaultLookup();

            MethodHandle openDisplay = linker.downcallHandle(x11.find("XOpenDisplay").orElseThrow(),
                    FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS));
            MethodHandle defaultScreen = linker.downcallHandle(x11.find("XDefaultScreen").orElseThrow(),
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS));
            MethodHandle displayWidth = linker.downcallHandle(x11.find("XDisplayWidth").orElseThrow(),
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.JAVA_INT));
            MethodHandle displayHeight = linker.downcallHandle(x11.find("XDisplayHeight").orElseThrow(),
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.JAVA_INT));
            MethodHandle defaultRoot = linker.downcallHandle(x11.find("XDefaultRootWindow").orElseThrow(),
                    FunctionDescriptor.of(ValueLayout.JAVA_LONG, ValueLayout.ADDRESS));
            MethodHandle defaultVisual = linker.downcallHandle(x11.find("XDefaultVisual").orElseThrow(),
                    FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.JAVA_INT));
            MethodHandle defaultDepth = linker.downcallHandle(x11.find("XDefaultDepth").orElseThrow(),
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.JAVA_INT));
            MethodHandle shmQuery = linker.downcallHandle(xext.find("XShmQueryExtension").orElseThrow(),
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS));
            MethodHandle shmCreateImage = linker.downcallHandle(xext.find("XShmCreateImage").orElseThrow(),
                    FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS,
                            ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT));
            MethodHandle shmAttach = linker.downcallHandle(xext.find("XShmAttach").orElseThrow(),
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS));
            MethodHandle sync = linker.downcallHandle(x11.find("XSync").orElseThrow(),
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.JAVA_INT));
            shmGetImage = linker.downcallHandle(xext.find("XShmGetImage").orElseThrow(),
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.JAVA_LONG,
                            ValueLayout.ADDRESS, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.JAVA_LONG));
            shmDetach = linker.downcallHandle(xext.find("XShmDetach").orElseThrow(),
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS));
            destroyImage = linker.downcallHandle(x11.find("XDestroyImage").orElseThrow(),
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS));
            closeDisplay = linker.downcallHandle(x11.find("XCloseDisplay").orElseThrow(),
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS));
            MethodHandle shmget = linker.downcallHandle(libc.find("shmget").orElseThrow(),
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_INT,
                            ValueLayout.JAVA_LONG, ValueLayout.JAVA_INT));
            MethodHandle shmat = linker.downcallHandle(libc.find("shmat").orElseThrow(),
                    FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.JAVA_INT,
                            ValueLayout.ADDRESS, ValueLayout.JAVA_INT));
            shmdt = linker.downcallHandle(libc.find("shmdt").orElseThrow(),
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS));
            shmctl = linker.downcallHandle(libc.find("shmctl").orElseThrow(),
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_INT,
                            ValueLayout.JAVA_INT, ValueLayout.ADDRESS));

            display = (MemorySegment) openDisplay.invokeExact(MemorySegment.NULL);
            if (display.equals(MemorySegment.NULL) || (int) shmQuery.invokeExact(display) == 0) {
                closeQuietly();
                return false;
            }
            int screen = (int) defaultScreen.invokeExact(display);
            width = (int) displayWidth.invokeExact(display, screen);
            height = (int) displayHeight.invokeExact(display, screen);
            if (width <= 0 || height <= 0) {
                closeQuietly();
                return false;
            }
            rootWindow = (long) defaultRoot.invokeExact(display);
            MemorySegment visual = (MemorySegment) defaultVisual.invokeExact(display, screen);
            int depth = (int) defaultDepth.invokeExact(display, screen);

            shmInfo = arena.allocate(XSHM_SIZE, 8L);
            xImage = (MemorySegment) shmCreateImage.invokeExact(
                    display, visual, depth, Z_PIXMAP, MemorySegment.NULL, shmInfo, width, height);
            if (xImage.equals(MemorySegment.NULL)) {
                closeQuietly();
                return false;
            }
            MemorySegment imgView = xImage.reinterpret(64L);
            int bytesPerLine = imgView.get(ValueLayout.JAVA_INT_UNALIGNED, XIMAGE_BYTES_PER_LINE_OFFSET);
            if (bytesPerLine <= 0 || (long) bytesPerLine > Long.MAX_VALUE / height) {
                closeQuietly();
                return false;
            }
            long size = (long) bytesPerLine * height;
            shmId = (int) shmget.invokeExact(IPC_PRIVATE, size, IPC_CREAT | PERM_OWNER_RW);
            if (shmId < 0) {
                closeQuietly();
                return false;
            }
            shmAddr = (MemorySegment) shmat.invokeExact(shmId, MemorySegment.NULL, 0);
            if (shmAddr.address() == -1L) {
                closeQuietly();
                return false;
            }
            shmInfo.set(ValueLayout.JAVA_INT, XSHM_SHMID_OFFSET, shmId);
            shmInfo.set(ValueLayout.ADDRESS, XSHM_SHMADDR_OFFSET, shmAddr);
            shmInfo.set(ValueLayout.JAVA_INT, XSHM_READ_ONLY_OFFSET, 0);
            imgView.set(ValueLayout.ADDRESS, XIMAGE_DATA_OFFSET, shmAddr);
            xImage = imgView;
            int attached = (int) shmAttach.invokeExact(display, shmInfo);
            shmAttached = attached != 0;
            int ignored = (int) sync.invokeExact(display, 0);
            // Mark segment for automatic removal once detached or process exits.
            int rm = (int) shmctl.invokeExact(shmId, IPC_RMID, MemorySegment.NULL);
            if (!shmAttached || rm < 0 || ignored < 0) {
                closeQuietly();
                return false;
            }
            return true;
        } catch (Throwable ex) {
            closeQuietly();
            return false;
        }
    }

    @Override
    public synchronized void close() {
        if (!closed) {
            closed = true;
            closeQuietly();
        }
    }

    private void closeQuietly() {
        try {
            if (shmAttached && display != null && !display.equals(MemorySegment.NULL) && shmInfo != null && shmDetach != null) {
                int ignored = (int) shmDetach.invokeExact(display, shmInfo);
                if (ignored < 0) {
                    // Best-effort cleanup.
                }
            }
        } catch (Throwable ignored) {
            // Best-effort cleanup.
        }
        try {
            if (xImage != null && !xImage.equals(MemorySegment.NULL) && destroyImage != null) {
                // Prevent XDestroyImage from calling free() on SysV shared memory.
                xImage.set(ValueLayout.ADDRESS, XIMAGE_DATA_OFFSET, MemorySegment.NULL);
                int ignored = (int) destroyImage.invokeExact(xImage);
                if (ignored < 0) {
                    // Best-effort cleanup.
                }
            }
        } catch (Throwable ignored) {
            // Best-effort cleanup.
        }
        try {
            if (shmAddr != null && shmAddr.address() != -1L && shmdt != null) {
                int ignored = (int) shmdt.invokeExact(shmAddr);
                if (ignored < 0) {
                    // Best-effort cleanup.
                }
            }
        } catch (Throwable ignored) {
            // Best-effort cleanup.
        }
        try {
            if (shmId >= 0 && shmctl != null) {
                int ignored = (int) shmctl.invokeExact(shmId, IPC_RMID, MemorySegment.NULL);
                if (ignored < 0) {
                    // Best-effort cleanup.
                }
            }
        } catch (Throwable ignored) {
            // Best-effort cleanup.
        }
        try {
            if (display != null && !display.equals(MemorySegment.NULL) && closeDisplay != null) {
                int ignored = (int) closeDisplay.invokeExact(display);
                if (ignored < 0) {
                    // Best-effort cleanup.
                }
            }
        } catch (Throwable ignored) {
            // Best-effort cleanup.
        }
        if (arena != null) {
            try {
                arena.close();
            } catch (Throwable ignored) {
                // Best-effort cleanup.
            }
            arena = null;
        }
        shmId = -1;
        shmAttached = false;
        display = null;
        xImage = null;
        shmAddr = null;
    }
}
