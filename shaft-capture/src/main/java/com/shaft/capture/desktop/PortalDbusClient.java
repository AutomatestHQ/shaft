package com.shaft.capture.desktop;

import org.jspecify.annotations.Nullable;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * Pure-JDK 25 persistent D-Bus session-bus client over {@link UnixDomainSocketAddress}
 * supporting {@code xdg-desktop-portal} {@code ScreenCast} and {@code RemoteDesktop} async
 * {@code Request::Response} handshakes on a single connection (zero external dependencies).
 */
final class PortalDbusClient implements AutoCloseable {
    static final String PORTAL_DEST = "org.freedesktop.portal.Desktop";
    static final String PORTAL_PATH = "/org/freedesktop/portal/desktop";
    static final String REQUEST_IFACE = "org.freedesktop.portal.Request";
    static final String SCREENCAST_IFACE = "org.freedesktop.portal.ScreenCast";
    static final String REMOTEDESKTOP_IFACE = "org.freedesktop.portal.RemoteDesktop";
    static final String INTROSPECTABLE_IFACE = "org.freedesktop.DBus.Introspectable";

    static final byte MSG_METHOD_CALL = 1;
    static final byte MSG_METHOD_RETURN = 2;
    static final byte MSG_ERROR = 3;
    static final byte MSG_SIGNAL = 4;

    private static final String DBUS_DEST = "org.freedesktop.DBus";
    private static final String DBUS_PATH = "/org/freedesktop/DBus";
    private static final String RESPONSE_MATCH =
            "type='signal',sender='org.freedesktop.portal.Desktop',"
                    + "interface='org.freedesktop.portal.Request',member='Response'";
    private static final Pattern SASL_OK = Pattern.compile("^OK [0-9a-fA-F]{32}$");
    private static final int MAX_MESSAGE_BYTES = 2 * 1024 * 1024;
    private static final int MAX_QUEUED_SIGNALS = 64;
    private static final int MAX_SKIP_DEPTH = 16;
    private static final long DEFAULT_TIMEOUT_NANOS = TimeUnit.SECONDS.toNanos(5);

    /** Typed D-Bus variant value ({@code "s"}, {@code "u"}, {@code "o"}). */
    record Variant(String signature, Object value) {
        static Variant str(String v) {
            return new Variant("s", Objects.requireNonNull(v, "v"));
        }

        static Variant uint32(int v) {
            return new Variant("u", v);
        }
    }

    /** Decoded D-Bus message envelope. */
    @SuppressWarnings("ArrayRecordComponent")
    record Message(
            byte type,
            int serial,
            int replySerial,
            @Nullable String path,
            @Nullable String iface,
            @Nullable String member,
            @Nullable String errorName,
            @Nullable String sender,
            String signature,
            byte[] body,
            ByteOrder order) {
    }

    /** Parsed {@code org.freedesktop.portal.Request::Response} signal payload. */
    record PortalResponse(
            int code,
            @Nullable String sessionHandle,
            @Nullable String restoreToken,
            @Nullable Integer streamNodeId) {
    }

    private final SocketChannel channel;
    private final long timeoutNanos;
    private final Deque<Message> queuedSignals = new ArrayDeque<>();
    private int nextSerial = 1;
    private boolean subscribed;
    private @Nullable String portalOwnerName;

    private PortalDbusClient(SocketChannel channel, long timeoutNanos) {
        this.channel = channel;
        this.timeoutNanos = timeoutNanos;
    }

    /**
     * Connects to the session D-Bus socket from {@code DBUS_SESSION_BUS_ADDRESS} (or
     * {@code $XDG_RUNTIME_DIR/bus} only when {@code DBUS_SESSION_BUS_ADDRESS} is unset/blank),
     * authenticates via {@code AUTH EXTERNAL}, and calls {@code Hello}.
     *
     * @return connected client, or {@code null} when no valid Unix session bus is reachable
     */
    static @Nullable PortalDbusClient connectDefault() {
        return connectForEnvironment(System.getenv());
    }

    /**
     * Connects to the session D-Bus socket resolved from the provided environment map.
     *
     * @param env environment map containing {@code DBUS_SESSION_BUS_ADDRESS} and/or
     *            {@code XDG_RUNTIME_DIR}, or {@code null}
     * @return connected client, or {@code null} when no valid Unix session bus is reachable
     */
    static @Nullable PortalDbusClient connectForEnvironment(@Nullable Map<String, String> env) {
        String busAddr = env == null ? null : env.get("DBUS_SESSION_BUS_ADDRESS");
        String xdgRuntimeDir = env == null ? null : env.get("XDG_RUNTIME_DIR");
        Path sock = resolveSessionBusPath(busAddr, xdgRuntimeDir);
        String uid = resolveUid();
        if (sock == null || uid == null || !isSafeUnixSocketPath(sock)) {
            return null;
        }
        try {
            return connect(sock, uid, DEFAULT_TIMEOUT_NANOS);
        } catch (IOException ex) {
            return null;
        }
    }

    static boolean isSafeUnixSocketPath(Path sock) {
        return sock.isAbsolute() && !Files.isSymbolicLink(sock) && Files.exists(sock);
    }

    static PortalDbusClient connect(Path socketPath, String uid, long timeoutNanos) throws IOException {
        if (!isSafeUnixSocketPath(socketPath)) {
            throw new IOException("Refusing unsafe or missing D-Bus socket path: " + socketPath);
        }
        SocketChannel ch = SocketChannel.open(StandardProtocolFamily.UNIX);
        boolean ok = false;
        try {
            ch.configureBlocking(false);
            long deadline = System.nanoTime() + timeoutNanos;
            if (!ch.connect(UnixDomainSocketAddress.of(socketPath))) {
                while (!ch.finishConnect()) {
                    awaitReady(ch, SelectionKey.OP_CONNECT, deadline);
                }
            }
            authenticateExternal(ch, uid, deadline);
            PortalDbusClient client = new PortalDbusClient(ch, timeoutNanos);
            Message helloReply = client.call(DBUS_DEST, DBUS_PATH, DBUS_DEST, "Hello", "", new byte[0]);
            if (helloReply.type() != MSG_METHOD_RETURN) {
                throw new IOException("D-Bus Hello failed: " + helloReply.errorName());
            }
            ok = true;
            return client;
        } finally {
            if (!ok) {
                ch.close();
            }
        }
    }

    static @Nullable Path resolveSessionBusPath(@Nullable String busAddr, @Nullable String xdgRuntimeDir) {
        if (busAddr != null && !busAddr.isBlank()) {
            for (String entry : busAddr.split(";", -1)) {
                String trimmed = entry.trim();
                if (trimmed.startsWith("unix:")) {
                    String path = extractUnixPath(trimmed.substring(5));
                    if (path != null) {
                        return Path.of(path);
                    }
                }
            }
            return null;
        }
        if (xdgRuntimeDir != null && !xdgRuntimeDir.isBlank()) {
            return Path.of(xdgRuntimeDir.trim(), "bus");
        }
        return null;
    }

    private static @Nullable String extractUnixPath(String params) {
        for (String kv : params.split(",", -1)) {
            if (kv.startsWith("path=")) {
                String raw = kv.substring(5).trim();
                return raw.isEmpty() ? null : raw;
            }
        }
        return null;
    }

    static @Nullable String resolveUid() {
        try {
            Object uid = Files.getAttribute(Path.of("/proc/self"), "unix:uid");
            if (uid != null) {
                String s = uid.toString().trim();
                if (s.matches("\\d+")) {
                    return s;
                }
            }
        } catch (IOException | UnsupportedOperationException ignored) {
            // Fail closed when UID cannot be determined.
        }
        return null;
    }

    static boolean isValidSaslOkLine(@Nullable String line) {
        return line != null && SASL_OK.matcher(line).matches();
    }

    private static void authenticateExternal(SocketChannel ch, String uid, long deadlineNanos) throws IOException {
        String hexUid = HexFormat.of().formatHex(uid.getBytes(StandardCharsets.US_ASCII));
        byte[] auth = ("\0AUTH EXTERNAL " + hexUid + "\r\n").getBytes(StandardCharsets.US_ASCII);
        writeFully(ch, auth, deadlineNanos);
        String line = readAsciiLine(ch, deadlineNanos);
        if (!isValidSaslOkLine(line)) {
            throw new IOException("D-Bus AUTH EXTERNAL rejected: " + line);
        }
        writeFully(ch, "BEGIN\r\n".getBytes(StandardCharsets.US_ASCII), deadlineNanos);
    }

    void subscribePortalResponses() throws IOException {
        if (subscribed) {
            return;
        }
        Writer w = new Writer();
        w.writeString(RESPONSE_MATCH);
        Message reply = call(DBUS_DEST, DBUS_PATH, DBUS_DEST, "AddMatch", "s", w.toBytes());
        if (reply.type() != MSG_METHOD_RETURN) {
            throw new IOException("AddMatch failed: " + reply.errorName());
        }
        Writer ownerArg = new Writer();
        ownerArg.writeString(PORTAL_DEST);
        Message ownerReply = call(DBUS_DEST, DBUS_PATH, DBUS_DEST, "GetNameOwner", "s", ownerArg.toBytes());
        if (ownerReply.type() == MSG_METHOD_RETURN && ownerReply.body().length > 0) {
            portalOwnerName = new Reader(ownerReply.body(), ownerReply.order()).readString();
        }
        subscribed = true;
    }

    String introspectPortal() throws IOException {
        Message reply = call(PORTAL_DEST, PORTAL_PATH, INTROSPECTABLE_IFACE, "Introspect", "", new byte[0]);
        if (reply.type() != MSG_METHOD_RETURN || reply.body().length == 0) {
            return "";
        }
        return new Reader(reply.body(), reply.order()).readString();
    }

    PortalResponse callPortalRequest(String iface, String member, String signature, byte[] body) throws IOException {
        subscribePortalResponses();
        Message reply = call(PORTAL_DEST, PORTAL_PATH, iface, member, signature, body);
        if (reply.type() != MSG_METHOD_RETURN) {
            return new PortalResponse(2, null, null, null);
        }
        String requestPath = new Reader(reply.body(), reply.order()).readString();
        return awaitRequestResponse(requestPath);
    }

    boolean callPortalVoid(String iface, String member, String signature, byte[] body) throws IOException {
        Message reply = call(PORTAL_DEST, PORTAL_PATH, iface, member, signature, body);
        return reply.type() == MSG_METHOD_RETURN;
    }

    Message call(String dest, String path, String iface, String member, String signature, byte[] body)
            throws IOException {
        int serial = nextSerial++;
        byte[] msg = encodeMessage(MSG_METHOD_CALL, serial, 0, dest, path, iface, member, signature, body);
        long deadline = System.nanoTime() + timeoutNanos;
        writeFully(channel, msg, deadline);
        while (System.nanoTime() - deadline < 0L) {
            Message incoming = readMessage(deadline);
            if ((incoming.type() == MSG_METHOD_RETURN || incoming.type() == MSG_ERROR)
                    && incoming.replySerial() == serial) {
                return incoming;
            }
            if (incoming.type() == MSG_SIGNAL) {
                enqueueSignal(incoming);
            }
        }
        throw new IOException("Timed out waiting for D-Bus reply to " + iface + "." + member);
    }

    private void enqueueSignal(Message signal) {
        if (queuedSignals.size() >= MAX_QUEUED_SIGNALS) {
            queuedSignals.pollFirst();
        }
        queuedSignals.addLast(signal);
    }

    private PortalResponse awaitRequestResponse(String requestPath) throws IOException {
        Message cached = takeMatchingSignal(requestPath);
        if (cached != null) {
            return decodePortalResponse(cached.body(), cached.order());
        }
        long deadline = System.nanoTime() + timeoutNanos;
        while (System.nanoTime() - deadline < 0L) {
            Message msg = readMessage(deadline);
            if (matchesPortalResponse(msg, requestPath)) {
                return decodePortalResponse(msg.body(), msg.order());
            }
            if (msg.type() == MSG_SIGNAL) {
                enqueueSignal(msg);
            }
        }
        return new PortalResponse(2, null, null, null);
    }

    private @Nullable Message takeMatchingSignal(String requestPath) {
        Iterator<Message> it = queuedSignals.iterator();
        while (it.hasNext()) {
            Message msg = it.next();
            if (matchesPortalResponse(msg, requestPath)) {
                it.remove();
                return msg;
            }
        }
        return null;
    }

    private boolean matchesPortalResponse(Message msg, String requestPath) {
        if (msg.type() != MSG_SIGNAL
                || !REQUEST_IFACE.equals(msg.iface())
                || !"Response".equals(msg.member())
                || !requestPath.equals(msg.path())) {
            return false;
        }
        return portalOwnerName == null || portalOwnerName.equals(msg.sender());
    }

    static PortalResponse decodePortalResponse(byte[] body, ByteOrder order) throws IOException {
        Reader r = new Reader(body, order);
        int code = r.readInt();
        int dictLen = r.readInt();
        r.align(8);
        r.ensure(dictLen);
        int dictEnd = r.pos() + dictLen;
        String sessionHandle = null;
        String restoreToken = null;
        Integer streamNodeId = null;
        while (r.pos() < dictEnd) {
            r.align(8);
            String key = r.readString();
            String sig = r.readSignature();
            if ("session_handle".equals(key) && ("s".equals(sig) || "o".equals(sig))) {
                sessionHandle = r.readString();
            } else if ("restore_token".equals(key) && "s".equals(sig)) {
                restoreToken = r.readString();
            } else if ("streams".equals(key) && "a(ua{sv})".equals(sig)) {
                streamNodeId = readFirstStreamNodeId(r);
            } else {
                r.skipValue(sig, 0);
            }
        }
        return new PortalResponse(code, sessionHandle, restoreToken, streamNodeId);
    }

    private static @Nullable Integer readFirstStreamNodeId(Reader r) throws IOException {
        int arrayLen = r.readInt();
        r.align(8);
        r.ensure(arrayLen);
        int end = r.pos() + arrayLen;
        Integer first = null;
        while (r.pos() < end) {
            r.align(8);
            int nodeId = r.readInt();
            if (first == null) {
                first = nodeId;
            }
            r.skipDictSv();
        }
        return first;
    }

    static byte[] encodeDict(Map<String, Variant> options) {
        Writer w = new Writer();
        w.writeDict(options);
        return w.toBytes();
    }

    static byte[] encodeObjectAndDict(String objectPath, Map<String, Variant> options) {
        Writer w = new Writer();
        w.writeString(objectPath);
        w.writeDict(options);
        return w.toBytes();
    }

    static byte[] encodeStartArgs(String sessionHandle, String parentWindow, Map<String, Variant> options) {
        Writer w = new Writer();
        w.writeString(sessionHandle);
        w.writeString(parentWindow);
        w.writeDict(options);
        return w.toBytes();
    }

    static byte[] encodePointerMotionAbs(String sessionHandle, int streamId, double x, double y) {
        Writer w = new Writer();
        w.writeString(sessionHandle);
        w.writeDict(Map.of());
        w.writeInt(streamId);
        w.writeDouble(x);
        w.writeDouble(y);
        return w.toBytes();
    }

    static byte[] encodePointerMotionRel(String sessionHandle, double dx, double dy) {
        Writer w = new Writer();
        w.writeString(sessionHandle);
        w.writeDict(Map.of());
        w.writeDouble(dx);
        w.writeDouble(dy);
        return w.toBytes();
    }

    static byte[] encodeIntUintAction(String sessionHandle, int code, int state) {
        Writer w = new Writer();
        w.writeString(sessionHandle);
        w.writeDict(Map.of());
        w.writeInt(code);
        w.writeInt(state);
        return w.toBytes();
    }

    static byte[] encodeMessage(
            byte type,
            int serial,
            int replySerial,
            @Nullable String dest,
            @Nullable String path,
            @Nullable String iface,
            @Nullable String member,
            @Nullable String signature,
            byte[] body) {
        return encodeMessageWithSender(type, serial, replySerial, dest, path, iface, member, null, signature, body);
    }

    static byte[] encodeMessageWithSender(
            byte type,
            int serial,
            int replySerial,
            @Nullable String dest,
            @Nullable String path,
            @Nullable String iface,
            @Nullable String member,
            @Nullable String sender,
            @Nullable String signature,
            byte[] body) {
        Writer fields = new Writer();
        if (path != null) {
            fields.writeHeaderField((byte) 1, "o", path);
        }
        if (iface != null) {
            fields.writeHeaderField((byte) 2, "s", iface);
        }
        if (member != null) {
            fields.writeHeaderField((byte) 3, "s", member);
        }
        if (replySerial > 0) {
            fields.writeHeaderFieldUint((byte) 5, replySerial);
        }
        if (dest != null) {
            fields.writeHeaderField((byte) 6, "s", dest);
        }
        if (sender != null) {
            fields.writeHeaderField((byte) 7, "s", sender);
        }
        if (signature != null && !signature.isEmpty()) {
            fields.writeHeaderFieldSig((byte) 8, signature);
        }
        byte[] fieldBytes = fields.toBytes();
        Writer msg = new Writer();
        msg.writeByte((byte) 'l');
        msg.writeByte(type);
        msg.writeByte((byte) 0);
        msg.writeByte((byte) 1);
        msg.writeInt(body.length);
        msg.writeInt(serial);
        msg.writeInt(fieldBytes.length);
        msg.writeBytes(fieldBytes);
        msg.align(8);
        msg.writeBytes(body);
        return msg.toBytes();
    }

    static void validateFrameSizes(int bodyLen, int fieldsLen) throws IOException {
        if (bodyLen < 0 || fieldsLen < 0
                || bodyLen > MAX_MESSAGE_BYTES || fieldsLen > MAX_MESSAGE_BYTES
                || (long) bodyLen + fieldsLen > MAX_MESSAGE_BYTES) {
            throw new IOException("D-Bus message exceeds bounds: body=" + bodyLen + " fields=" + fieldsLen);
        }
    }

    private Message readMessage(long deadlineNanos) throws IOException {
        byte[] prefix = readFully(channel, 16, deadlineNanos);
        byte endian = prefix[0];
        ByteOrder order;
        if (endian == (byte) 'l') {
            order = ByteOrder.LITTLE_ENDIAN;
        } else if (endian == (byte) 'B') {
            order = ByteOrder.BIG_ENDIAN;
        } else {
            throw new IOException("Unsupported D-Bus endianness: " + endian);
        }
        ByteBuffer hdr = ByteBuffer.wrap(prefix).order(order);
        hdr.get();
        byte type = hdr.get();
        hdr.get();
        hdr.get();
        int bodyLen = hdr.getInt();
        int serial = hdr.getInt();
        int fieldsLen = hdr.getInt();
        validateFrameSizes(bodyLen, fieldsLen);
        int pad = (8 - ((16 + fieldsLen) % 8)) % 8;
        byte[] fieldBuf = readFully(channel, fieldsLen + pad, deadlineNanos);
        byte[] body = bodyLen > 0 ? readFully(channel, bodyLen, deadlineNanos) : new byte[0];
        return parseHeaderFields(type, serial, fieldBuf, fieldsLen, body, order);
    }

    static Message parseHeaderFields(
            byte type, int serial, byte[] fieldBuf, int fieldsLen, byte[] body, ByteOrder order)
            throws IOException {
        if (fieldsLen < 0 || fieldsLen > fieldBuf.length) {
            throw new EOFException("Header fields length exceeds buffer");
        }
        Reader r = new Reader(fieldBuf, fieldsLen, order);
        int replySerial = 0;
        String path = null;
        String iface = null;
        String member = null;
        String errorName = null;
        String sender = null;
        String signature = "";
        while (r.pos() < fieldsLen) {
            r.align(8);
            byte code = r.readByte();
            String vsig = r.readSignature();
            switch (code) {
                case 1 -> {
                    requireHeaderSig(code, "o", vsig);
                    path = r.readString();
                }
                case 2 -> {
                    requireHeaderSig(code, "s", vsig);
                    iface = r.readString();
                }
                case 3 -> {
                    requireHeaderSig(code, "s", vsig);
                    member = r.readString();
                }
                case 4 -> {
                    requireHeaderSig(code, "s", vsig);
                    errorName = r.readString();
                }
                case 5 -> {
                    requireHeaderSig(code, "u", vsig);
                    replySerial = r.readInt();
                }
                case 7 -> {
                    requireHeaderSig(code, "s", vsig);
                    sender = r.readString();
                }
                case 8 -> {
                    requireHeaderSig(code, "g", vsig);
                    signature = r.readSignature();
                }
                default -> r.skipValue(vsig, 0);
            }
        }
        return new Message(type, serial, replySerial, path, iface, member, errorName, sender, signature, body, order);
    }

    private static void requireHeaderSig(byte code, String expected, String actual) throws IOException {
        if (!expected.equals(actual)) {
            throw new IOException("Invalid D-Bus header field " + code + " signature: " + actual);
        }
    }

    private static void writeFully(SocketChannel ch, byte[] data, long deadlineNanos) throws IOException {
        ByteBuffer buf = ByteBuffer.wrap(data);
        while (buf.hasRemaining()) {
            if (ch.write(buf) == 0) {
                awaitReady(ch, SelectionKey.OP_WRITE, deadlineNanos);
            }
        }
    }

    private static byte[] readFully(SocketChannel ch, int length, long deadlineNanos) throws IOException {
        byte[] data = new byte[length];
        ByteBuffer buf = ByteBuffer.wrap(data);
        while (buf.hasRemaining()) {
            int n = ch.read(buf);
            if (n < 0) {
                throw new EOFException("D-Bus socket closed");
            }
            if (n == 0) {
                awaitReady(ch, SelectionKey.OP_READ, deadlineNanos);
            }
        }
        return data;
    }

    private static String readAsciiLine(SocketChannel ch, long deadlineNanos) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteBuffer one = ByteBuffer.allocate(1);
        while (out.size() < 4096) {
            one.clear();
            int n = ch.read(one);
            if (n < 0) {
                throw new EOFException("D-Bus auth stream closed");
            }
            if (n == 0) {
                awaitReady(ch, SelectionKey.OP_READ, deadlineNanos);
                continue;
            }
            byte b = one.get(0);
            if (b == '\n') {
                return out.toString(StandardCharsets.US_ASCII).trim();
            }
            out.write(b);
        }
        throw new IOException("D-Bus auth line too long");
    }

    private static void awaitReady(SocketChannel ch, int ops, long deadlineNanos) throws IOException {
        long remNanos = deadlineNanos - System.nanoTime();
        if (remNanos <= 0L) {
            throw new IOException("D-Bus socket I/O timed out");
        }
        long remMillis = Math.max(1L, TimeUnit.NANOSECONDS.toMillis(remNanos));
        try (Selector selector = Selector.open()) {
            ch.register(selector, ops);
            if (selector.select(remMillis) == 0) {
                throw new IOException("D-Bus socket I/O timed out");
            }
        }
    }

    @Override
    public void close() throws IOException {
        channel.close();
    }

    static final class Writer {
        private final ByteArrayOutputStream out = new ByteArrayOutputStream();

        void align(int boundary) {
            int rem = out.size() % boundary;
            if (rem != 0) {
                for (int i = 0; i < boundary - rem; i++) {
                    out.write(0);
                }
            }
        }

        void writeByte(byte b) {
            out.write(b);
        }

        void writeBytes(byte[] bytes) {
            out.write(bytes, 0, bytes.length);
        }

        void writeInt(int v) {
            align(4);
            out.write(v & 0xFF);
            out.write((v >>> 8) & 0xFF);
            out.write((v >>> 16) & 0xFF);
            out.write((v >>> 24) & 0xFF);
        }

        void writeDouble(double v) {
            align(8);
            long bits = Double.doubleToRawLongBits(v);
            for (int i = 0; i < 8; i++) {
                out.write((int) ((bits >>> (i * 8)) & 0xFF));
            }
        }

        void writeString(String s) {
            byte[] utf8 = s.getBytes(StandardCharsets.UTF_8);
            writeInt(utf8.length);
            writeBytes(utf8);
            out.write(0);
        }

        void writeSignature(String sig) {
            byte[] ascii = sig.getBytes(StandardCharsets.US_ASCII);
            out.write(ascii.length);
            writeBytes(ascii);
            out.write(0);
        }

        void writeHeaderField(byte code, String sig, String value) {
            align(8);
            writeByte(code);
            writeSignature(sig);
            writeString(value);
        }

        void writeHeaderFieldUint(byte code, int value) {
            align(8);
            writeByte(code);
            writeSignature("u");
            writeInt(value);
        }

        void writeHeaderFieldSig(byte code, String value) {
            align(8);
            writeByte(code);
            writeSignature("g");
            writeSignature(value);
        }

        void writeDict(Map<String, Variant> map) {
            Writer entries = new Writer();
            for (Map.Entry<String, Variant> e : new LinkedHashMap<>(map).entrySet()) {
                entries.align(8);
                entries.writeString(e.getKey());
                Variant v = e.getValue();
                entries.writeSignature(v.signature());
                if ("u".equals(v.signature())) {
                    entries.writeInt((Integer) v.value());
                } else {
                    entries.writeString(String.valueOf(v.value()));
                }
            }
            byte[] raw = entries.toBytes();
            writeInt(raw.length);
            align(8);
            writeBytes(raw);
        }

        byte[] toBytes() {
            return out.toByteArray();
        }
    }

    static final class Reader {
        private final byte[] buf;
        private final int limit;
        private final ByteOrder order;
        private int pos;

        Reader(byte[] buf) {
            this(buf, buf.length, ByteOrder.LITTLE_ENDIAN);
        }

        Reader(byte[] buf, ByteOrder order) {
            this(buf, buf.length, order);
        }

        Reader(byte[] buf, int limit, ByteOrder order) {
            this.buf = buf;
            this.limit = Math.min(limit, buf.length);
            this.order = order;
        }

        int pos() {
            return pos;
        }

        void align(int boundary) throws IOException {
            int rem = pos % boundary;
            if (rem != 0) {
                int pad = boundary - rem;
                ensure(pad);
                pos += pad;
            }
        }

        byte readByte() throws IOException {
            ensure(1);
            return buf[pos++];
        }

        int readInt() throws IOException {
            align(4);
            ensure(4);
            int v;
            if (order == ByteOrder.LITTLE_ENDIAN) {
                v = (buf[pos] & 0xFF)
                        | ((buf[pos + 1] & 0xFF) << 8)
                        | ((buf[pos + 2] & 0xFF) << 16)
                        | ((buf[pos + 3] & 0xFF) << 24);
            } else {
                v = ((buf[pos] & 0xFF) << 24)
                        | ((buf[pos + 1] & 0xFF) << 16)
                        | ((buf[pos + 2] & 0xFF) << 8)
                        | (buf[pos + 3] & 0xFF);
            }
            pos += 4;
            return v;
        }

        String readString() throws IOException {
            int len = readInt();
            if (len < 0 || len > limit - pos - 1) {
                throw new EOFException("Invalid D-Bus string length: " + len);
            }
            if (buf[pos + len] != 0) {
                throw new IOException("Missing NUL terminator on D-Bus string");
            }
            String s = new String(buf, pos, len, StandardCharsets.UTF_8);
            pos += len + 1;
            return s;
        }

        String readSignature() throws IOException {
            int len = readByte() & 0xFF;
            if (len > limit - pos - 1) {
                throw new EOFException("Invalid D-Bus signature length: " + len);
            }
            if (buf[pos + len] != 0) {
                throw new IOException("Missing NUL terminator on D-Bus signature");
            }
            String s = new String(buf, pos, len, StandardCharsets.US_ASCII);
            pos += len + 1;
            return s;
        }

        void skipDictSv() throws IOException {
            int len = readInt();
            align(8);
            ensure(len);
            pos += len;
        }

        void skipValue(String sig, int depth) throws IOException {
            if (depth > MAX_SKIP_DEPTH) {
                throw new IOException("D-Bus type nesting exceeded limit");
            }
            switch (sig) {
                case "s", "o" -> readString();
                case "g" -> readSignature();
                case "u", "i", "b", "h" -> readInt();
                case "y" -> readByte();
                case "n", "q" -> {
                    align(2);
                    ensure(2);
                    pos += 2;
                }
                case "x", "t", "d" -> {
                    align(8);
                    ensure(8);
                    pos += 8;
                }
                case "v" -> skipValue(readSignature(), depth + 1);
                default -> skipCompound(sig, depth + 1);
            }
        }

        private void skipCompound(String sig, int depth) throws IOException {
            if (sig.startsWith("a")) {
                int len = readInt();
                int elemAlign = (sig.startsWith("a{") || sig.startsWith("a(") || sig.startsWith("ax")
                        || sig.startsWith("at") || sig.startsWith("ad")) ? 8 : 4;
                align(elemAlign);
                ensure(len);
                pos += len;
                return;
            }
            if (sig.startsWith("(") && sig.endsWith(")")) {
                align(8);
                skipStructMembers(sig.substring(1, sig.length() - 1), depth);
                return;
            }
            throw new IOException("Unsupported D-Bus variant signature: " + sig);
        }

        private void skipStructMembers(String members, int depth) throws IOException {
            int i = 0;
            while (i < members.length()) {
                int next = nextCompleteTypeEnd(members, i);
                skipValue(members.substring(i, next), depth);
                i = next;
            }
        }

        private static int nextCompleteTypeEnd(String sig, int start) throws IOException {
            char c = sig.charAt(start);
            if (c == 'a') {
                if (start + 1 >= sig.length()) {
                    throw new IOException("Truncated array signature");
                }
                return nextCompleteTypeEnd(sig, start + 1);
            }
            if (c == '(' || c == '{') {
                char close = c == '(' ? ')' : '}';
                int depth = 0;
                for (int i = start; i < sig.length(); i++) {
                    if (sig.charAt(i) == c) {
                        depth++;
                    } else if (sig.charAt(i) == close && --depth == 0) {
                        return i + 1;
                    }
                }
                throw new IOException("Unclosed compound signature: " + sig);
            }
            return start + 1;
        }

        void ensure(int need) throws IOException {
            if (need < 0 || need > limit - pos) {
                throw new EOFException("Truncated D-Bus payload: need=" + need);
            }
        }
    }
}
