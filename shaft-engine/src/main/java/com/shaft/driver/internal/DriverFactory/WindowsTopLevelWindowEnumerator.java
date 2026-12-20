package com.shaft.driver.internal.DriverFactory;

import com.sun.jna.Callback;
import com.sun.jna.Memory;
import com.sun.jna.Native;
import com.sun.jna.Pointer;
import com.sun.jna.ptr.IntByReference;
import com.sun.jna.ptr.PointerByReference;
import com.sun.jna.win32.StdCallLibrary;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Enumerates visible top-level Windows desktop windows via JNA without triggering
 * {@link UnsatisfiedLinkError} on non-Windows hosts or when optional JNA binaries are unavailable.
 */
public final class WindowsTopLevelWindowEnumerator {
    /** Warning code emitted when a target window belongs to an elevated process blocked by UIPI. */
    public static final String ELEVATED_TARGET_UIPI_BLOCKED = "ELEVATED_TARGET_UIPI_BLOCKED";

    private static final Pattern HWND_HEX_PATTERN = Pattern.compile("^0[xX]([0-9a-fA-F]{1,16})$");
    private static final int PROCESS_QUERY_LIMITED_INFORMATION = 0x1000;
    private static final int TOKEN_QUERY = 0x0008;
    private static final int TOKEN_INTEGRITY_LEVEL = 25;
    private static final int SECURITY_MANDATORY_HIGH_RID = 0x3000;
    private static final int ERROR_ACCESS_DENIED = 5;
    private static final int MAX_PATH_CHARS = 1024;

    /**
     * Metadata describing a single visible top-level Windows window.
     *
     * @param hwndHex     hexadecimal window handle string ({@code 0x...})
     * @param pid         owning process ID
     * @param title       window title text
     * @param processName executable base name or path, empty if unavailable
     * @param elevated    {@code true} if the process runs at High/System integrity or denies query access
     * @param warningCode {@link #ELEVATED_TARGET_UIPI_BLOCKED} when {@code elevated} is {@code true}, else {@code ""}
     */
    public record WindowInfo(
            String hwndHex,
            long pid,
            String title,
            String processName,
            boolean elevated,
            String warningCode) {

        /** Normalizes nullable strings and enforces the UIPI warning code invariant. */
        public WindowInfo {
            hwndHex = hwndHex == null ? "" : hwndHex;
            title = title == null ? "" : title;
            processName = processName == null ? "" : processName;
            warningCode = classifyUipi(elevated);
        }
    }

    private WindowsTopLevelWindowEnumerator() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * Returns the UIPI warning code for a target window elevation state.
     *
     * @param elevated whether the target window process is elevated
     * @return {@link #ELEVATED_TARGET_UIPI_BLOCKED} when {@code elevated} is {@code true}, otherwise {@code ""}
     */
    public static String classifyUipi(boolean elevated) {
        return elevated ? ELEVATED_TARGET_UIPI_BLOCKED : "";
    }

    /**
     * Formats a non-zero positive native HWND handle as an uppercase {@code 0x...} hexadecimal string.
     *
     * @param handle numeric HWND handle value
     * @return formatted hexadecimal string prefixed with {@code 0x}
     * @throws IllegalArgumentException if {@code handle} is zero or negative
     */
    public static String formatHwndHex(long handle) {
        if (handle <= 0L) {
            throw new IllegalArgumentException("HWND handle must be a positive non-zero value: " + handle);
        }
        return "0x" + Long.toHexString(handle).toUpperCase(Locale.ROOT);
    }

    /**
     * Validates and normalizes an {@code appTopLevelWindow} hexadecimal handle string.
     *
     * @param appTopLevelWindow raw hexadecimal handle string ({@code 0x...})
     * @return normalized uppercase {@code 0x...} handle string
     * @throws IllegalArgumentException if the string is blank, malformed, zero, or has its sign bit set
     */
    public static String normalizeHwndHex(String appTopLevelWindow) {
        if (appTopLevelWindow == null || appTopLevelWindow.isBlank()) {
            throw new IllegalArgumentException("appTopLevelWindow must not be null or blank");
        }
        var matcher = HWND_HEX_PATTERN.matcher(appTopLevelWindow.trim());
        if (!matcher.matches()) {
            throw new IllegalArgumentException(
                    "appTopLevelWindow must be a valid hexadecimal handle (0x...): " + appTopLevelWindow);
        }
        long handle = Long.parseUnsignedLong(matcher.group(1), 16);
        if (handle <= 0L) {
            throw new IllegalArgumentException(
                    "appTopLevelWindow must be a positive non-zero handle: " + appTopLevelWindow);
        }
        return formatHwndHex(handle);
    }

    /**
     * Inspects a Windows process by PID. Returns an empty name on non-Windows hosts, when
     * {@code pid} is zero, or when native query fails.
     *
     * @param pid process identifier; {@code 0} is treated as unknown
     * @return process executable base name, or {@code ""} when unavailable
     */
    public static String inspectProcessName(int pid) {
        String osName = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (!osName.contains("win") || pid == 0) {
            return "";
        }
        try {
            return Win32Bridge.inspectProcess(pid).processName();
        } catch (LinkageError | RuntimeException ignored) {
            return "";
        }
    }

    /**
     * Enumerates visible top-level desktop windows on Windows hosts.
     *
     * @return list of discovered windows, or an empty list on non-Windows hosts or on native/security failure
     */
    public static List<WindowInfo> enumerateTopLevelWindows() {
        String osName = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (!osName.contains("win")) {
            return List.of();
        }
        try {
            return Win32Bridge.enumerate();
        } catch (LinkageError | RuntimeException ignored) {
            return List.of();
        }
    }

    private static final class Win32Bridge {
        private interface WndEnumProc extends Callback {
            @SuppressWarnings("UnusedMethod") // Invoked reflectively by JNA native EnumWindows callback.
            boolean callback(Pointer hwnd, Pointer data);
        }

        private interface WinUser32 extends StdCallLibrary {
            WinUser32 INSTANCE = Native.load("user32", WinUser32.class);

            boolean EnumWindows(WndEnumProc lpEnumFunc, Pointer data);

            boolean IsWindowVisible(Pointer hwnd);

            int GetWindowTextLengthW(Pointer hwnd);

            int GetWindowTextW(Pointer hwnd, char[] lpString, int nMaxCount);

            int GetWindowThreadProcessId(Pointer hwnd, IntByReference lpdwProcessId);
        }

        private interface WinKernel32 extends StdCallLibrary {
            WinKernel32 INSTANCE = Native.load("kernel32", WinKernel32.class);

            Pointer OpenProcess(int dwDesiredAccess, boolean bInheritHandle, int dwProcessId);

            boolean QueryFullProcessImageNameW(Pointer hProcess, int dwFlags, char[] lpExeName, IntByReference size);

            boolean CloseHandle(Pointer hObject);
        }

        private interface WinAdvapi32 extends StdCallLibrary {
            WinAdvapi32 INSTANCE = Native.load("advapi32", WinAdvapi32.class);

            boolean OpenProcessToken(Pointer processHandle, int desiredAccess, PointerByReference tokenHandle);

            boolean GetTokenInformation(
                    Pointer tokenHandle,
                    int tokenInformationClass,
                    Pointer tokenInformation,
                    int tokenInformationLength,
                    IntByReference returnLength);

            Pointer GetSidSubAuthorityCount(Pointer pSid);

            Pointer GetSidSubAuthority(Pointer pSid, int nSubAuthority);
        }

        private static List<WindowInfo> enumerate() {
            List<WindowInfo> windows = new ArrayList<>();
            WinUser32 user32 = WinUser32.INSTANCE;
            user32.EnumWindows((hwnd, data) -> {
                collectWindow(user32, hwnd, windows);
                return true;
            }, Pointer.NULL);
            return List.copyOf(windows);
        }

        static void collectWindow(WinUser32 user32, Pointer hwnd, List<WindowInfo> windows) {
            if (hwnd == null) {
                return;
            }
            try {
                if (!user32.IsWindowVisible(hwnd)) {
                    return;
                }
                long handle = Pointer.nativeValue(hwnd);
                if (handle <= 0L) {
                    return;
                }
                String title = readWindowTitle(user32, hwnd);
                IntByReference pidRef = new IntByReference();
                user32.GetWindowThreadProcessId(hwnd, pidRef);
                long pid = Integer.toUnsignedLong(pidRef.getValue());
                ProcessDetails details = inspectProcess(pidRef.getValue());
                windows.add(new WindowInfo(
                        formatHwndHex(handle),
                        pid,
                        title,
                        details.processName(),
                        details.elevated(),
                        classifyUipi(details.elevated())));
            } catch (RuntimeException ignored) {
                /* skip unreadable window so one failure cannot abort EnumWindows */
            }
        }

        private static String readWindowTitle(WinUser32 user32, Pointer hwnd) {
            int length = user32.GetWindowTextLengthW(hwnd);
            if (length <= 0) {
                return "";
            }
            char[] buffer = new char[length + 1];
            int copied = user32.GetWindowTextW(hwnd, buffer, buffer.length);
            return copied <= 0 ? "" : Native.toString(buffer);
        }

        private static ProcessDetails inspectProcess(int pid) {
            if (pid == 0) {
                return new ProcessDetails("", false);
            }
            WinKernel32 kernel32 = WinKernel32.INSTANCE;
            Pointer process = kernel32.OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION, false, pid);
            if (process == null) {
                return new ProcessDetails("", Native.getLastError() == ERROR_ACCESS_DENIED);
            }
            try {
                return new ProcessDetails(readProcessName(kernel32, process), isProcessElevated(process));
            } finally {
                kernel32.CloseHandle(process);
            }
        }

        private static String readProcessName(WinKernel32 kernel32, Pointer process) {
            char[] pathBuffer = new char[MAX_PATH_CHARS];
            IntByReference size = new IntByReference(pathBuffer.length);
            if (!kernel32.QueryFullProcessImageNameW(process, 0, pathBuffer, size) || size.getValue() <= 0) {
                return "";
            }
            String fullPath = Native.toString(pathBuffer);
            int slash = Math.max(fullPath.lastIndexOf('\\'), fullPath.lastIndexOf('/'));
            return slash >= 0 ? fullPath.substring(slash + 1) : fullPath;
        }

        private static boolean isProcessElevated(Pointer process) {
            WinAdvapi32 advapi32 = WinAdvapi32.INSTANCE;
            PointerByReference tokenRef = new PointerByReference();
            if (!advapi32.OpenProcessToken(process, TOKEN_QUERY, tokenRef)) {
                return Native.getLastError() == ERROR_ACCESS_DENIED;
            }
            Pointer token = tokenRef.getValue();
            try {
                return token != null && isHighIntegrityToken(advapi32, token);
            } finally {
                if (token != null) {
                    WinKernel32.INSTANCE.CloseHandle(token);
                }
            }
        }

        static boolean isHighIntegrityToken(WinAdvapi32 advapi32, Pointer token) {
            IntByReference needed = new IntByReference();
            advapi32.GetTokenInformation(token, TOKEN_INTEGRITY_LEVEL, Pointer.NULL, 0, needed);
            if (needed.getValue() < Native.POINTER_SIZE) {
                return false;
            }
            try (Memory buffer = new Memory(needed.getValue())) {
                if (!advapi32.GetTokenInformation(token, TOKEN_INTEGRITY_LEVEL, buffer, needed.getValue(), needed)
                        || needed.getValue() < Native.POINTER_SIZE) {
                    return false;
                }
                Pointer sid = buffer.getPointer(0);
                if (sid == null) {
                    return false;
                }
                Pointer countPtr = advapi32.GetSidSubAuthorityCount(sid);
                if (countPtr == null) {
                    return false;
                }
                int count = Byte.toUnsignedInt(countPtr.getByte(0));
                if (count <= 0) {
                    return false;
                }
                Pointer ridPtr = advapi32.GetSidSubAuthority(sid, count - 1);
                return ridPtr != null && Integer.toUnsignedLong(ridPtr.getInt(0)) >= SECURITY_MANDATORY_HIGH_RID;
            }
        }

        private record ProcessDetails(String processName, boolean elevated) {
        }
    }
}
