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
import java.util.Locale;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.logging.Logger;

/**
 * Native Windows Graphics Capture ({@code Direct3D11Capture} / {@code IGraphicsCaptureItemInterop})
 * and cached Win32 GDI DIBSection+WDA frame source using JDK 25 FFM ({@code d3d11.dll}/
 * {@code combase.dll}/{@code user32.dll}/{@code gdi32.dll}), supporting hardware HUD window
 * exclusion via {@code SetWindowDisplayAffinity(hwnd, WDA_EXCLUDEFROMCAPTURE)}.
 */
public final class WindowsNativeFrameSource implements DesktopFrameCapturer.FrameSource, AutoCloseable {
    /** Win32 flag excluding a window from desktop capture (Windows 10 2004+). */
    public static final int WDA_EXCLUDEFROMCAPTURE = 0x00000011;
    /** Runtime class name for Windows Graphics Capture item activation. */
    public static final String WGC_ITEM_CLASS = "Windows.Graphics.Capture.GraphicsCaptureItem";
    /** Runtime class name for Windows Graphics Capture Direct3D11 frame pool. */
    public static final String WGC_FRAME_POOL_CLASS = "Windows.Graphics.Capture.Direct3D11CaptureFramePool";
    private static final Logger LOG = Logger.getLogger(WindowsNativeFrameSource.class.getName());
    private static final long MAX_FRAME_BYTES = 256L * 1024L * 1024L;
    private static final int SM_XVIRTUALSCREEN = 76;
    private static final int SM_YVIRTUALSCREEN = 77;
    private static final int SM_CXVIRTUALSCREEN = 78;
    private static final int SM_CYVIRTUALSCREEN = 79;
    private static final int SRCCOPY = 0x00CC0020;
    private static final int DIB_RGB_COLORS = 0;
    private static final int BI_RGB = 0;
    private static final long BITMAPINFO_BYTES = 44L;
    private static final int RO_INIT_MULTITHREADED = 1;
    private static final int RPC_E_CHANGED_MODE = 0x80010106;

    @FunctionalInterface
    interface WgcCaptureDelegate {
        @Nullable BufferedImage tryCapture(Set<Long> excludedHwnds);
    }

    private record CaptureTelemetry(String backend, long durationNanos) {
    }

    private final DesktopFrameCapturer.FrameSource fallback;
    private final @Nullable WgcCaptureDelegate wgcDelegate;
    private final @Nullable Supplier<WindowsWgcSession> wgcSessionOpener;
    private final Supplier<GdiSession> sessionOpener;
    private final BooleanSupplier osCheck;
    private volatile Set<Long> excludedHwnds = Set.of();
    private volatile CaptureTelemetry lastTelemetry = new CaptureTelemetry("robot-fallback", -1L);
    private volatile String wgcDiagnostic = "uninitialized";
    private volatile boolean closed;
    private boolean wgcUnavailable;
    private @Nullable WindowsWgcSession wgcSession;
    private @Nullable GdiSession gdiSession;

    /** Creates a Windows native frame source with {@link RobotFrameSource} fallback. */
    public WindowsNativeFrameSource() {
        this(new RobotFrameSource(), Set.of());
    }

    /**
     * Creates a Windows native frame source with an explicit fallback.
     *
     * @param fallback fallback frame source
     */
    public WindowsNativeFrameSource(DesktopFrameCapturer.FrameSource fallback) {
        this(fallback, Set.of());
    }

    /**
     * Creates a Windows native frame source with an explicit fallback and HUD HWND exclusion set.
     *
     * @param fallback fallback frame source
     * @param excludedHwnds native Windows HWNDs excluded via {@code WDA_EXCLUDEFROMCAPTURE}
     */
    public WindowsNativeFrameSource(DesktopFrameCapturer.FrameSource fallback, Set<Long> excludedHwnds) {
        this(fallback, excludedHwnds, (WgcCaptureDelegate) null, WindowsWgcSession::openNative,
                WindowsNativeFrameSource::openGdiSession, WindowsNativeFrameSource::isWindows);
    }

    WindowsNativeFrameSource(
            DesktopFrameCapturer.FrameSource fallback,
            Set<Long> excludedHwnds,
            WgcCaptureDelegate wgcDelegate) {
        this(fallback, excludedHwnds, wgcDelegate, null,
                WindowsNativeFrameSource::openGdiSession, WindowsNativeFrameSource::isWindows);
    }

    WindowsNativeFrameSource(
            DesktopFrameCapturer.FrameSource fallback,
            Set<Long> excludedHwnds,
            WgcCaptureDelegate wgcDelegate,
            Supplier<GdiSession> sessionOpener,
            BooleanSupplier osCheck) {
        this(fallback, excludedHwnds, wgcDelegate, null, sessionOpener, osCheck);
    }

    WindowsNativeFrameSource(
            DesktopFrameCapturer.FrameSource fallback,
            Set<Long> excludedHwnds,
            Supplier<WindowsWgcSession> wgcSessionOpener,
            Supplier<GdiSession> sessionOpener,
            BooleanSupplier osCheck) {
        this(fallback, excludedHwnds, null, wgcSessionOpener, sessionOpener, osCheck);
    }

    private WindowsNativeFrameSource(
            DesktopFrameCapturer.FrameSource fallback,
            Set<Long> excludedHwnds,
            @Nullable WgcCaptureDelegate wgcDelegate,
            @Nullable Supplier<WindowsWgcSession> wgcSessionOpener,
            Supplier<GdiSession> sessionOpener,
            BooleanSupplier osCheck) {
        this.fallback = fallback;
        this.wgcDelegate = wgcDelegate;
        this.wgcSessionOpener = wgcSessionOpener;
        this.sessionOpener = sessionOpener;
        this.osCheck = osCheck;
        setExcludedWindowIds(excludedHwnds);
    }

    /**
     * Returns {@code true} when running on Windows.
     *
     * @return {@code true} on Windows hosts
     */
    public static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("win");
    }

    /**
     * Probes whether the Windows Graphics Capture ({@code Direct3D11CaptureFramePool} /
     * {@code combase.dll} + {@code d3d11.dll} + {@code user32.dll}) runtime symbols are present on
     * this Windows host.
     *
     * @return {@code true} when WGC FFM entrypoints resolve on Windows
     */
    public static boolean isWgcRuntimeAvailable() {
        if (!isWindows()) {
            return false;
        }
        try (Arena arena = Arena.ofConfined()) {
            return hasWgcRuntimeSymbols(
                    SymbolLookup.libraryLookup("d3d11", arena),
                    SymbolLookup.libraryLookup("combase", arena),
                    SymbolLookup.libraryLookup("user32", arena));
        } catch (Throwable ex) {
            return false;
        }
    }

    static boolean hasWgcRuntimeSymbols(SymbolLookup d3d11, SymbolLookup combase, SymbolLookup user32) {
        return hasAllSymbols(d3d11,
                        "D3D11CreateDevice", "CreateDirect3D11DeviceFromDXGIDevice")
                && hasAllSymbols(combase,
                        "RoInitialize", "RoUninitialize", "RoGetActivationFactory",
                        "WindowsCreateString", "WindowsDeleteString")
                && hasAllSymbols(user32,
                        "GetSystemMetrics", "MonitorFromPoint");
    }

    /**
     * Probes WinRT activation of {@code IGraphicsCaptureItemInterop} for {@link #WGC_ITEM_CLASS}
     * and returns the formatted {@code HRESULT} without throwing.
     *
     * @return {@code "not-windows"} off Windows, formatted {@code HRESULT} hex string on Windows,
     *         or {@code "error:<ExceptionSimpleName>"} if probing fails
     */
    public static String probeWgcActivationHresult() {
        if (!isWindows()) {
            return "not-windows";
        }
        try (Arena arena = Arena.ofConfined()) {
            return queryWgcFactoryHresult(arena);
        } catch (Throwable ex) {
            return "error:" + ex.getClass().getSimpleName();
        }
    }

    private static String queryWgcFactoryHresult(Arena arena) throws Throwable {
        Linker linker = Linker.nativeLinker();
        SymbolLookup combase = SymbolLookup.libraryLookup("combase", arena);
        MethodHandle roInit = downcall(linker, combase, "RoInitialize",
                FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_INT));
        MethodHandle roUninit = downcall(linker, combase, "RoUninitialize", FunctionDescriptor.ofVoid());
        MethodHandle createStr = downcall(linker, combase, "WindowsCreateString", FunctionDescriptor.of(
                ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.JAVA_INT, ValueLayout.ADDRESS));
        MethodHandle deleteStr = downcall(linker, combase, "WindowsDeleteString",
                FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS));
        MethodHandle getFactory = downcall(linker, combase, "RoGetActivationFactory", FunctionDescriptor.of(
                ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS));
        return runWgcActivationProbe(arena, roInit, roUninit, createStr, deleteStr, getFactory,
                comPtr -> releaseComObjectUnchecked(linker, comPtr));
    }

    static String runWgcActivationProbe(
            Arena arena,
            MethodHandle roInit,
            MethodHandle roUninit,
            MethodHandle createStr,
            MethodHandle deleteStr,
            MethodHandle getFactory,
            Consumer<MemorySegment> comReleaser) throws Throwable {
        int hrInit = (int) roInit.invokeExact(RO_INIT_MULTITHREADED);
        if (hrInit < 0 && hrInit != RPC_E_CHANGED_MODE) {
            return formatHresult(hrInit);
        }
        boolean shouldUninit = hrInit == 0 || hrInit == 1;
        try {
            return invokeWgcActivation(arena, createStr, deleteStr, getFactory, comReleaser);
        } finally {
            if (shouldUninit) {
                roUninit.invokeExact();
            }
        }
    }

    private static String invokeWgcActivation(
            Arena arena,
            MethodHandle createStr,
            MethodHandle deleteStr,
            MethodHandle getFactory,
            Consumer<MemorySegment> comReleaser) throws Throwable {
        char[] chars = WGC_ITEM_CLASS.toCharArray();
        MemorySegment className = arena.allocate((long) (chars.length + 1) * 2L, 2L);
        MemorySegment.copy(chars, 0, className, ValueLayout.JAVA_CHAR, 0L, chars.length);
        MemorySegment hstrOut = arena.allocate(ValueLayout.ADDRESS);
        int hrStr = (int) createStr.invokeExact(className, chars.length, hstrOut);
        if (hrStr < 0) {
            return formatHresult(hrStr);
        }
        MemorySegment hstr = hstrOut.get(ValueLayout.ADDRESS, 0L);
        try {
            MemorySegment iid = arena.allocate(16L, 4L);
            writeGuid(iid, 0x3628E81B, (short) 0x3CAC, (short) 0x4C60,
                    (byte) 0xB7, (byte) 0xF4, (byte) 0x23, (byte) 0xCE,
                    (byte) 0x0E, (byte) 0x0C, (byte) 0x33, (byte) 0x56);
            MemorySegment factoryOut = arena.allocate(ValueLayout.ADDRESS);
            factoryOut.set(ValueLayout.ADDRESS, 0L, MemorySegment.NULL);
            int hr = (int) getFactory.invokeExact(hstr, iid, factoryOut);
            MemorySegment factory = factoryOut.get(ValueLayout.ADDRESS, 0L);
            if (!factory.equals(MemorySegment.NULL)) {
                comReleaser.accept(factory);
            }
            return formatHresult(hr);
        } finally {
            ignoreWin32Status((int) deleteStr.invokeExact(hstr));
        }
    }

    private static void releaseComObjectUnchecked(Linker linker, MemorySegment comPtr) {
        try {
            releaseComObject(linker, comPtr);
        } catch (Throwable ex) {
            throw new IllegalStateException("COM Release failed", ex);
        }
    }

    private static void releaseComObject(Linker linker, MemorySegment comPtr) throws Throwable {
        long ptrSize = ValueLayout.ADDRESS.byteSize();
        MemorySegment vtable = comPtr.reinterpret(ptrSize).get(ValueLayout.ADDRESS, 0L);
        if (vtable.equals(MemorySegment.NULL)) {
            return;
        }
        MemorySegment releaseFn = vtable.reinterpret(ptrSize * 3L).get(ValueLayout.ADDRESS, ptrSize * 2L);
        if (releaseFn.equals(MemorySegment.NULL)) {
            return;
        }
        MethodHandle release = linker.downcallHandle(
                releaseFn, FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS));
        ignoreWin32Status((int) release.invokeExact(comPtr));
    }

    static String formatHresult(int hr) {
        return "0x" + String.format(Locale.ROOT, "%08X", hr);
    }

    static void writeGuid(MemorySegment seg, int d1, short d2, short d3, byte... d4) {
        if (d4.length != 8) {
            throw new IllegalArgumentException("GUID Data4 must contain exactly 8 bytes");
        }
        seg.set(ValueLayout.JAVA_INT_UNALIGNED, 0L, d1);
        seg.set(ValueLayout.JAVA_SHORT_UNALIGNED, 4L, d2);
        seg.set(ValueLayout.JAVA_SHORT_UNALIGNED, 6L, d3);
        MemorySegment.copy(d4, 0, seg, ValueLayout.JAVA_BYTE, 8L, 8);
    }

    static boolean hasAllSymbols(SymbolLookup lookup, String... names) {
        for (String name : names) {
            if (lookup.find(name).isEmpty()) {
                return false;
            }
        }
        return true;
    }

    /**
     * Updates the configured HUD HWNDs and applies {@code WDA_EXCLUDEFROMCAPTURE} on change
     * (avoiding per-frame native {@code user32.dll} lookups).
     *
     * @param hwnds native Windows HWNDs
     */
    public void setExcludedWindowIds(Set<Long> hwnds) {
        Set<Long> next = hwnds == null ? Set.of() : Set.copyOf(hwnds);
        if (!next.equals(this.excludedHwnds)) {
            this.excludedHwnds = next;
            if (!next.isEmpty()) {
                applyHudExclusions(next);
            }
        }
    }

    /**
     * Returns the configured HUD HWNDs excluded from capture.
     *
     * @return immutable HWND set
     */
    public Set<Long> excludedWindowIds() {
        return Set.copyOf(excludedHwnds);
    }

    /**
     * Applies {@code WDA_EXCLUDEFROMCAPTURE} to every non-zero HWND in {@code hwnds}.
     *
     * @param hwnds native Windows HWNDs
     * @return number of windows for which the OS applied hardware exclusion
     */
    public static int applyHudExclusions(Set<Long> hwnds) {
        if (hwnds == null || hwnds.isEmpty()) {
            return 0;
        }
        int applied = 0;
        for (Long hwnd : hwnds) {
            if (hwnd != null && excludeWindowFromCapture(hwnd)) {
                applied++;
            }
        }
        return applied;
    }

    /**
     * Returns the backend used on the most recent capture.
     *
     * @return backend label
     */
    public String backendName() {
        return lastTelemetry.backend();
    }

    /**
     * Returns the duration of the most recent capture in nanoseconds, or {@code -1}.
     *
     * @return capture duration in nanoseconds, or {@code -1} before first capture
     */
    public long lastCaptureNanos() {
        return lastTelemetry.durationNanos();
    }

    String wgcDiagnostic() {
        return wgcDiagnostic;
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

    static final class GdiSession {
        final Arena arena;
        final MethodHandle getSystemMetrics;
        final MethodHandle getDc;
        final MethodHandle releaseDc;
        final MethodHandle createCompatDc;
        final MethodHandle createDibSection;
        final MethodHandle selectObj;
        final MethodHandle bitBlt;
        final MethodHandle deleteObj;
        final MethodHandle deleteDc;
        final MemorySegment bmi;
        final MemorySegment ppvBits;
        MemorySegment screenDc = MemorySegment.NULL;
        MemorySegment memDc = MemorySegment.NULL;
        MemorySegment dibBmp = MemorySegment.NULL;
        MemorySegment oldObj = MemorySegment.NULL;
        MemorySegment dibBits = MemorySegment.NULL;
        int cachedWidth;
        int cachedHeight;

        GdiSession(
                Arena arena,
                MethodHandle getSystemMetrics,
                MethodHandle getDc,
                MethodHandle releaseDc,
                MethodHandle createCompatDc,
                MethodHandle createDibSection,
                MethodHandle selectObj,
                MethodHandle bitBlt,
                MethodHandle deleteObj,
                MethodHandle deleteDc) {
            this.arena = arena;
            this.getSystemMetrics = getSystemMetrics;
            this.getDc = getDc;
            this.releaseDc = releaseDc;
            this.createCompatDc = createCompatDc;
            this.createDibSection = createDibSection;
            this.selectObj = selectObj;
            this.bitBlt = bitBlt;
            this.deleteObj = deleteObj;
            this.deleteDc = deleteDc;
            this.bmi = arena.allocate(BITMAPINFO_BYTES, 4L);
            this.ppvBits = arena.allocate(ValueLayout.ADDRESS);
        }
    }

    @Override
    public synchronized BufferedImage capture() {
        long start = System.nanoTime();
        Set<Long> excluded = this.excludedHwnds;
        BufferedImage wgc = tryCaptureWgcInstance(excluded);
        BufferedImage gdi = (wgc == null && !closed && osCheck.getAsBoolean()) ? tryCaptureWin32() : null;
        String backend = selectBackendName(wgc != null, gdi != null);
        BufferedImage image = wgc != null ? wgc : (gdi != null ? gdi : fallback.capture());
        lastTelemetry = new CaptureTelemetry(backend, System.nanoTime() - start);
        return image;
    }

    /**
     * Releases any cached WGC/Win32 GDI handles and shared FFM arenas. Safe to call multiple times;
     * subsequent {@link #capture()} calls fall back cleanly without throwing.
     */
    @Override
    public synchronized void close() {
        if (!closed) {
            closed = true;
            try {
                closeWgcSession();
            } finally {
                closeGdiSession();
            }
        }
    }

    static String selectBackendName(boolean wgcCaptured, boolean gdiCaptured) {
        if (wgcCaptured) {
            return "wgc-d3d11";
        }
        return gdiCaptured ? "win32-gdi-wda" : "robot-fallback";
    }

    private @Nullable BufferedImage tryCaptureWgcInstance(Set<Long> excluded) {
        if (closed) {
            return null;
        }
        if (wgcDelegate != null) {
            return wgcDelegate.tryCapture(excluded);
        }
        if (wgcUnavailable || wgcSessionOpener == null) {
            return null;
        }
        if (!osCheck.getAsBoolean()) {
            wgcUnavailable = true;
            wgcDiagnostic = "not-windows";
            return null;
        }
        return captureFromWgcSession(wgcSessionOpener);
    }

    private @Nullable BufferedImage captureFromWgcSession(Supplier<WindowsWgcSession> opener) {
        try {
            if (wgcSession == null) {
                WindowsWgcSession opened = opener.get();
                wgcSession = opened;
                if (!opened.initialize()) {
                    wgcDiagnostic = opened.diagnostic();
                    wgcUnavailable = true;
                    closeWgcSession();
                    return null;
                }
                wgcDiagnostic = "ok";
            }
            BufferedImage frame = wgcSession.captureFrame();
            if (frame == null) {
                wgcDiagnostic = wgcSession.diagnostic();
                wgcUnavailable = true;
                closeWgcSession();
                return null;
            }
            return frame;
        } catch (Throwable ex) {
            wgcDiagnostic = "error:" + ex.getClass().getSimpleName();
            wgcUnavailable = true;
            closeWgcSession();
            return null;
        }
    }

    private void closeWgcSession() {
        WindowsWgcSession s = wgcSession;
        wgcSession = null;
        if (s != null) {
            s.close();
        }
    }

    private synchronized @Nullable BufferedImage tryCaptureWin32() {
        if (closed) {
            return null;
        }
        try {
            GdiSession session = ensureGdiSession();
            return captureGdiFrame(session);
        } catch (Throwable ex) {
            LOG.fine("Win32 GDI capture failed; falling back to RobotFrameSource: " + ex.getMessage());
            closeGdiSession();
            return null;
        }
    }

    private GdiSession ensureGdiSession() throws Throwable {
        GdiSession existing = gdiSession;
        if (existing != null) {
            return existing;
        }
        GdiSession created = sessionOpener.get();
        gdiSession = created;
        try {
            created.screenDc = requireHandle(
                    (MemorySegment) created.getDc.invokeExact(MemorySegment.NULL), "GetDC returned NULL");
            created.memDc = requireHandle(
                    (MemorySegment) created.createCompatDc.invokeExact(created.screenDc),
                    "CreateCompatibleDC returned NULL");
            return created;
        } catch (Throwable ex) {
            closeGdiSession();
            throw ex;
        }
    }

    // Owned by this AutoCloseable instance and closed deterministically in closeGdiSession()/close().
    @SuppressWarnings("MustBeClosedChecker")
    private static GdiSession openGdiSession() {
        Arena arena = Arena.ofShared();
        try {
            Linker linker = Linker.nativeLinker();
            SymbolLookup user32 = SymbolLookup.libraryLookup("user32", arena);
            SymbolLookup gdi32 = SymbolLookup.libraryLookup("gdi32", arena);
            var intTy = ValueLayout.JAVA_INT;
            var addrTy = ValueLayout.ADDRESS;
            return new GdiSession(
                    arena,
                    downcall(linker, user32, "GetSystemMetrics", FunctionDescriptor.of(intTy, intTy)),
                    downcall(linker, user32, "GetDC", FunctionDescriptor.of(addrTy, addrTy)),
                    downcall(linker, user32, "ReleaseDC", FunctionDescriptor.of(intTy, addrTy, addrTy)),
                    downcall(linker, gdi32, "CreateCompatibleDC", FunctionDescriptor.of(addrTy, addrTy)),
                    downcall(linker, gdi32, "CreateDIBSection",
                            FunctionDescriptor.of(addrTy, addrTy, addrTy, intTy, addrTy, addrTy, intTy)),
                    downcall(linker, gdi32, "SelectObject", FunctionDescriptor.of(addrTy, addrTy, addrTy)),
                    downcall(linker, gdi32, "BitBlt",
                            FunctionDescriptor.of(intTy, addrTy, intTy, intTy, intTy, intTy, addrTy, intTy, intTy, intTy)),
                    downcall(linker, gdi32, "DeleteObject", FunctionDescriptor.of(intTy, addrTy)),
                    downcall(linker, gdi32, "DeleteDC", FunctionDescriptor.of(intTy, addrTy)));
        } catch (Throwable ex) {
            arena.close();
            throw ex;
        }
    }

    private static @Nullable BufferedImage captureGdiFrame(GdiSession s) throws Throwable {
        int vx = (int) s.getSystemMetrics.invokeExact(SM_XVIRTUALSCREEN);
        int vy = (int) s.getSystemMetrics.invokeExact(SM_YVIRTUALSCREEN);
        int width = (int) s.getSystemMetrics.invokeExact(SM_CXVIRTUALSCREEN);
        int height = (int) s.getSystemMetrics.invokeExact(SM_CYVIRTUALSCREEN);
        if (!isAllowedFrameSize(width, height)) {
            LOG.fine("Win32 capture rejected screen dimensions " + width + "x" + height);
            return null;
        }
        if (s.dibBmp.equals(MemorySegment.NULL) || needsDibResize(s.cachedWidth, s.cachedHeight, width, height)) {
            ensureDibSection(s, width, height);
        }
        if ((int) s.bitBlt.invokeExact(s.memDc, 0, 0, width, height, s.screenDc, vx, vy, SRCCOPY) == 0) {
            throw new IllegalStateException("BitBlt failed");
        }
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        int[] dest = ((DataBufferInt) image.getRaster().getDataBuffer()).getData();
        copyDibPixels(s.dibBits, dest, width, height);
        return image;
    }

    private static void ensureDibSection(GdiSession s, int width, int height) throws Throwable {
        releaseDibSection(s);
        buildTopDownBmiHeader(s.bmi, width, height);
        s.ppvBits.set(ValueLayout.ADDRESS, 0L, MemorySegment.NULL);
        MemorySegment bmp = requireHandle((MemorySegment) s.createDibSection.invokeExact(
                s.screenDc, s.bmi, DIB_RGB_COLORS, s.ppvBits, MemorySegment.NULL, 0),
                "CreateDIBSection returned NULL");
        s.dibBmp = bmp;
        MemorySegment prevObj = (MemorySegment) s.selectObj.invokeExact(s.memDc, bmp);
        if (!isUsableHandle(prevObj)) {
            deleteIfValid(s.deleteObj, bmp);
            s.dibBmp = MemorySegment.NULL;
            throw new IllegalStateException("SelectObject failed for DIB section");
        }
        s.oldObj = prevObj;
        MemorySegment rawBits = requireHandle(s.ppvBits.get(ValueLayout.ADDRESS, 0L),
                "CreateDIBSection returned NULL pixel buffer");
        s.dibBits = rawBits.reinterpret((long) width * height * 4L);
        s.cachedWidth = width;
        s.cachedHeight = height;
    }

    static boolean needsDibResize(int cachedW, int cachedH, int width, int height) {
        return cachedW <= 0 || cachedH <= 0 || cachedW != width || cachedH != height;
    }

    static void buildTopDownBmiHeader(MemorySegment bmi, int width, int height) {
        bmi.fill((byte) 0);
        bmi.set(ValueLayout.JAVA_INT, 0L, 40);
        bmi.set(ValueLayout.JAVA_INT, 4L, width);
        bmi.set(ValueLayout.JAVA_INT, 8L, -height);
        bmi.set(ValueLayout.JAVA_SHORT, 12L, (short) 1);
        bmi.set(ValueLayout.JAVA_SHORT, 14L, (short) 32);
        bmi.set(ValueLayout.JAVA_INT, 16L, BI_RGB);
    }

    static void copyDibPixels(MemorySegment pixels, int[] dest, int width, int height) {
        if (!isAllowedFrameSize(width, height)) {
            throw new IllegalArgumentException("Invalid DIB frame size: " + width + "x" + height);
        }
        int count = width * height;
        if (dest.length < count) {
            throw new IllegalArgumentException("Destination buffer too small: " + dest.length + " < " + count);
        }
        MemorySegment.copy(pixels, ValueLayout.JAVA_INT_UNALIGNED, 0L, dest, 0, count);
    }

    private void closeGdiSession() {
        GdiSession s = gdiSession;
        gdiSession = null;
        if (s == null) {
            return;
        }
        try {
            releaseDibSection(s);
            deleteIfValid(s.deleteDc, s.memDc);
            s.memDc = MemorySegment.NULL;
            if (!s.screenDc.equals(MemorySegment.NULL)) {
                ignoreWin32Status((int) s.releaseDc.invokeExact(MemorySegment.NULL, s.screenDc));
                s.screenDc = MemorySegment.NULL;
            }
        } catch (Throwable ignored) {
            // Best-effort cleanup.
        } finally {
            s.arena.close();
        }
    }

    private static void releaseDibSection(GdiSession s) throws Throwable {
        if (!s.memDc.equals(MemorySegment.NULL) && isUsableHandle(s.oldObj)) {
            MemorySegment prev = (MemorySegment) s.selectObj.invokeExact(s.memDc, s.oldObj);
            ignoreWin32Status(prev.equals(MemorySegment.NULL) ? 0 : 1);
            s.oldObj = MemorySegment.NULL;
        }
        deleteIfValid(s.deleteObj, s.dibBmp);
        s.dibBmp = MemorySegment.NULL;
        s.dibBits = MemorySegment.NULL;
        s.cachedWidth = 0;
        s.cachedHeight = 0;
    }

    private static boolean isUsableHandle(MemorySegment handle) {
        return !handle.equals(MemorySegment.NULL) && handle.address() != -1L;
    }

    static boolean isAllowedFrameSize(int width, int height) {
        if (width <= 0 || height <= 0) {
            return false;
        }
        long pixels = (long) width * height;
        return pixels <= Integer.MAX_VALUE && pixels <= MAX_FRAME_BYTES / 4L;
    }

    private static MethodHandle downcall(Linker linker, SymbolLookup lib, String name, FunctionDescriptor desc) {
        return linker.downcallHandle(lib.find(name).orElseThrow(), desc);
    }

    private static void deleteIfValid(MethodHandle deleter, MemorySegment handle) throws Throwable {
        if (!handle.equals(MemorySegment.NULL)) {
            ignoreWin32Status((int) deleter.invokeExact(handle));
        }
    }

    private static void ignoreWin32Status(int status) {
        if (status == 0) {
            // Best-effort cleanup.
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
        if (!osCheck.getAsBoolean()) {
            return fallback.captureBounds();
        }
        Rectangle cached = captureBoundsFromSession();
        if (cached != null) {
            return cached;
        }
        try (Arena arena = Arena.ofConfined()) {
            Linker linker = Linker.nativeLinker();
            SymbolLookup user32 = SymbolLookup.libraryLookup("user32", arena);
            MethodHandle gsm = downcall(linker, user32, "GetSystemMetrics",
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_INT));
            Rectangle rect = readVirtualScreenBounds(gsm);
            return rect != null ? rect : fallback.captureBounds();
        } catch (Throwable ex) {
            LOG.fine("Win32 bounds lookup failed; using fallback: " + ex.getMessage());
            return fallback.captureBounds();
        }
    }

    private synchronized @Nullable Rectangle captureBoundsFromSession() {
        GdiSession s = gdiSession;
        if (closed || s == null) {
            return null;
        }
        try {
            return readVirtualScreenBounds(s.getSystemMetrics);
        } catch (Throwable ex) {
            return null;
        }
    }

    private static @Nullable Rectangle readVirtualScreenBounds(MethodHandle gsm) throws Throwable {
        int vx = (int) gsm.invokeExact(SM_XVIRTUALSCREEN);
        int vy = (int) gsm.invokeExact(SM_YVIRTUALSCREEN);
        int w = (int) gsm.invokeExact(SM_CXVIRTUALSCREEN);
        int h = (int) gsm.invokeExact(SM_CYVIRTUALSCREEN);
        return (w > 0 && h > 0) ? new Rectangle(vx, vy, w, h) : null;
    }
}
