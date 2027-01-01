package com.shaft.dashboard.live;

import com.shaft.properties.internal.DashboardPropertiesContract;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Pure-JDK zero-dependency live cockpit HTTP/SSE server.
 * Fail-closed loopback bind, strict Host header port verification, and Caliber v2.1 SHAFT HTML UI
 * ({@code #005596}/{@code #38BDF8}, WCAG 2.2 AA contrast, {@code prefers-reduced-motion},
 * RTL logical CSS properties, time-travel step scrubber, and amber {@code SELF_HEAL_RECEIPT} badges).
 */
public final class ZeroDepLiveCockpitServer implements AutoCloseable {
    private static final Set<String> LOOPBACK_HOSTS = Set.of("127.0.0.1", "::1", "localhost");
    private static final String CSP = "default-src 'self'; style-src 'unsafe-inline'; "
            + "script-src 'unsafe-inline'; connect-src 'self'; frame-ancestors 'none'";

    private final DashboardPropertiesContract config;
    private final LiveDashboardEventBus bus;
    private final Path repoRoot;
    private final HttpServer server;
    private final ExecutorService executor;
    private final int actualPort;

    /** Creates a loopback-only live cockpit server backed by {@code bus}. */
    public ZeroDepLiveCockpitServer(DashboardPropertiesContract config, LiveDashboardEventBus bus, Path repoRoot)
            throws IOException {
        this.config = config;
        this.bus = bus;
        this.repoRoot = repoRoot;

        String normalizedBind = config.bind().toLowerCase(Locale.ROOT);
        if (!LOOPBACK_HOSTS.contains(normalizedBind)) {
            throw new SecurityException("Refusing non-loopback bind address: " + config.bind());
        }

        InetSocketAddress addr = new InetSocketAddress(config.bind(), config.port());
        this.server = HttpServer.create(addr, 64);
        this.actualPort = this.server.getAddress().getPort();

        AtomicInteger threadNum = new AtomicInteger(1);
        this.executor = Executors.newFixedThreadPool(8, r -> {
            Thread t = new Thread(r, "shaft-dashboard-http-" + threadNum.getAndIncrement());
            t.setDaemon(true);
            return t;
        });
        this.server.setExecutor(this.executor);

        this.server.createContext("/api/health", this::handleHealth);
        this.server.createContext("/api/runs/state", this::handleRunsState);
        this.server.createContext("/api/runs/stream", this::handleRunsStream);
        this.server.createContext("/", this::handleRoot);
    }

    /** Starts the HTTP server and atomically writes {@code .shaft-dashboard/live-endpoint.json}. */
    public void start() throws IOException {
        server.start();
        writeDiscoveryFile();
    }

    /** Returns the actual bound loopback port. */
    public int actualPort() {
        return actualPort;
    }

    /** Returns the backing live event bus. */
    public LiveDashboardEventBus eventBus() {
        return bus;
    }

    @Override
    public void close() {
        server.stop(0);
        executor.shutdownNow();
    }

    private boolean isValidHostHeader(HttpExchange ex) {
        List<String> hosts = ex.getRequestHeaders().get("Host");
        if (hosts == null || hosts.size() != 1) {
            return false;
        }
        String host = hosts.getFirst();
        if (host == null || host.isBlank()) {
            return false;
        }
        String h = host.trim().toLowerCase(Locale.ROOT);
        String suffix = ":" + actualPort;
        if (h.equals("127.0.0.1" + suffix)
                || h.equals("localhost" + suffix)
                || h.equals("[::1]" + suffix)) {
            return true;
        }
        return (actualPort == 80 || actualPort == 443)
                && (h.equals("127.0.0.1") || h.equals("localhost") || h.equals("[::1]"));
    }

    private boolean isAllowedBrowserContext(HttpExchange ex) {
        Headers headers = ex.getRequestHeaders();
        String secFetchSite = headers.getFirst("Sec-Fetch-Site");
        if (secFetchSite != null && !secFetchSite.isBlank()) {
            String s = secFetchSite.trim().toLowerCase(Locale.ROOT);
            if (!"same-origin".equals(s) && !"none".equals(s)) {
                return false;
            }
        }
        String origin = headers.getFirst("Origin");
        if (origin != null && !origin.isBlank()) {
            return isMatchingLoopbackUrl(origin);
        }
        String referer = headers.getFirst("Referer");
        if (referer != null && !referer.isBlank()) {
            return isMatchingLoopbackUrl(referer);
        }
        return true;
    }

    private boolean isMatchingLoopbackUrl(String rawUrl) {
        try {
            URI uri = URI.create(rawUrl.trim());
            String scheme = uri.getScheme();
            if (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme)) {
                return false;
            }
            String host = uri.getHost();
            if (host == null) {
                return false;
            }
            String low = host.toLowerCase(Locale.ROOT);
            if (!"127.0.0.1".equals(low) && !"localhost".equals(low) && !"[::1]".equals(low) && !"::1".equals(low)) {
                return false;
            }
            int port = uri.getPort();
            int effectivePort = port == -1 ? ("https".equalsIgnoreCase(scheme) ? 443 : 80) : port;
            return effectivePort == actualPort;
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

    private void applySecurityHeaders(Headers headers) {
        headers.set("Cache-Control", "no-store");
        headers.set("X-Content-Type-Options", "nosniff");
        headers.set("X-Frame-Options", "DENY");
        headers.set("Referrer-Policy", "no-referrer");
        headers.set("Content-Security-Policy", CSP);
    }

    private void send(HttpExchange ex, int status, String contentType, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        applySecurityHeaders(ex.getResponseHeaders());
        ex.getResponseHeaders().set("Content-Type", contentType);
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(bytes);
        }
    }

    private boolean guardHost(HttpExchange ex) throws IOException {
        if (!isValidHostHeader(ex) || !isAllowedBrowserContext(ex)) {
            send(ex, 403, "application/json; charset=utf-8", "{\"error\":\"forbidden_host_header\"}");
            return false;
        }
        return true;
    }

    private void handleHealth(HttpExchange ex) throws IOException {
        if (!guardHost(ex)) {
            return;
        }
        String json = "{\"status\":\"ok\",\"port\":" + actualPort
                + ",\"latestSeq\":" + bus.latestSeq()
                + ",\"retentionRuns\":" + bus.retentionRuns() + "}";
        send(ex, 200, "application/json; charset=utf-8", json);
    }

    private void handleRunsState(HttpExchange ex) throws IOException {
        if (!guardHost(ex)) {
            return;
        }
        List<LiveDashboardEventBus.RunStateSnapshot> snapshots = bus.snapshotRuns();
        StringBuilder sb = new StringBuilder();
        sb.append("{\"latestSeq\":").append(bus.latestSeq()).append(",\"runs\":[");
        for (int i = 0; i < snapshots.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(snapshots.get(i).toJson());
        }
        sb.append("]}");
        send(ex, 200, "application/json; charset=utf-8", sb.toString());
    }

    private void handleRunsStream(HttpExchange ex) throws IOException {
        if (!guardHost(ex)) {
            return;
        }
        long sinceSeq = parseSinceSeq(ex);
        LiveDashboardEventBus.PollSlice slice = bus.pollSince(sinceSeq);
        StringBuilder sse = new StringBuilder();
        if (slice.hasGap()) {
            sse.append("event: gap\n");
            sse.append("data: {\"droppedCount\":").append(slice.droppedCount())
                    .append(",\"latestSeq\":").append(slice.latestSeq()).append("}\n\n");
        }
        for (LiveDashboardEventBus.LiveEvent ev : slice.events()) {
            sse.append("id: ").append(ev.seq()).append("\n");
            sse.append("data: ").append(ev.toJson()).append("\n\n");
        }
        if (sse.isEmpty()) {
            sse.append(": heartbeat latestSeq=").append(slice.latestSeq()).append("\n\n");
        }
        send(ex, 200, "text/event-stream; charset=utf-8", sse.toString());
    }

    private void handleRoot(HttpExchange ex) throws IOException {
        if (!guardHost(ex)) {
            return;
        }
        String path = ex.getRequestURI().getPath();
        if (!"/".equals(path)) {
            send(ex, 404, "application/json; charset=utf-8", "{\"error\":\"not_found\"}");
            return;
        }
        send(ex, 200, "text/html; charset=utf-8", renderCockpitHtml());
    }

    private long parseSinceSeq(HttpExchange ex) {
        String lastEventId = ex.getRequestHeaders().getFirst("Last-Event-ID");
        if (lastEventId != null && !lastEventId.isBlank()) {
            try {
                return Long.parseLong(lastEventId.trim());
            } catch (NumberFormatException ignored) {
                // Fall back to query param
            }
        }
        URI uri = ex.getRequestURI();
        String query = uri.getRawQuery();
        if (query != null) {
            for (String part : query.split("&", -1)) {
                if (part.startsWith("sinceSeq=")) {
                    try {
                        return Long.parseLong(part.substring("sinceSeq=".length()));
                    } catch (NumberFormatException ignored) {
                        return 0L;
                    }
                }
            }
        }
        return 0L;
    }

    private void writeDiscoveryFile() throws IOException {
        if (repoRoot == null) {
            return;
        }
        Path dir = repoRoot.resolve(".shaft-dashboard");
        Files.createDirectories(dir);
        Path tmp = Files.createTempFile(dir, "live-endpoint-", ".tmp");
        Path dest = dir.resolve("live-endpoint.json");
        String urlHost = config.bind().contains(":") && !config.bind().startsWith("[")
                ? "[" + config.bind() + "]"
                : config.bind();
        String json = "{\"host\":\"" + LiveDashboardEventBus.esc(config.bind())
                + "\",\"port\":" + actualPort
                + ",\"url\":\"http://" + LiveDashboardEventBus.esc(urlHost) + ":" + actualPort + "/\"}\n";
        try {
            Files.writeString(tmp, json, StandardCharsets.UTF_8);
            try {
                Files.move(tmp, dest, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(tmp, dest, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    /**
     * Renders the Caliber v2.1 SHAFT Live Cockpit HTML UI with Obsidian dark mode, WCAG 2.2 AA
     * contrast tokens, {@code prefers-reduced-motion}, RTL logical properties, time-travel step
     * scrubber, and amber {@code SELF_HEAL_RECEIPT} badges.
     */
    public static String renderCockpitHtml() {
        return "<!doctype html><html lang=\"en\" dir=\"ltr\"><head><meta charset=\"utf-8\">"
                + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">"
                + "<title>SHAFT Live Cockpit</title>"
                + "<style>"
                + ":root{color-scheme:dark light;--bg:#0F172A;--surface:#162033;--primary:#005596;--accent:#38BDF8;"
                + "--border:#64748B;--pass:#68D391;--fail:#FEB2B2;--heal-bg:#78350F;--heal-fg:#FDE68A;--text:#F8FAFC;}"
                + "@media(prefers-color-scheme:light){:root{--bg:#F8FAFC;--surface:#FFFFFF;--primary:#005596;"
                + "--accent:#005596;--border:#64748B;--pass:#14532D;--fail:#991B1B;--heal-bg:#FEF3C7;"
                + "--heal-fg:#92400E;--text:#0F172A;}}"
                + "body{margin:0;background:var(--bg);color:var(--text);font-family:'IBM Plex Sans',system-ui,sans-serif;}"
                + "header{padding-block:16px;padding-inline:24px;background:var(--surface);"
                + "border-block-end:2px solid var(--border);display:flex;justify-content:space-between;align-items:center;gap:12px;}"
                + "main{padding-block:24px;padding-inline:24px;}"
                + "code,pre{font-family:'IBM Plex Mono',ui-monospace,monospace;}"
                + ".pass{color:var(--pass);}.fail{color:var(--fail);}.accent{color:var(--accent);}"
                + ".heal-badge{display:inline-flex;align-items:center;padding-block:2px;padding-inline:8px;"
                + "border-radius:999px;background:var(--heal-bg);color:var(--heal-fg);border:1px solid var(--border);font-size:12px;}"
                + ".scrubber{margin-block:16px;padding-block:12px;padding-inline:16px;background:var(--surface);"
                + "border:1px solid var(--border);border-radius:10px;}"
                + ".scrubber input[type=range]{inline-size:100%;accent-color:var(--accent);}"
                + "button{padding-block:6px;padding-inline:12px;border-radius:8px;border:1px solid var(--border);"
                + "background:var(--primary);color:#FFFFFF;cursor:pointer;}"
                + ":focus-visible{outline:2px solid var(--accent);outline-offset:2px;}"
                + "@media(prefers-reduced-motion:reduce){*,*::before,*::after{animation-duration:0ms!important;transition-duration:0ms!important;}}"
                + "</style></head><body>"
                + "<header><strong>SHAFT Live Cockpit</strong>"
                + "<div><span class=\"heal-badge\" id=\"heal-badge\">SELF_HEAL_RECEIPT: 0</span> "
                + "<button type=\"button\" id=\"dir-toggle\">EN / AR RTL</button> "
                + "<span class=\"accent\">Caliber v2.1</span></div></header>"
                + "<main><div id=\"status\">Connecting to /api/runs/stream...</div>"
                + "<section class=\"scrubber\" aria-label=\"Time-travel step scrubber\">"
                + "<label for=\"step-range\">Step Scrubber (<span id=\"step-pos\">0/0</span>)</label>"
                + "<input id=\"step-range\" type=\"range\" min=\"0\" max=\"0\" value=\"0\">"
                + "<pre id=\"step-detail\"></pre></section>"
                + "<pre id=\"log\"></pre></main>"
                + "<script>"
                + "const log=document.getElementById('log');const st=document.getElementById('status');"
                + "const range=document.getElementById('step-range');const pos=document.getElementById('step-pos');"
                + "const detail=document.getElementById('step-detail');const hb=document.getElementById('heal-badge');"
                + "const events=[];let heals=0;"
                + "document.getElementById('dir-toggle').onclick=()=>{const r=document.documentElement;"
                + "const rtl=r.getAttribute('dir')==='rtl';r.setAttribute('dir',rtl?'ltr':'rtl');r.setAttribute('lang',rtl?'en':'ar');};"
                + "range.oninput=()=>{const i=Number(range.value);pos.textContent=events.length?(i+1)+'/'+events.length:'0/0';"
                + "detail.textContent=events[i]?JSON.stringify(events[i],null,2):'';};"
                + "const es=new EventSource('/api/runs/stream?sinceSeq=0');"
                + "es.onopen=()=>st.textContent='LIVE STREAM CONNECTED';"
                + "es.addEventListener('gap',e=>{log.textContent+='[GAP] '+e.data+'\\n';});"
                + "es.onmessage=e=>{log.textContent+=e.data+'\\n';try{const ev=JSON.parse(e.data);events.push(ev);"
                + "if((ev.eventType||'').includes('HEAL')){heals++;hb.textContent='SELF_HEAL_RECEIPT: '+heals;}"
                + "range.max=String(Math.max(0,events.length-1));range.value=range.max;range.oninput();}catch(_){}};"
                + "</script></body></html>";
    }

    /** Zero-dependency standalone launcher entrypoint ({@code --port}, {@code --repo}, {@code --no-open}, {@code --self-test}). */
    public static void main(String[] args) throws Exception {
        int port = DashboardPropertiesContract.DEFAULT_PORT;
        Path repo = Path.of(".");
        boolean selfTest = false;
        boolean noOpen = false;
        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--port" -> {
                    if (i + 1 < args.length) {
                        port = Integer.parseInt(args[++i]);
                    }
                }
                case "--repo" -> {
                    if (i + 1 < args.length) {
                        repo = Path.of(args[++i]);
                    }
                }
                case "--no-open" -> noOpen = true;
                case "--self-test" -> selfTest = true;
                default -> {
                    // ignore unknown flag
                }
            }
        }
        DashboardPropertiesContract base = DashboardPropertiesContract.defaults();
        DashboardPropertiesContract cfg = new DashboardPropertiesContract(
                true, port, DashboardPropertiesContract.DEFAULT_BIND, !noOpen && base.openBrowser(),
                base.forceOpenInCi(), true, base.keepAliveSeconds(), base.retentionRuns(),
                base.qualityGateEnabled(), base.quarantineEnabled());
        LiveDashboardEventBus bus = new LiveDashboardEventBus(repo, cfg.retentionRuns());
        try (ZeroDepLiveCockpitServer srv = new ZeroDepLiveCockpitServer(cfg, bus, repo)) {
            srv.start();
            System.out.println("SHAFT Live Cockpit listening on http://127.0.0.1:" + srv.actualPort() + "/");
            if (selfTest) {
                bus.publish("self-test", "TEST_COMPLETED", "smoke", "PASSED", 12L, "{}");
                System.out.println("SELF_TEST_OK port=" + srv.actualPort());
                return;
            }
            try {
                Thread.sleep(Math.max(1, cfg.keepAliveSeconds()) * 1000L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }
}
