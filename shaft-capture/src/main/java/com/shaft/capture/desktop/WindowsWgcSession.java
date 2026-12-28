package com.shaft.capture.desktop;

import org.jspecify.annotations.Nullable;

import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemoryLayout;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.StructLayout;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Pure JDK 25 FFM Windows Graphics Capture ({@code Direct3D11CaptureFramePool}) session with
 * D3D11 staging-texture CPU readback and cached COM vtable downcalls. Zero JNI, zero external deps.
 */
final class WindowsWgcSession implements AutoCloseable {
    static final long MAX_FRAME_BYTES = 256L * 1024L * 1024L;
    static final int D3D_DRIVER_TYPE_HARDWARE = 1;
    static final int D3D_DRIVER_TYPE_WARP = 5;
    static final int D3D11_CREATE_DEVICE_BGRA_SUPPORT = 0x20;
    static final int D3D11_SDK_VERSION = 7;
    static final int DXGI_FORMAT_B8G8R8A8_UNORM = 87;
    static final int D3D11_USAGE_STAGING = 3;
    static final int D3D11_CPU_ACCESS_READ = 0x20000;
    static final int D3D11_MAP_READ = 1;
    static final int MONITOR_DEFAULTTOPRIMARY = 1;
    static final int SM_CMONITORS = 80;
    static final int RO_INIT_MULTITHREADED = 1;
    static final int RPC_E_CHANGED_MODE = 0x80010106;
    static final int FRAME_POOL_BUFFERS = 2;
    static final int MAX_DRAIN_FRAMES = 4;
    static final long DEFAULT_INITIAL_FRAME_TIMEOUT_MS = 500L;

    static final StructLayout SIZE_INT32 = MemoryLayout.structLayout(
            ValueLayout.JAVA_INT.withName("width"),
            ValueLayout.JAVA_INT.withName("height"));
    static final StructLayout POINT_LAYOUT = MemoryLayout.structLayout(
            ValueLayout.JAVA_INT.withName("x"),
            ValueLayout.JAVA_INT.withName("y"));
    static final long D3D11_TEXTURE2D_DESC_BYTES = 44L;
    static final StructLayout D3D11_MAPPED_SUBRESOURCE = MemoryLayout.structLayout(
            ValueLayout.ADDRESS.withName("pData"),
            ValueLayout.JAVA_INT.withName("rowPitch"),
            ValueLayout.JAVA_INT.withName("depthPitch"));

    private static final int DESC_WIDTH_OFFSET = 0;
    private static final int DESC_HEIGHT_OFFSET = 4;
    private static final int DESC_MIP_LEVELS_OFFSET = 8;
    private static final int DESC_ARRAY_SIZE_OFFSET = 12;
    private static final int DESC_FORMAT_OFFSET = 16;
    private static final int DESC_SAMPLE_COUNT_OFFSET = 20;
    private static final int DESC_SAMPLE_QUALITY_OFFSET = 24;
    private static final int DESC_USAGE_OFFSET = 28;
    private static final int DESC_BIND_FLAGS_OFFSET = 32;
    private static final int DESC_CPU_ACCESS_OFFSET = 36;
    private static final int DESC_MISC_FLAGS_OFFSET = 40;

    private static final int SLOT_IUNKNOWN_QI = 0;
    private static final int SLOT_IUNKNOWN_RELEASE = 2;
    private static final int SLOT_INTEROP_CREATE_FOR_MONITOR = 4;
    private static final int SLOT_CAPTURE_ITEM_GET_SIZE = 7;
    private static final int SLOT_POOL_STATICS2_CREATE_FREE_THREADED = 6;
    private static final int SLOT_POOL_RECREATE = 6;
    private static final int SLOT_POOL_TRY_GET_NEXT_FRAME = 7;
    private static final int SLOT_POOL_CREATE_SESSION = 10;
    private static final int SLOT_SESSION_START_CAPTURE = 6;
    private static final int SLOT_FRAME_GET_SURFACE = 6;
    private static final int SLOT_FRAME_GET_CONTENT_SIZE = 8;
    private static final int SLOT_DXGI_ACCESS_GET_INTERFACE = 3;
    private static final int SLOT_TEX2D_GET_DESC = 10;
    private static final int SLOT_CLOSABLE_CLOSE = 6;
    private static final int SLOT_D3D11_DEVICE_CREATE_TEX2D = 5;
    private static final int SLOT_D3D11_CTX_MAP = 14;
    private static final int SLOT_D3D11_CTX_UNMAP = 15;
    private static final int SLOT_D3D11_CTX_COPY_RESOURCE = 47;

    interface WgcOps {
        int getSystemMetrics(int index) throws Throwable;

        int roInitialize(int initType) throws Throwable;

        void roUninitialize() throws Throwable;

        int d3d11CreateDevice(
                int driverType, int flags, int sdkVersion,
                MemorySegment ppDevice, MemorySegment ppContext) throws Throwable;

        int createDirect3D11DeviceFromDxgiDevice(
                MemorySegment dxgiDevice, MemorySegment ppInspectable) throws Throwable;

        MemorySegment monitorFromPoint(int x, int y, int flags) throws Throwable;

        int getActivationFactory(
                String runtimeClass, MemorySegment iid, MemorySegment ppFactory) throws Throwable;

        int queryInterface(MemorySegment comPtr, MemorySegment iid, MemorySegment ppOut) throws Throwable;

        void releaseCom(MemorySegment comPtr) throws Throwable;

        int closeClosable(MemorySegment comPtr, MemorySegment iidClosable) throws Throwable;

        int createForMonitor(
                MemorySegment interop, MemorySegment hMonitor, MemorySegment iid, MemorySegment ppItem)
                throws Throwable;

        int getCaptureItemSize(MemorySegment item, MemorySegment sizeOut) throws Throwable;

        int createFreeThreadedPool(
                MemorySegment statics2, MemorySegment d3dWinrtDevice,
                int pixelFormat, int numBuffers, int width, int height,
                MemorySegment ppPool) throws Throwable;

        int recreatePool(
                MemorySegment pool, MemorySegment d3dWinrtDevice,
                int pixelFormat, int numBuffers, int width, int height) throws Throwable;

        int createCaptureSession(
                MemorySegment pool, MemorySegment item, MemorySegment ppSession) throws Throwable;

        int startCapture(MemorySegment session) throws Throwable;

        int tryGetNextFrame(MemorySegment pool, MemorySegment ppFrame) throws Throwable;

        int getFrameSurface(MemorySegment frame, MemorySegment ppSurface) throws Throwable;

        int getFrameContentSize(MemorySegment frame, MemorySegment sizeOut) throws Throwable;

        int getDxgiInterface(
                MemorySegment access, MemorySegment iid, MemorySegment ppOut) throws Throwable;

        void getTexture2DDesc(MemorySegment tex, MemorySegment descOut) throws Throwable;

        int createTexture2D(
                MemorySegment device, MemorySegment desc, MemorySegment ppTex) throws Throwable;

        void copyResource(MemorySegment ctx, MemorySegment dst, MemorySegment src) throws Throwable;

        int mapResource(
                MemorySegment ctx, MemorySegment res, int subresource, int mapType,
                int mapFlags, MemorySegment mappedOut) throws Throwable;

        void unmapResource(MemorySegment ctx, MemorySegment res, int subresource) throws Throwable;
    }

    private static final long MAPPED_ROW_PITCH_OFFSET =
            D3D11_MAPPED_SUBRESOURCE.byteOffset(MemoryLayout.PathElement.groupElement("rowPitch"));
    private static final long COM_CLOSE_TIMEOUT_NANOS = TimeUnit.SECONDS.toNanos(5L);

    private final @Nullable Arena arena;
    private final boolean ownsArena;
    private final @Nullable WgcOps ops;
    private final long initialFrameTimeoutMs;
    private final @Nullable MemorySegment iidDxgiDevice;
    private final @Nullable MemorySegment iidDirect3DDevice;
    private final @Nullable MemorySegment iidCaptureItemInterop;
    private final @Nullable MemorySegment iidCaptureItem;
    private final @Nullable MemorySegment iidFramePoolStatics2;
    private final @Nullable MemorySegment iidDxgiInterfaceAccess;
    private final @Nullable MemorySegment iidTexture2D;
    private final @Nullable MemorySegment iidClosable;
    private final @Nullable MemorySegment ptrOut;
    private final @Nullable MemorySegment ptrOut2;
    private final @Nullable MemorySegment sizeBuf;
    private final @Nullable MemorySegment frameDescBuf;
    private final @Nullable MemorySegment stagingDescBuf;
    private final @Nullable MemorySegment mappedBuf;

    private final Object sessionLock = new Object();
    private volatile String diagnostic;
    private @Nullable ExecutorService comExecutor;
    private final long comCloseTimeoutNanos;
    private boolean ownsRoInit;
    private @Nullable Thread roInitThread;
    private boolean lastPollFailed;
    private volatile boolean initialized;
    private volatile boolean closed;
    private volatile boolean hasStagingFrame;
    private int poolWidth;
    private int poolHeight;
    private int pendingPoolWidth;
    private int pendingPoolHeight;
    private int stagingWidth;
    private int stagingHeight;
    private int stagingFormat;

    private MemorySegment d3dDevice = MemorySegment.NULL;
    private MemorySegment d3dContext = MemorySegment.NULL;
    private MemorySegment d3dWinrtDev = MemorySegment.NULL;
    private MemorySegment captureItem = MemorySegment.NULL;
    private MemorySegment framePool = MemorySegment.NULL;
    private MemorySegment captureSession = MemorySegment.NULL;
    private MemorySegment stagingTex = MemorySegment.NULL;

    WindowsWgcSession(@Nullable Arena arena, @Nullable WgcOps ops, long initialFrameTimeoutMs) {
        this(arena, false, ops, initialFrameTimeoutMs, "uninitialized");
    }

    WindowsWgcSession(
            @Nullable Arena arena,
            boolean ownsArena,
            @Nullable WgcOps ops,
            long initialFrameTimeoutMs,
            String initialDiagnostic) {
        this(arena, ownsArena, ops, initialFrameTimeoutMs, initialDiagnostic, COM_CLOSE_TIMEOUT_NANOS);
    }

    WindowsWgcSession(
            @Nullable Arena arena,
            boolean ownsArena,
            @Nullable WgcOps ops,
            long initialFrameTimeoutMs,
            String initialDiagnostic,
            long comCloseTimeoutNanos) {
        this.arena = arena;
        this.ownsArena = ownsArena;
        this.ops = ops;
        this.initialFrameTimeoutMs = Math.max(0L, initialFrameTimeoutMs);
        this.comCloseTimeoutNanos = Math.max(1L, comCloseTimeoutNanos);
        this.diagnostic = initialDiagnostic;
        if (arena == null) {
            this.iidDxgiDevice = null;
            this.iidDirect3DDevice = null;
            this.iidCaptureItemInterop = null;
            this.iidCaptureItem = null;
            this.iidFramePoolStatics2 = null;
            this.iidDxgiInterfaceAccess = null;
            this.iidTexture2D = null;
            this.iidClosable = null;
            this.ptrOut = null;
            this.ptrOut2 = null;
            this.sizeBuf = null;
            this.frameDescBuf = null;
            this.stagingDescBuf = null;
            this.mappedBuf = null;
            return;
        }
        this.iidDxgiDevice = allocGuid(arena, 0x54EC77FA, (short) 0x1377, (short) 0x44E6,
                (byte) 0x8C, (byte) 0x32, (byte) 0x88, (byte) 0xFD,
                (byte) 0x5F, (byte) 0x44, (byte) 0xC8, (byte) 0x4C);
        this.iidDirect3DDevice = allocGuid(arena, 0xA37624AB, (short) 0x8D5F, (short) 0x4650,
                (byte) 0x9D, (byte) 0x3E, (byte) 0x9E, (byte) 0xAE,
                (byte) 0x3D, (byte) 0x9B, (byte) 0xC6, (byte) 0x70);
        this.iidCaptureItemInterop = allocGuid(arena, 0x3628E81B, (short) 0x3CAC, (short) 0x4C60,
                (byte) 0xB7, (byte) 0xF4, (byte) 0x23, (byte) 0xCE,
                (byte) 0x0E, (byte) 0x0C, (byte) 0x33, (byte) 0x56);
        this.iidCaptureItem = allocGuid(arena, 0x79C3F95B, (short) 0x31F7, (short) 0x4EC2,
                (byte) 0xA4, (byte) 0x64, (byte) 0x63, (byte) 0x2E,
                (byte) 0xF5, (byte) 0xD3, (byte) 0x07, (byte) 0x60);
        this.iidFramePoolStatics2 = allocGuid(arena, 0x589B103F, (short) 0x6BBC, (short) 0x5DF5,
                (byte) 0xA9, (byte) 0x91, (byte) 0x02, (byte) 0xE2,
                (byte) 0x8B, (byte) 0x3B, (byte) 0x66, (byte) 0xD5);
        this.iidDxgiInterfaceAccess = allocGuid(arena, 0xA9B3D012, (short) 0x3DF2, (short) 0x4EE3,
                (byte) 0xB8, (byte) 0xD1, (byte) 0x86, (byte) 0x95,
                (byte) 0xF4, (byte) 0x57, (byte) 0xD3, (byte) 0xC1);
        this.iidTexture2D = allocGuid(arena, 0x6F15AAF2, (short) 0xD208, (short) 0x4E89,
                (byte) 0x9A, (byte) 0xB4, (byte) 0x48, (byte) 0x95,
                (byte) 0x35, (byte) 0xD3, (byte) 0x4F, (byte) 0x9C);
        this.iidClosable = allocGuid(arena, 0x30D5A829, (short) 0x7FA4, (short) 0x4026,
                (byte) 0x83, (byte) 0xBB, (byte) 0xD7, (byte) 0x5B,
                (byte) 0xAE, (byte) 0x4E, (byte) 0xA9, (byte) 0x9E);
        this.ptrOut = arena.allocate(ValueLayout.ADDRESS);
        this.ptrOut2 = arena.allocate(ValueLayout.ADDRESS);
        this.sizeBuf = arena.allocate(SIZE_INT32);
        this.frameDescBuf = arena.allocate(D3D11_TEXTURE2D_DESC_BYTES, 4L);
        this.stagingDescBuf = arena.allocate(D3D11_TEXTURE2D_DESC_BYTES, 4L);
        this.mappedBuf = arena.allocate(D3D11_MAPPED_SUBRESOURCE);
    }

    /** Opens a native Windows Graphics Capture session on Windows; returns diagnostic stub elsewhere. */
    static WindowsWgcSession openNative() {
        if (!WindowsNativeFrameSource.isWindows()) {
            return new WindowsWgcSession(null, false, null, DEFAULT_INITIAL_FRAME_TIMEOUT_MS, "not-windows");
        }
        Arena shared = createSharedArena();
        try {
            NativeWgcOps nativeOps = NativeWgcOps.load(shared);
            return new WindowsWgcSession(shared, true, nativeOps, DEFAULT_INITIAL_FRAME_TIMEOUT_MS, "pending");
        } catch (Throwable ex) {
            shared.close();
            return new WindowsWgcSession(null, false, null, DEFAULT_INITIAL_FRAME_TIMEOUT_MS,
                    "load-failed:" + ex.getClass().getSimpleName());
        }
    }

    // Owned by WindowsWgcSession and closed deterministically in close().
    @SuppressWarnings("MustBeClosedChecker")
    private static Arena createSharedArena() {
        return Arena.ofShared();
    }

    String diagnostic() {
        return diagnostic;
    }

    boolean initialize() {
        synchronized (sessionLock) {
            if (closed || ops == null) {
                return false;
            }
            if (initialized) {
                return true;
            }
            if (Thread.currentThread().isInterrupted()) {
                diagnostic = "init-interrupted";
                close();
                return false;
            }
            WgcOps wgcOps = this.ops;
            comExecutor = createComExecutor();
            AtomicBoolean cancelled = new AtomicBoolean();
            Boolean ok = runOnComThread(
                    cancelled,
                    flag -> initializeOnComThread(wgcOps, flag),
                    () -> "init-interrupted",
                    "init-error:");
            if (!Boolean.TRUE.equals(ok)) {
                close();
                if (cancelled.get()) {
                    diagnostic = "init-interrupted";
                }
                return false;
            }
            return true;
        }
    }

    private boolean initializeOnComThread(WgcOps wgcOps, AtomicBoolean cancelled) {
        try {
            if (!checkSingleMonitor(wgcOps) || !initWinrt(wgcOps) || !initD3d11Devices(wgcOps)
                    || !initCaptureItem(wgcOps) || !initFramePoolAndSession(wgcOps)) {
                releaseResourcesOnComThread(wgcOps);
                return false;
            }
            if (closed || cancelled.get()) {
                releaseResourcesOnComThread(wgcOps);
                return false;
            }
            initialized = true;
            diagnostic = "ok";
            return true;
        } catch (Throwable ex) {
            if (!closed && !cancelled.get()) {
                diagnostic = "init-error:" + ex.getClass().getSimpleName();
            }
            releaseResourcesOnComThread(wgcOps);
            return false;
        }
    }

    private static ExecutorService createComExecutor() {
        return Executors.newSingleThreadExecutor(runnable -> {
            Thread thread = new Thread(runnable, "shaft-wgc-com");
            thread.setDaemon(true);
            return thread;
        });
    }

    private <T> @Nullable T runOnComThread(
            AtomicBoolean cancelled,
            Function<AtomicBoolean, T> task,
            Supplier<String> interruptDiagnostic,
            String errorPrefix) {
        ExecutorService executor = this.comExecutor;
        if (executor == null) {
            return null;
        }
        if (Thread.currentThread().isInterrupted()) {
            cancelled.set(true);
            diagnostic = interruptDiagnostic.get();
            return null;
        }
        Future<T> future = executor.submit(() -> task.apply(cancelled));
        try {
            return future.get();
        } catch (InterruptedException ex) {
            cancelled.set(true);
            future.cancel(true);
            Thread.currentThread().interrupt();
            diagnostic = interruptDiagnostic.get();
            return null;
        } catch (ExecutionException ex) {
            Throwable cause = ex.getCause() != null ? ex.getCause() : ex;
            diagnostic = errorPrefix + cause.getClass().getSimpleName();
            return null;
        }
    }

    private boolean checkSingleMonitor(WgcOps wgcOps) throws Throwable {
        if (wgcOps.getSystemMetrics(SM_CMONITORS) > 1) {
            diagnostic = "multi-monitor-fallback-gdi";
            return false;
        }
        return true;
    }

    private boolean initWinrt(WgcOps wgcOps) throws Throwable {
        int hr = wgcOps.roInitialize(RO_INIT_MULTITHREADED);
        if (hr < 0 && hr != RPC_E_CHANGED_MODE) {
            diagnostic = "ro-init-failed:" + WindowsNativeFrameSource.formatHresult(hr);
            return false;
        }
        ownsRoInit = (hr == 0 || hr == 1);
        roInitThread = ownsRoInit ? Thread.currentThread() : null;
        return true;
    }

    private boolean initD3d11Devices(WgcOps wgcOps) throws Throwable {
        int hr = createDeviceWithFallback(wgcOps);
        if (hr < 0) {
            diagnostic = "d3d11-create-failed:" + WindowsNativeFrameSource.formatHresult(hr);
            return false;
        }
        MemorySegment dxgiDev = MemorySegment.NULL;
        MemorySegment inspectable = MemorySegment.NULL;
        try {
            dxgiDev = queryRequired(wgcOps, d3dDevice, requireSeg(iidDxgiDevice), "qi-dxgi-device-failed");
            if (dxgiDev.equals(MemorySegment.NULL)) {
                return false;
            }
            inspectable = createWinrtDevice(wgcOps, dxgiDev);
            if (inspectable.equals(MemorySegment.NULL)) {
                return false;
            }
            d3dWinrtDev = queryRequired(wgcOps, inspectable, requireSeg(iidDirect3DDevice), "qi-d3d-winrt-failed");
            return !d3dWinrtDev.equals(MemorySegment.NULL);
        } finally {
            safeRelease(wgcOps, inspectable);
            safeRelease(wgcOps, dxgiDev);
        }
    }

    private int createDeviceWithFallback(WgcOps wgcOps) throws Throwable {
        MemorySegment devSlot = requireSeg(ptrOut);
        MemorySegment ctxSlot = requireSeg(ptrOut2);
        devSlot.set(ValueLayout.ADDRESS, 0L, MemorySegment.NULL);
        ctxSlot.set(ValueLayout.ADDRESS, 0L, MemorySegment.NULL);
        int hr = wgcOps.d3d11CreateDevice(
                D3D_DRIVER_TYPE_HARDWARE, D3D11_CREATE_DEVICE_BGRA_SUPPORT, D3D11_SDK_VERSION, devSlot, ctxSlot);
        if (hr < 0) {
            safeRelease(wgcOps, ctxSlot.get(ValueLayout.ADDRESS, 0L));
            safeRelease(wgcOps, devSlot.get(ValueLayout.ADDRESS, 0L));
            devSlot.set(ValueLayout.ADDRESS, 0L, MemorySegment.NULL);
            ctxSlot.set(ValueLayout.ADDRESS, 0L, MemorySegment.NULL);
            hr = wgcOps.d3d11CreateDevice(
                    D3D_DRIVER_TYPE_WARP, D3D11_CREATE_DEVICE_BGRA_SUPPORT, D3D11_SDK_VERSION, devSlot, ctxSlot);
        }
        MemorySegment dev = devSlot.get(ValueLayout.ADDRESS, 0L);
        MemorySegment ctx = ctxSlot.get(ValueLayout.ADDRESS, 0L);
        if (hr < 0 || dev.equals(MemorySegment.NULL) || ctx.equals(MemorySegment.NULL)) {
            safeRelease(wgcOps, ctx);
            safeRelease(wgcOps, dev);
            return hr < 0 ? hr : -1;
        }
        d3dDevice = dev;
        d3dContext = ctx;
        return hr;
    }

    private MemorySegment createWinrtDevice(WgcOps wgcOps, MemorySegment dxgiDev) throws Throwable {
        MemorySegment out = requireSeg(ptrOut);
        out.set(ValueLayout.ADDRESS, 0L, MemorySegment.NULL);
        int hr = wgcOps.createDirect3D11DeviceFromDxgiDevice(dxgiDev, out);
        MemorySegment inspectable = out.get(ValueLayout.ADDRESS, 0L);
        if (hr < 0 || inspectable.equals(MemorySegment.NULL)) {
            safeRelease(wgcOps, inspectable);
            diagnostic = "winrt-d3d-wrap-failed:" + WindowsNativeFrameSource.formatHresult(hr);
            return MemorySegment.NULL;
        }
        return inspectable;
    }

    private boolean initCaptureItem(WgcOps wgcOps) throws Throwable {
        MemorySegment hMon = wgcOps.monitorFromPoint(0, 0, MONITOR_DEFAULTTOPRIMARY);
        if (hMon.equals(MemorySegment.NULL)) {
            diagnostic = "monitor-from-point-null";
            return false;
        }
        MemorySegment interop = MemorySegment.NULL;
        try {
            MemorySegment out = requireSeg(ptrOut);
            out.set(ValueLayout.ADDRESS, 0L, MemorySegment.NULL);
            int hr = wgcOps.getActivationFactory(
                    WindowsNativeFrameSource.WGC_ITEM_CLASS, requireSeg(iidCaptureItemInterop), out);
            interop = out.get(ValueLayout.ADDRESS, 0L);
            if (hr < 0 || interop.equals(MemorySegment.NULL)) {
                diagnostic = "item-factory-failed:" + WindowsNativeFrameSource.formatHresult(hr);
                return false;
            }
            out.set(ValueLayout.ADDRESS, 0L, MemorySegment.NULL);
            hr = wgcOps.createForMonitor(interop, hMon, requireSeg(iidCaptureItem), out);
            MemorySegment item = out.get(ValueLayout.ADDRESS, 0L);
            if (hr < 0 || item.equals(MemorySegment.NULL)) {
                safeRelease(wgcOps, item);
                diagnostic = "create-for-monitor-failed:" + WindowsNativeFrameSource.formatHresult(hr);
                return false;
            }
            captureItem = item;
            return readInitialItemSize(wgcOps);
        } finally {
            safeRelease(wgcOps, interop);
        }
    }

    private boolean readInitialItemSize(WgcOps wgcOps) throws Throwable {
        MemorySegment sz = requireSeg(sizeBuf);
        int hr = wgcOps.getCaptureItemSize(captureItem, sz);
        if (hr < 0) {
            diagnostic = "item-size-failed:" + WindowsNativeFrameSource.formatHresult(hr);
            return false;
        }
        int width = sz.get(ValueLayout.JAVA_INT, 0L);
        int height = sz.get(ValueLayout.JAVA_INT, 4L);
        if (!WindowsNativeFrameSource.isAllowedFrameSize(width, height)) {
            diagnostic = "invalid-monitor-size:" + width + "x" + height;
            return false;
        }
        poolWidth = width;
        poolHeight = height;
        return true;
    }

    private boolean initFramePoolAndSession(WgcOps wgcOps) throws Throwable {
        MemorySegment statics2 = MemorySegment.NULL;
        try {
            MemorySegment out = requireSeg(ptrOut);
            out.set(ValueLayout.ADDRESS, 0L, MemorySegment.NULL);
            int hr = wgcOps.getActivationFactory(
                    WindowsNativeFrameSource.WGC_FRAME_POOL_CLASS, requireSeg(iidFramePoolStatics2), out);
            statics2 = out.get(ValueLayout.ADDRESS, 0L);
            if (hr < 0 || statics2.equals(MemorySegment.NULL)) {
                diagnostic = "pool-factory-failed:" + WindowsNativeFrameSource.formatHresult(hr);
                return false;
            }
            out.set(ValueLayout.ADDRESS, 0L, MemorySegment.NULL);
            hr = wgcOps.createFreeThreadedPool(statics2, d3dWinrtDev, DXGI_FORMAT_B8G8R8A8_UNORM,
                    FRAME_POOL_BUFFERS, poolWidth, poolHeight, out);
            MemorySegment pool = out.get(ValueLayout.ADDRESS, 0L);
            if (hr < 0 || pool.equals(MemorySegment.NULL)) {
                closeAndRelease(wgcOps, pool);
                diagnostic = "create-pool-failed:" + WindowsNativeFrameSource.formatHresult(hr);
                return false;
            }
            framePool = pool;
            return startCaptureSession(wgcOps, out);
        } finally {
            safeRelease(wgcOps, statics2);
        }
    }

    private boolean startCaptureSession(WgcOps wgcOps, MemorySegment out) throws Throwable {
        out.set(ValueLayout.ADDRESS, 0L, MemorySegment.NULL);
        int hr = wgcOps.createCaptureSession(framePool, captureItem, out);
        MemorySegment session = out.get(ValueLayout.ADDRESS, 0L);
        if (hr < 0 || session.equals(MemorySegment.NULL)) {
            closeAndRelease(wgcOps, session);
            diagnostic = "create-session-failed:" + WindowsNativeFrameSource.formatHresult(hr);
            return false;
        }
        captureSession = session;
        hr = wgcOps.startCapture(captureSession);
        if (hr < 0) {
            diagnostic = "start-capture-failed:" + WindowsNativeFrameSource.formatHresult(hr);
            return false;
        }
        return true;
    }

    @Nullable BufferedImage captureFrame() {
        synchronized (sessionLock) {
            if (!initialized || closed || ops == null) {
                return null;
            }
            WgcOps wgcOps = this.ops;
            AtomicBoolean cancelled = new AtomicBoolean();
            return runOnComThread(
                    cancelled,
                    flag -> captureFrameOnComThread(wgcOps, flag),
                    () -> !hasStagingFrame ? "initial-frame-interrupted" : "capture-interrupted",
                    "capture-error:");
        }
    }

    private @Nullable BufferedImage captureFrameOnComThread(WgcOps wgcOps, AtomicBoolean cancelled) {
        try {
            MemorySegment frame = acquireNewestFrame(wgcOps, cancelled);
            if (!frame.equals(MemorySegment.NULL)) {
                pendingPoolWidth = poolWidth;
                pendingPoolHeight = poolHeight;
                boolean staged;
                try {
                    staged = copyFrameToStaging(wgcOps, frame);
                } finally {
                    closeAndRelease(wgcOps, frame);
                }
                if (!staged) {
                    return null;
                }
                recreatePoolIfNeeded(wgcOps, pendingPoolWidth, pendingPoolHeight);
            } else if (!hasStagingFrame) {
                return null;
            }
            return readBackStagingFrame(wgcOps);
        } catch (Throwable ex) {
            if (!closed && !cancelled.get()) {
                diagnostic = "capture-error:" + ex.getClass().getSimpleName();
            }
            return null;
        }
    }

    private MemorySegment acquireNewestFrame(WgcOps wgcOps, AtomicBoolean cancelled) throws Throwable {
        MemorySegment newest = MemorySegment.NULL;
        for (int i = 0; i < MAX_DRAIN_FRAMES; i++) {
            MemorySegment next = pollNextFrame(wgcOps);
            if (next.equals(MemorySegment.NULL)) {
                break;
            }
            if (!newest.equals(MemorySegment.NULL)) {
                closeAndRelease(wgcOps, newest);
            }
            newest = next;
        }
        if (!newest.equals(MemorySegment.NULL) || lastPollFailed || hasStagingFrame) {
            return newest;
        }
        return waitForInitialFrame(wgcOps, cancelled);
    }

    private MemorySegment waitForInitialFrame(WgcOps wgcOps, AtomicBoolean cancelled) throws Throwable {
        long deadline = System.nanoTime() + initialFrameTimeoutMs * 1_000_000L;
        while (System.nanoTime() - deadline < 0L) {
            MemorySegment frame = pollNextFrame(wgcOps);
            if (!frame.equals(MemorySegment.NULL)) {
                return frame;
            }
            if (lastPollFailed) {
                return MemorySegment.NULL;
            }
            try {
                Thread.sleep(1L);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                if (!closed && !cancelled.get()) {
                    diagnostic = "initial-frame-interrupted";
                }
                return MemorySegment.NULL;
            }
        }
        if (!closed && !cancelled.get()) {
            diagnostic = "initial-frame-timeout";
        }
        return MemorySegment.NULL;
    }

    private MemorySegment pollNextFrame(WgcOps wgcOps) throws Throwable {
        lastPollFailed = false;
        MemorySegment out = requireSeg(ptrOut);
        out.set(ValueLayout.ADDRESS, 0L, MemorySegment.NULL);
        int hr = wgcOps.tryGetNextFrame(framePool, out);
        MemorySegment frame = out.get(ValueLayout.ADDRESS, 0L);
        if (hr < 0) {
            closeAndRelease(wgcOps, frame);
            lastPollFailed = true;
            diagnostic = "try-get-frame-failed:" + WindowsNativeFrameSource.formatHresult(hr);
            return MemorySegment.NULL;
        }
        return frame;
    }

    private boolean copyFrameToStaging(WgcOps wgcOps, MemorySegment frame) throws Throwable {
        MemorySegment surface = MemorySegment.NULL;
        MemorySegment access = MemorySegment.NULL;
        MemorySegment frameTex = MemorySegment.NULL;
        try {
            MemorySegment out = requireSeg(ptrOut);
            out.set(ValueLayout.ADDRESS, 0L, MemorySegment.NULL);
            int hr = wgcOps.getFrameSurface(frame, out);
            surface = out.get(ValueLayout.ADDRESS, 0L);
            if (hr < 0 || surface.equals(MemorySegment.NULL)) {
                diagnostic = "get-surface-failed:" + WindowsNativeFrameSource.formatHresult(hr);
                return false;
            }
            access = queryRequired(wgcOps, surface, requireSeg(iidDxgiInterfaceAccess), "qi-dxgi-access-failed");
            if (access.equals(MemorySegment.NULL)) {
                return false;
            }
            out.set(ValueLayout.ADDRESS, 0L, MemorySegment.NULL);
            hr = wgcOps.getDxgiInterface(access, requireSeg(iidTexture2D), out);
            frameTex = out.get(ValueLayout.ADDRESS, 0L);
            if (hr < 0 || frameTex.equals(MemorySegment.NULL)) {
                diagnostic = "get-texture2d-failed:" + WindowsNativeFrameSource.formatHresult(hr);
                return false;
            }
            return stageTexture(wgcOps, frame, frameTex);
        } finally {
            safeRelease(wgcOps, frameTex);
            safeRelease(wgcOps, access);
            safeRelease(wgcOps, surface);
        }
    }

    private boolean stageTexture(WgcOps wgcOps, MemorySegment frame, MemorySegment frameTex) throws Throwable {
        MemorySegment desc = requireSeg(frameDescBuf);
        desc.fill((byte) 0);
        wgcOps.getTexture2DDesc(frameTex, desc);
        int texW = desc.get(ValueLayout.JAVA_INT, DESC_WIDTH_OFFSET);
        int texH = desc.get(ValueLayout.JAVA_INT, DESC_HEIGHT_OFFSET);
        int mipLevels = desc.get(ValueLayout.JAVA_INT, DESC_MIP_LEVELS_OFFSET);
        int arraySize = desc.get(ValueLayout.JAVA_INT, DESC_ARRAY_SIZE_OFFSET);
        int texFmt = desc.get(ValueLayout.JAVA_INT, DESC_FORMAT_OFFSET);
        int sampleCount = desc.get(ValueLayout.JAVA_INT, DESC_SAMPLE_COUNT_OFFSET);
        if (!WindowsNativeFrameSource.isAllowedFrameSize(texW, texH)) {
            diagnostic = "invalid-texture-size:" + texW + "x" + texH;
            return false;
        }
        if (texFmt != DXGI_FORMAT_B8G8R8A8_UNORM) {
            diagnostic = "unsupported-format:" + texFmt;
            return false;
        }
        if (mipLevels != 1 || arraySize != 1 || sampleCount != 1) {
            diagnostic = "unsupported-texture-layout:" + mipLevels + "x" + arraySize + "x" + sampleCount;
            return false;
        }
        recordTargetPoolSize(wgcOps, frame, texW, texH);
        if (!ensureStagingTexture(wgcOps, texW, texH, texFmt)) {
            return false;
        }
        wgcOps.copyResource(d3dContext, stagingTex, frameTex);
        hasStagingFrame = true;
        return true;
    }

    private void recordTargetPoolSize(WgcOps wgcOps, MemorySegment frame, int texW, int texH) throws Throwable {
        MemorySegment sz = requireSeg(sizeBuf);
        int contentW = texW;
        int contentH = texH;
        if (wgcOps.getFrameContentSize(frame, sz) >= 0) {
            int cw = sz.get(ValueLayout.JAVA_INT, 0L);
            int ch = sz.get(ValueLayout.JAVA_INT, 4L);
            if (WindowsNativeFrameSource.isAllowedFrameSize(cw, ch)) {
                contentW = cw;
                contentH = ch;
            }
        }
        pendingPoolWidth = contentW;
        pendingPoolHeight = contentH;
    }

    private void recreatePoolIfNeeded(WgcOps wgcOps, int targetW, int targetH) throws Throwable {
        if (targetW != poolWidth || targetH != poolHeight) {
            int hr = wgcOps.recreatePool(framePool, d3dWinrtDev, DXGI_FORMAT_B8G8R8A8_UNORM,
                    FRAME_POOL_BUFFERS, targetW, targetH);
            if (hr >= 0) {
                poolWidth = targetW;
                poolHeight = targetH;
            }
        }
    }

    private boolean ensureStagingTexture(WgcOps wgcOps, int width, int height, int format) throws Throwable {
        if (!stagingTex.equals(MemorySegment.NULL)
                && stagingWidth == width && stagingHeight == height && stagingFormat == format) {
            return true;
        }
        safeRelease(wgcOps, stagingTex);
        stagingTex = MemorySegment.NULL;
        hasStagingFrame = false;
        MemorySegment desc = requireSeg(stagingDescBuf);
        buildStagingTextureDesc(desc, width, height, format);
        MemorySegment out = requireSeg(ptrOut);
        out.set(ValueLayout.ADDRESS, 0L, MemorySegment.NULL);
        int hr = wgcOps.createTexture2D(d3dDevice, desc, out);
        MemorySegment tex = out.get(ValueLayout.ADDRESS, 0L);
        if (hr < 0 || tex.equals(MemorySegment.NULL)) {
            safeRelease(wgcOps, tex);
            diagnostic = "create-staging-failed:" + WindowsNativeFrameSource.formatHresult(hr);
            return false;
        }
        stagingTex = tex;
        stagingWidth = width;
        stagingHeight = height;
        stagingFormat = format;
        return true;
    }

    private @Nullable BufferedImage readBackStagingFrame(WgcOps wgcOps) throws Throwable {
        if (stagingTex.equals(MemorySegment.NULL)) {
            return null;
        }
        MemorySegment mapped = requireSeg(mappedBuf);
        mapped.fill((byte) 0);
        int hr = wgcOps.mapResource(d3dContext, stagingTex, 0, D3D11_MAP_READ, 0, mapped);
        if (hr < 0) {
            diagnostic = "map-failed:" + WindowsNativeFrameSource.formatHresult(hr);
            return null;
        }
        try {
            MemorySegment pData = mapped.get(ValueLayout.ADDRESS, 0L);
            int rowPitch = mapped.get(ValueLayout.JAVA_INT, MAPPED_ROW_PITCH_OFFSET);
            return copyMappedBgraPixels(pData, stagingWidth, stagingHeight, rowPitch);
        } finally {
            wgcOps.unmapResource(d3dContext, stagingTex, 0);
        }
    }

    static void buildStagingTextureDesc(MemorySegment desc, int width, int height, int format) {
        desc.fill((byte) 0);
        desc.set(ValueLayout.JAVA_INT, DESC_WIDTH_OFFSET, width);
        desc.set(ValueLayout.JAVA_INT, DESC_HEIGHT_OFFSET, height);
        desc.set(ValueLayout.JAVA_INT, DESC_MIP_LEVELS_OFFSET, 1);
        desc.set(ValueLayout.JAVA_INT, DESC_ARRAY_SIZE_OFFSET, 1);
        desc.set(ValueLayout.JAVA_INT, DESC_FORMAT_OFFSET, format);
        desc.set(ValueLayout.JAVA_INT, DESC_SAMPLE_COUNT_OFFSET, 1);
        desc.set(ValueLayout.JAVA_INT, DESC_SAMPLE_QUALITY_OFFSET, 0);
        desc.set(ValueLayout.JAVA_INT, DESC_USAGE_OFFSET, D3D11_USAGE_STAGING);
        desc.set(ValueLayout.JAVA_INT, DESC_BIND_FLAGS_OFFSET, 0);
        desc.set(ValueLayout.JAVA_INT, DESC_CPU_ACCESS_OFFSET, D3D11_CPU_ACCESS_READ);
        desc.set(ValueLayout.JAVA_INT, DESC_MISC_FLAGS_OFFSET, 0);
    }

    static BufferedImage copyMappedBgraPixels(MemorySegment pData, int width, int height, int rowPitch) {
        if (pData.equals(MemorySegment.NULL)) {
            throw new IllegalStateException("Mapped D3D11 staging texture returned NULL pData");
        }
        if (!WindowsNativeFrameSource.isAllowedFrameSize(width, height)) {
            throw new IllegalArgumentException("Invalid WGC frame size: " + width + "x" + height);
        }
        long minRowBytes = (long) width * 4L;
        if (rowPitch < minRowBytes) {
            throw new IllegalArgumentException("Invalid WGC rowPitch: " + rowPitch + " < " + minRowBytes);
        }
        long totalBytes = (long) rowPitch * height;
        if (totalBytes > MAX_FRAME_BYTES) {
            throw new IllegalArgumentException("WGC mapped buffer exceeds max size: " + totalBytes);
        }
        MemorySegment pixels = pData.byteSize() >= totalBytes ? pData : pData.reinterpret(totalBytes);
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        int[] dest = ((DataBufferInt) image.getRaster().getDataBuffer()).getData();
        if (rowPitch == minRowBytes) {
            MemorySegment.copy(pixels, ValueLayout.JAVA_INT_UNALIGNED, 0L, dest, 0, width * height);
        } else {
            for (int y = 0; y < height; y++) {
                MemorySegment.copy(pixels, ValueLayout.JAVA_INT_UNALIGNED,
                        (long) y * rowPitch, dest, y * width, width);
            }
        }
        return image;
    }

    static MemorySegment resolveVtableFn(MemorySegment comPtr, int slot) {
        if (comPtr.equals(MemorySegment.NULL)) {
            throw new IllegalStateException("COM pointer is NULL for vtable slot " + slot);
        }
        long ptrSize = ValueLayout.ADDRESS.byteSize();
        MemorySegment vtable = comPtr.reinterpret(ptrSize).get(ValueLayout.ADDRESS, 0L);
        if (vtable.equals(MemorySegment.NULL)) {
            throw new IllegalStateException("COM vtable is NULL for slot " + slot);
        }
        MemorySegment fn = vtable.reinterpret(ptrSize * (slot + 1L)).get(ValueLayout.ADDRESS, ptrSize * slot);
        if (fn.equals(MemorySegment.NULL)) {
            throw new IllegalStateException("COM vtable function pointer is NULL at slot " + slot);
        }
        return fn;
    }

    private MemorySegment queryRequired(
            WgcOps wgcOps, MemorySegment target, MemorySegment iid, String failDiag) throws Throwable {
        MemorySegment out = requireSeg(ptrOut);
        out.set(ValueLayout.ADDRESS, 0L, MemorySegment.NULL);
        int hr = wgcOps.queryInterface(target, iid, out);
        MemorySegment result = out.get(ValueLayout.ADDRESS, 0L);
        if (hr < 0 || result.equals(MemorySegment.NULL)) {
            safeRelease(wgcOps, result);
            diagnostic = failDiag + ":" + WindowsNativeFrameSource.formatHresult(hr);
            return MemorySegment.NULL;
        }
        return result;
    }

    private void closeAndRelease(WgcOps wgcOps, MemorySegment comPtr) {
        if (comPtr.equals(MemorySegment.NULL)) {
            return;
        }
        try {
            wgcOps.closeClosable(comPtr, requireSeg(iidClosable));
        } catch (Throwable ignored) {
            // Best-effort IClosable::Close before Release.
        }
        safeRelease(wgcOps, comPtr);
    }

    private static void safeRelease(WgcOps wgcOps, MemorySegment comPtr) {
        if (comPtr.equals(MemorySegment.NULL)) {
            return;
        }
        try {
            wgcOps.releaseCom(comPtr);
        } catch (Throwable ignored) {
            // Best-effort COM Release.
        }
    }

    @Override
    public void close() {
        synchronized (sessionLock) {
            if (closed) {
                return;
            }
            closed = true;
            initialized = false;
            hasStagingFrame = false;
            WgcOps wgcOps = this.ops;
            ExecutorService executor = this.comExecutor;
            this.comExecutor = null;
            boolean teardownCompleted = true;
            if (executor != null) {
                teardownCompleted = shutdownComExecutor(executor, wgcOps);
            } else if (wgcOps != null) {
                releaseResourcesOnComThread(wgcOps);
            }
            if (teardownCompleted && arena != null && ownsArena && arena.scope().isAlive()) {
                arena.close();
            }
        }
    }

    private boolean shutdownComExecutor(ExecutorService executor, @Nullable WgcOps wgcOps) {
        long deadline = System.nanoTime() + comCloseTimeoutNanos;
        boolean teardownDone = wgcOps == null
                || awaitTeardown(executor.submit(() -> releaseResourcesOnComThread(wgcOps)), deadline);
        executor.shutdownNow();
        boolean terminated = awaitTermination(executor, deadline);
        return teardownDone && terminated;
    }

    private static boolean awaitTeardown(Future<?> teardown, long deadline) {
        boolean interrupted = false;
        try {
            while (true) {
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0L) {
                    teardown.cancel(true);
                    return false;
                }
                try {
                    teardown.get(remaining, TimeUnit.NANOSECONDS);
                    return true;
                } catch (InterruptedException ex) {
                    interrupted = true;
                } catch (TimeoutException ex) {
                    teardown.cancel(true);
                    return false;
                } catch (ExecutionException | CancellationException ex) {
                    return false;
                }
            }
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private static boolean awaitTermination(ExecutorService executor, long deadline) {
        boolean interrupted = false;
        try {
            while (!executor.isTerminated()) {
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0L) {
                    return false;
                }
                try {
                    if (executor.awaitTermination(remaining, TimeUnit.NANOSECONDS)) {
                        return true;
                    }
                } catch (InterruptedException ex) {
                    interrupted = true;
                }
            }
            return true;
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private void releaseResourcesOnComThread(WgcOps wgcOps) {
        closeAndRelease(wgcOps, captureSession);
        captureSession = MemorySegment.NULL;
        closeAndRelease(wgcOps, framePool);
        framePool = MemorySegment.NULL;
        closeAndRelease(wgcOps, d3dWinrtDev);
        d3dWinrtDev = MemorySegment.NULL;
        safeRelease(wgcOps, stagingTex);
        stagingTex = MemorySegment.NULL;
        safeRelease(wgcOps, captureItem);
        captureItem = MemorySegment.NULL;
        safeRelease(wgcOps, d3dContext);
        d3dContext = MemorySegment.NULL;
        safeRelease(wgcOps, d3dDevice);
        d3dDevice = MemorySegment.NULL;
        if (ownsRoInit && Thread.currentThread() == roInitThread) {
            ownsRoInit = false;
            roInitThread = null;
            try {
                wgcOps.roUninitialize();
            } catch (Throwable ignored) {
                // Best-effort RoUninitialize.
            }
        }
    }

    private static MemorySegment allocGuid(Arena arena, int d1, short d2, short d3, byte... d4) {
        MemorySegment seg = arena.allocate(16L, 4L);
        WindowsNativeFrameSource.writeGuid(seg, d1, d2, d3, d4);
        return seg;
    }

    private static MemorySegment requireSeg(@Nullable MemorySegment seg) {
        if (seg == null) {
            throw new IllegalStateException("WGC native buffers are unavailable");
        }
        return seg;
    }

    private record VtableSlot(long vtableAddr, int slot) {
    }

    /** Real Windows FFM implementation of {@link WgcOps} with cached COM vtable downcalls. */
    static final class NativeWgcOps implements WgcOps {
        private final BiFunction<MemorySegment, FunctionDescriptor, MethodHandle> downcaller;
        private final MethodHandle getSystemMetrics;
        private final MethodHandle monitorFromPoint;
        private final MethodHandle roInitialize;
        private final MethodHandle roUninitialize;
        private final MethodHandle windowsCreateString;
        private final MethodHandle windowsDeleteString;
        private final MethodHandle roGetActivationFactory;
        private final MethodHandle d3d11CreateDevice;
        private final MethodHandle createDirect3D11DeviceFromDxgiDevice;
        private final ConcurrentHashMap<VtableSlot, MethodHandle> vtableCache = new ConcurrentHashMap<>();

        NativeWgcOps(
                BiFunction<MemorySegment, FunctionDescriptor, MethodHandle> downcaller,
                MethodHandle getSystemMetrics,
                MethodHandle monitorFromPoint,
                MethodHandle roInitialize,
                MethodHandle roUninitialize,
                MethodHandle windowsCreateString,
                MethodHandle windowsDeleteString,
                MethodHandle roGetActivationFactory,
                MethodHandle d3d11CreateDevice,
                MethodHandle createDirect3D11DeviceFromDxgiDevice) {
            this.downcaller = downcaller;
            this.getSystemMetrics = getSystemMetrics;
            this.monitorFromPoint = monitorFromPoint;
            this.roInitialize = roInitialize;
            this.roUninitialize = roUninitialize;
            this.windowsCreateString = windowsCreateString;
            this.windowsDeleteString = windowsDeleteString;
            this.roGetActivationFactory = roGetActivationFactory;
            this.d3d11CreateDevice = d3d11CreateDevice;
            this.createDirect3D11DeviceFromDxgiDevice = createDirect3D11DeviceFromDxgiDevice;
        }

        static NativeWgcOps load(Arena arena) {
            Linker linker = Linker.nativeLinker();
            SymbolLookup user32 = SymbolLookup.libraryLookup("user32", arena);
            SymbolLookup combase = SymbolLookup.libraryLookup("combase", arena);
            SymbolLookup d3d11 = SymbolLookup.libraryLookup("d3d11", arena);
            var intTy = ValueLayout.JAVA_INT;
            var addrTy = ValueLayout.ADDRESS;
            return new NativeWgcOps(
                    linker::downcallHandle,
                    downcall(linker, user32, "GetSystemMetrics", FunctionDescriptor.of(intTy, intTy)),
                    downcall(linker, user32, "MonitorFromPoint", FunctionDescriptor.of(addrTy, POINT_LAYOUT, intTy)),
                    downcall(linker, combase, "RoInitialize", FunctionDescriptor.of(intTy, intTy)),
                    downcall(linker, combase, "RoUninitialize", FunctionDescriptor.ofVoid()),
                    downcall(linker, combase, "WindowsCreateString",
                            FunctionDescriptor.of(intTy, addrTy, intTy, addrTy)),
                    downcall(linker, combase, "WindowsDeleteString", FunctionDescriptor.of(intTy, addrTy)),
                    downcall(linker, combase, "RoGetActivationFactory",
                            FunctionDescriptor.of(intTy, addrTy, addrTy, addrTy)),
                    downcall(linker, d3d11, "D3D11CreateDevice", FunctionDescriptor.of(
                            intTy, addrTy, intTy, addrTy, intTy, addrTy, intTy, intTy, addrTy, addrTy, addrTy)),
                    downcall(linker, d3d11, "CreateDirect3D11DeviceFromDXGIDevice",
                            FunctionDescriptor.of(intTy, addrTy, addrTy)));
        }

        private static MethodHandle downcall(Linker linker, SymbolLookup lib, String name, FunctionDescriptor desc) {
            return linker.downcallHandle(lib.find(name).orElseThrow(), desc);
        }

        private MethodHandle vtableMethod(MemorySegment comPtr, int slot, FunctionDescriptor desc) {
            if (comPtr.equals(MemorySegment.NULL)) {
                throw new IllegalStateException("COM pointer is NULL for vtable slot " + slot);
            }
            long ptrSize = ValueLayout.ADDRESS.byteSize();
            MemorySegment vtable = comPtr.reinterpret(ptrSize).get(ValueLayout.ADDRESS, 0L);
            if (vtable.equals(MemorySegment.NULL)) {
                throw new IllegalStateException("COM vtable is NULL for slot " + slot);
            }
            VtableSlot key = new VtableSlot(vtable.address(), slot);
            return vtableCache.computeIfAbsent(key,
                    ignored -> downcaller.apply(resolveVtableFn(comPtr, slot), desc));
        }

        @Override
        public int getSystemMetrics(int index) throws Throwable {
            return (int) getSystemMetrics.invokeExact(index);
        }

        @Override
        public int roInitialize(int initType) throws Throwable {
            return (int) roInitialize.invokeExact(initType);
        }

        @Override
        public void roUninitialize() throws Throwable {
            roUninitialize.invokeExact();
        }

        @Override
        public int d3d11CreateDevice(
                int driverType, int flags, int sdkVersion,
                MemorySegment ppDevice, MemorySegment ppContext) throws Throwable {
            return (int) d3d11CreateDevice.invokeExact(
                    MemorySegment.NULL, driverType, MemorySegment.NULL, flags,
                    MemorySegment.NULL, 0, sdkVersion, ppDevice, MemorySegment.NULL, ppContext);
        }

        @Override
        public int createDirect3D11DeviceFromDxgiDevice(
                MemorySegment dxgiDevice, MemorySegment ppInspectable) throws Throwable {
            return (int) createDirect3D11DeviceFromDxgiDevice.invokeExact(dxgiDevice, ppInspectable);
        }

        @Override
        public MemorySegment monitorFromPoint(int x, int y, int flags) throws Throwable {
            try (Arena scratch = Arena.ofConfined()) {
                MemorySegment pt = scratch.allocate(POINT_LAYOUT);
                pt.set(ValueLayout.JAVA_INT, 0L, x);
                pt.set(ValueLayout.JAVA_INT, 4L, y);
                return (MemorySegment) monitorFromPoint.invokeExact(pt, flags);
            }
        }

        @Override
        public int getActivationFactory(
                String runtimeClass, MemorySegment iid, MemorySegment ppFactory) throws Throwable {
            try (Arena scratch = Arena.ofConfined()) {
                char[] chars = runtimeClass.toCharArray();
                MemorySegment buf = scratch.allocate((long) (chars.length + 1) * 2L, 2L);
                MemorySegment.copy(chars, 0, buf, ValueLayout.JAVA_CHAR, 0L, chars.length);
                MemorySegment hstrOut = scratch.allocate(ValueLayout.ADDRESS);
                int hrStr = (int) windowsCreateString.invokeExact(buf, chars.length, hstrOut);
                if (hrStr < 0) {
                    return hrStr;
                }
                MemorySegment hstr = hstrOut.get(ValueLayout.ADDRESS, 0L);
                try {
                    return (int) roGetActivationFactory.invokeExact(hstr, iid, ppFactory);
                } finally {
                    ignoreHresult((int) windowsDeleteString.invokeExact(hstr));
                }
            }
        }

        @Override
        public int queryInterface(MemorySegment comPtr, MemorySegment iid, MemorySegment ppOut) throws Throwable {
            MethodHandle mh = vtableMethod(comPtr, SLOT_IUNKNOWN_QI,
                    FunctionDescriptor.of(ValueLayout.JAVA_INT,
                            ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS));
            return (int) mh.invokeExact(comPtr, iid, ppOut);
        }

        @Override
        public void releaseCom(MemorySegment comPtr) throws Throwable {
            MethodHandle mh = vtableMethod(comPtr, SLOT_IUNKNOWN_RELEASE,
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS));
            ignoreHresult((int) mh.invokeExact(comPtr));
        }

        @Override
        public int closeClosable(MemorySegment comPtr, MemorySegment iidClosable) throws Throwable {
            try (Arena scratch = Arena.ofConfined()) {
                MemorySegment out = scratch.allocate(ValueLayout.ADDRESS);
                out.set(ValueLayout.ADDRESS, 0L, MemorySegment.NULL);
                int hr = queryInterface(comPtr, iidClosable, out);
                MemorySegment closable = out.get(ValueLayout.ADDRESS, 0L);
                if (hr < 0 || closable.equals(MemorySegment.NULL)) {
                    if (!closable.equals(MemorySegment.NULL)) {
                        releaseCom(closable);
                    }
                    return hr;
                }
                try {
                    MethodHandle mh = vtableMethod(closable, SLOT_CLOSABLE_CLOSE,
                            FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS));
                    return (int) mh.invokeExact(closable);
                } finally {
                    releaseCom(closable);
                }
            }
        }

        @Override
        public int createForMonitor(
                MemorySegment interop, MemorySegment hMonitor, MemorySegment iid, MemorySegment ppItem)
                throws Throwable {
            MethodHandle mh = vtableMethod(interop, SLOT_INTEROP_CREATE_FOR_MONITOR,
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS));
            return (int) mh.invokeExact(interop, hMonitor, iid, ppItem);
        }

        @Override
        public int getCaptureItemSize(MemorySegment item, MemorySegment sizeOut) throws Throwable {
            MethodHandle mh = vtableMethod(item, SLOT_CAPTURE_ITEM_GET_SIZE,
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS));
            return (int) mh.invokeExact(item, sizeOut);
        }

        @Override
        public int createFreeThreadedPool(
                MemorySegment statics2, MemorySegment d3dWinrtDevice,
                int pixelFormat, int numBuffers, int width, int height,
                MemorySegment ppPool) throws Throwable {
            try (Arena scratch = Arena.ofConfined()) {
                MemorySegment size = packSize(scratch, width, height);
                MethodHandle mh = vtableMethod(statics2, SLOT_POOL_STATICS2_CREATE_FREE_THREADED,
                        FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS,
                                ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, SIZE_INT32, ValueLayout.ADDRESS));
                return (int) mh.invokeExact(statics2, d3dWinrtDevice, pixelFormat, numBuffers, size, ppPool);
            }
        }

        @Override
        public int recreatePool(
                MemorySegment pool, MemorySegment d3dWinrtDevice,
                int pixelFormat, int numBuffers, int width, int height) throws Throwable {
            try (Arena scratch = Arena.ofConfined()) {
                MemorySegment size = packSize(scratch, width, height);
                MethodHandle mh = vtableMethod(pool, SLOT_POOL_RECREATE,
                        FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS,
                                ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, SIZE_INT32));
                return (int) mh.invokeExact(pool, d3dWinrtDevice, pixelFormat, numBuffers, size);
            }
        }

        @Override
        public int createCaptureSession(
                MemorySegment pool, MemorySegment item, MemorySegment ppSession) throws Throwable {
            MethodHandle mh = vtableMethod(pool, SLOT_POOL_CREATE_SESSION,
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS, ValueLayout.ADDRESS));
            return (int) mh.invokeExact(pool, item, ppSession);
        }

        @Override
        public int startCapture(MemorySegment session) throws Throwable {
            MethodHandle mh = vtableMethod(session, SLOT_SESSION_START_CAPTURE,
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS));
            return (int) mh.invokeExact(session);
        }

        @Override
        public int tryGetNextFrame(MemorySegment pool, MemorySegment ppFrame) throws Throwable {
            MethodHandle mh = vtableMethod(pool, SLOT_POOL_TRY_GET_NEXT_FRAME,
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS));
            return (int) mh.invokeExact(pool, ppFrame);
        }

        @Override
        public int getFrameSurface(MemorySegment frame, MemorySegment ppSurface) throws Throwable {
            MethodHandle mh = vtableMethod(frame, SLOT_FRAME_GET_SURFACE,
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS));
            return (int) mh.invokeExact(frame, ppSurface);
        }

        @Override
        public int getFrameContentSize(MemorySegment frame, MemorySegment sizeOut) throws Throwable {
            MethodHandle mh = vtableMethod(frame, SLOT_FRAME_GET_CONTENT_SIZE,
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS));
            return (int) mh.invokeExact(frame, sizeOut);
        }

        @Override
        public int getDxgiInterface(
                MemorySegment access, MemorySegment iid, MemorySegment ppOut) throws Throwable {
            MethodHandle mh = vtableMethod(access, SLOT_DXGI_ACCESS_GET_INTERFACE,
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS, ValueLayout.ADDRESS));
            return (int) mh.invokeExact(access, iid, ppOut);
        }

        @Override
        public void getTexture2DDesc(MemorySegment tex, MemorySegment descOut) throws Throwable {
            MethodHandle mh = vtableMethod(tex, SLOT_TEX2D_GET_DESC,
                    FunctionDescriptor.ofVoid(ValueLayout.ADDRESS, ValueLayout.ADDRESS));
            mh.invokeExact(tex, descOut);
        }

        @Override
        public int createTexture2D(
                MemorySegment device, MemorySegment desc, MemorySegment ppTex) throws Throwable {
            MethodHandle mh = vtableMethod(device, SLOT_D3D11_DEVICE_CREATE_TEX2D,
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS));
            return (int) mh.invokeExact(device, desc, MemorySegment.NULL, ppTex);
        }

        @Override
        public void copyResource(MemorySegment ctx, MemorySegment dst, MemorySegment src) throws Throwable {
            MethodHandle mh = vtableMethod(ctx, SLOT_D3D11_CTX_COPY_RESOURCE,
                    FunctionDescriptor.ofVoid(ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS));
            mh.invokeExact(ctx, dst, src);
        }

        @Override
        public int mapResource(
                MemorySegment ctx, MemorySegment res, int subresource, int mapType,
                int mapFlags, MemorySegment mappedOut) throws Throwable {
            MethodHandle mh = vtableMethod(ctx, SLOT_D3D11_CTX_MAP,
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS,
                            ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.ADDRESS));
            return (int) mh.invokeExact(ctx, res, subresource, mapType, mapFlags, mappedOut);
        }

        @Override
        public void unmapResource(MemorySegment ctx, MemorySegment res, int subresource) throws Throwable {
            MethodHandle mh = vtableMethod(ctx, SLOT_D3D11_CTX_UNMAP,
                    FunctionDescriptor.ofVoid(ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.JAVA_INT));
            mh.invokeExact(ctx, res, subresource);
        }

        private static MemorySegment packSize(Arena scratch, int width, int height) {
            MemorySegment size = scratch.allocate(SIZE_INT32);
            size.set(ValueLayout.JAVA_INT, 0L, width);
            size.set(ValueLayout.JAVA_INT, 4L, height);
            return size;
        }

        private static void ignoreHresult(int hr) {
            if (hr < 0) {
                // Best-effort cleanup.
            }
        }
    }
}
