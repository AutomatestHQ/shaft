package com.shaft.capture.desktop;

import org.jspecify.annotations.Nullable;

import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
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

    private @Nullable Arena arena;
    private @Nullable MemorySegment display;
    private @Nullable MemorySegment xImage;
    private @Nullable MemorySegment shmInfo;
    private @Nullable MemorySegment shmAddr;
    private int shmId = -1;
    private boolean shmAttached;
    private int width;
    private int height;
    private long rootWindow;
    private @Nullable MethodHandle shmGetImage;
    private @Nullable MethodHandle shmDetach;
    private @Nullable MethodHandle destroyImage;
    private @Nullable MethodHandle closeDisplay;
    private @Nullable MethodHandle shmdt;
    private @Nullable MethodHandle shmctl;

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
        BufferedImage img = captureXShmIfReady();
        if (img != null) {
            activeBackend = "xshm";
        } else {
            activeBackend = "robot-fallback";
            img = fallback.capture();
        }
        lastCaptureNanos.set(System.nanoTime() - start);
        return img;
    }

    private @Nullable BufferedImage captureXShmIfReady() {
        if (!nativeReady || closed || shmGetImage == null || display == null || xImage == null || shmAddr == null) {
            return null;
        }
        try {
            int ok = (int) shmGetImage.invokeExact(display, rootWindow, xImage, 0, 0, -1L);
            if (ok == 0) {
                return null;
            }
            return readShmFrame(xImage, shmAddr);
        } catch (Throwable ex) {
            nativeReady = false;
            return null;
        }
    }

    private BufferedImage readShmFrame(MemorySegment imgSeg, MemorySegment shmSeg) {
        int bytesPerLine = imgSeg.get(ValueLayout.JAVA_INT_UNALIGNED, XIMAGE_BYTES_PER_LINE_OFFSET);
        int bpp = imgSeg.get(ValueLayout.JAVA_INT_UNALIGNED, XIMAGE_BPP_OFFSET);
        long pixelCount = (long) width * height;
        if (bytesPerLine <= 0 || width <= 0 || height <= 0
                || (long) bytesPerLine > Long.MAX_VALUE / height || pixelCount > Integer.MAX_VALUE) {
            throw new IllegalStateException("Invalid XShm image stride/dimensions");
        }
        MemorySegment view = shmSeg.reinterpret((long) bytesPerLine * height);
        BufferedImage img = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        int[] dest = ((DataBufferInt) img.getRaster().getDataBuffer()).getData();
        copyPixels(view, dest, width, height, bpp, bytesPerLine);
        return img;
    }

    static void copyPixels(MemorySegment view, int[] dest, int width, int height, int bpp, int bytesPerLine) {
        if (bpp == 32 && bytesPerLine == width * 4) {
            view.asByteBuffer().order(ByteOrder.nativeOrder()).asIntBuffer().get(dest);
            return;
        }
        int stridePx = Math.max(1, bytesPerLine / 4);
        for (int y = 0; y < height; y++) {
            long rowOffset = (long) y * stridePx * 4L;
            for (int x = 0; x < width; x++) {
                dest[y * width + x] = view.get(ValueLayout.JAVA_INT_UNALIGNED, rowOffset + x * 4L);
            }
        }
    }

    @Override
    public synchronized Rectangle captureBounds() {
        return nativeReady && width > 0 && height > 0 ? new Rectangle(0, 0, width, height) : fallback.captureBounds();
    }

    private record InitHandles(
            MethodHandle openDisplay,
            MethodHandle defaultScreen,
            MethodHandle displayWidth,
            MethodHandle displayHeight,
            MethodHandle defaultRoot,
            MethodHandle defaultVisual,
            MethodHandle defaultDepth,
            MethodHandle shmQuery,
            MethodHandle shmCreateImage,
            MethodHandle shmAttach,
            MethodHandle sync,
            MethodHandle shmget,
            MethodHandle shmat) {
    }

    private static boolean isEligibleX11Session() {
        return isEligibleX11Session(
                System.getProperty("os.name", "").toLowerCase(Locale.ROOT),
                System.getenv("DISPLAY"),
                System.getenv("WAYLAND_DISPLAY"));
    }

    static boolean isEligibleX11Session(String osLower, @Nullable String disp, @Nullable String wayland) {
        return osLower.contains("linux") && disp != null && !disp.isBlank() && (wayland == null || wayland.isBlank());
    }

    // Owned by this AutoCloseable instance and closed deterministically in closeQuietly()/close().
    @SuppressWarnings("MustBeClosedChecker")
    private synchronized boolean tryInitialize() {
        if (!isEligibleX11Session()) {
            return false;
        }
        try {
            Arena shared = Arena.ofShared();
            arena = shared;
            InitHandles h = resolveHandles(shared);
            return initDisplayAndShm(shared, h);
        } catch (Throwable ex) {
            closeQuietly();
            return false;
        }
    }

    private InitHandles resolveHandles(Arena shared) {
        Linker linker = Linker.nativeLinker();
        SymbolLookup x11 = SymbolLookup.libraryLookup("libX11.so.6", shared);
        SymbolLookup xext = SymbolLookup.libraryLookup("libXext.so.6", shared);
        SymbolLookup libc = linker.defaultLookup();
        shmGetImage = downcall(linker, xext, "XShmGetImage", FunctionDescriptor.of(ValueLayout.JAVA_INT,
                ValueLayout.ADDRESS, ValueLayout.JAVA_LONG, ValueLayout.ADDRESS,
                ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.JAVA_LONG));
        shmDetach = downcall(linker, xext, "XShmDetach",
                FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS));
        destroyImage = downcall(linker, x11, "XDestroyImage",
                FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS));
        closeDisplay = downcall(linker, x11, "XCloseDisplay",
                FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS));
        shmdt = downcall(linker, libc, "shmdt", FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS));
        shmctl = downcall(linker, libc, "shmctl", FunctionDescriptor.of(ValueLayout.JAVA_INT,
                ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.ADDRESS));
        return new InitHandles(
                downcall(linker, x11, "XOpenDisplay", FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS)),
                downcall(linker, x11, "XDefaultScreen", FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS)),
                downcall(linker, x11, "XDisplayWidth", FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.JAVA_INT)),
                downcall(linker, x11, "XDisplayHeight", FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.JAVA_INT)),
                downcall(linker, x11, "XDefaultRootWindow", FunctionDescriptor.of(ValueLayout.JAVA_LONG, ValueLayout.ADDRESS)),
                downcall(linker, x11, "XDefaultVisual", FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.JAVA_INT)),
                downcall(linker, x11, "XDefaultDepth", FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.JAVA_INT)),
                downcall(linker, xext, "XShmQueryExtension", FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS)),
                downcall(linker, xext, "XShmCreateImage", FunctionDescriptor.of(ValueLayout.ADDRESS,
                        ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT,
                        ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT)),
                downcall(linker, xext, "XShmAttach", FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS)),
                downcall(linker, x11, "XSync", FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.JAVA_INT)),
                downcall(linker, libc, "shmget", FunctionDescriptor.of(ValueLayout.JAVA_INT,
                        ValueLayout.JAVA_INT, ValueLayout.JAVA_LONG, ValueLayout.JAVA_INT)),
                downcall(linker, libc, "shmat", FunctionDescriptor.of(ValueLayout.ADDRESS,
                        ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.JAVA_INT)));
    }

    private static MethodHandle downcall(Linker linker, SymbolLookup lib, String name, FunctionDescriptor desc) {
        return linker.downcallHandle(lib.find(name).orElseThrow(), desc);
    }

    private boolean initDisplayAndShm(Arena shared, InitHandles h) throws Throwable {
        MemorySegment dpy = (MemorySegment) h.openDisplay().invokeExact(MemorySegment.NULL);
        display = dpy;
        if (dpy.equals(MemorySegment.NULL) || (int) h.shmQuery().invokeExact(dpy) == 0) {
            closeQuietly();
            return false;
        }
        int screen = (int) h.defaultScreen().invokeExact(dpy);
        width = (int) h.displayWidth().invokeExact(dpy, screen);
        height = (int) h.displayHeight().invokeExact(dpy, screen);
        if (width <= 0 || height <= 0) {
            closeQuietly();
            return false;
        }
        rootWindow = (long) h.defaultRoot().invokeExact(dpy);
        MemorySegment visual = (MemorySegment) h.defaultVisual().invokeExact(dpy, screen);
        int depth = (int) h.defaultDepth().invokeExact(dpy, screen);
        return attachShmSegment(shared, h, dpy, visual, depth);
    }

    private boolean attachShmSegment(
            Arena shared, InitHandles h, MemorySegment dpy, MemorySegment visual, int depth) throws Throwable {
        MemorySegment info = shared.allocate(XSHM_SIZE, 8L);
        shmInfo = info;
        MemorySegment imgView = createShmImageView(h, dpy, visual, depth, info);
        if (imgView == null || !mapShmBuffer(h, imgView)) {
            closeQuietly();
            return false;
        }
        return finishShmAttach(h, dpy, info, imgView);
    }

    private @Nullable MemorySegment createShmImageView(
            InitHandles h, MemorySegment dpy, MemorySegment visual, int depth, MemorySegment info) throws Throwable {
        MemorySegment created = (MemorySegment) h.shmCreateImage().invokeExact(
                dpy, visual, depth, Z_PIXMAP, MemorySegment.NULL, info, width, height);
        xImage = created;
        if (created.equals(MemorySegment.NULL)) {
            return null;
        }
        MemorySegment imgView = created.reinterpret(64L);
        int bytesPerLine = imgView.get(ValueLayout.JAVA_INT_UNALIGNED, XIMAGE_BYTES_PER_LINE_OFFSET);
        return (bytesPerLine <= 0 || (long) bytesPerLine > Long.MAX_VALUE / height) ? null : imgView;
    }

    private boolean mapShmBuffer(InitHandles h, MemorySegment imgView) throws Throwable {
        int bytesPerLine = imgView.get(ValueLayout.JAVA_INT_UNALIGNED, XIMAGE_BYTES_PER_LINE_OFFSET);
        shmId = (int) h.shmget().invokeExact(IPC_PRIVATE, (long) bytesPerLine * height, IPC_CREAT | PERM_OWNER_RW);
        if (shmId < 0) {
            return false;
        }
        MemorySegment addr = (MemorySegment) h.shmat().invokeExact(shmId, MemorySegment.NULL, 0);
        shmAddr = addr;
        return addr.address() != -1L;
    }

    private boolean finishShmAttach(
            InitHandles h, MemorySegment dpy, MemorySegment info, MemorySegment imgView) throws Throwable {
        MemorySegment addr = shmAddr;
        if (addr == null) {
            closeQuietly();
            return false;
        }
        info.set(ValueLayout.JAVA_INT, XSHM_SHMID_OFFSET, shmId);
        info.set(ValueLayout.ADDRESS, XSHM_SHMADDR_OFFSET, addr);
        info.set(ValueLayout.JAVA_INT, XSHM_READ_ONLY_OFFSET, 0);
        imgView.set(ValueLayout.ADDRESS, XIMAGE_DATA_OFFSET, addr);
        xImage = imgView;
        shmAttached = ((int) h.shmAttach().invokeExact(dpy, info)) != 0;
        int synced = (int) h.sync().invokeExact(dpy, 0);
        int rm = shmctl == null ? -1 : (int) shmctl.invokeExact(shmId, IPC_RMID, MemorySegment.NULL);
        if (!shmAttached || rm < 0 || synced < 0) {
            closeQuietly();
            return false;
        }
        return true;
    }

    @Override
    public synchronized void close() {
        if (!closed) {
            closed = true;
            closeQuietly();
        }
    }

    private void closeQuietly() {
        runQuietly(this::detachShm);
        runQuietly(this::destroyXImage);
        runQuietly(this::detachAddr);
        runQuietly(this::removeShmId);
        runQuietly(this::closeXDisplay);
        runQuietly(this::closeArena);
        shmId = -1;
        shmAttached = false;
        display = null;
        xImage = null;
        shmAddr = null;
    }

    @FunctionalInterface
    interface CleanupAction {
        void run() throws Throwable;
    }

    static void runQuietly(CleanupAction action) {
        try {
            action.run();
        } catch (Throwable ignored) {
            // Best-effort cleanup.
        }
    }

    private void detachShm() throws Throwable {
        if (shmAttached && isValid(display) && shmInfo != null && shmDetach != null) {
            discardStatus((int) shmDetach.invokeExact(display, shmInfo));
        }
    }

    private void destroyXImage() throws Throwable {
        MemorySegment img = xImage;
        if (img != null && !img.equals(MemorySegment.NULL) && destroyImage != null) {
            // Prevent XDestroyImage from calling free() on SysV shared memory.
            img.set(ValueLayout.ADDRESS, XIMAGE_DATA_OFFSET, MemorySegment.NULL);
            discardStatus((int) destroyImage.invokeExact(img));
        }
    }

    private void detachAddr() throws Throwable {
        if (shmAddr != null && shmAddr.address() != -1L && shmdt != null) {
            discardStatus((int) shmdt.invokeExact(shmAddr));
        }
    }

    private void removeShmId() throws Throwable {
        if (shmId >= 0 && shmctl != null) {
            discardStatus((int) shmctl.invokeExact(shmId, IPC_RMID, MemorySegment.NULL));
        }
    }

    private void closeXDisplay() throws Throwable {
        if (isValid(display) && closeDisplay != null) {
            discardStatus((int) closeDisplay.invokeExact(display));
        }
    }

    static void discardStatus(int status) {
        if (status < 0) {
            // Best-effort cleanup.
        }
    }

    private void closeArena() {
        if (arena != null) {
            arena.close();
            arena = null;
        }
    }

    static boolean isValid(@Nullable MemorySegment seg) {
        return seg != null && !seg.equals(MemorySegment.NULL);
    }
}
