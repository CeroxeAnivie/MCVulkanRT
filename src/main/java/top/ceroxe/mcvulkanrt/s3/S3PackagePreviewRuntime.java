package top.ceroxe.mcvulkanrt.s3;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import top.ceroxe.mcvulkanrt.semantic.SemanticFramePackage;
import top.ceroxe.mcvulkanrt.semantic.SemanticTextureDescription;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Locale;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Optional S3 validation runtime. Its sole input is an already published G2
 * package. It never receives a Minecraft object, native command buffer, or
 * window pixel. A terminal failure closes the stream and prevents a stale
 * frame from being presented as a continuous result.
 */
public final class S3PackagePreviewRuntime {
    private static final int HTTP_QUEUE_CAPACITY = 8;
    private static final int PORT = configuredPort();
    /** Diagnostic continuation is the default; strict runtime validation can
     * be selected without changing the package producer or smoke harness. */
    private static final boolean DIAGNOSTIC = Boolean.parseBoolean(
            System.getProperty("mcvulkanrt.s3.diagnostic", "true"));
    private static final S3PackagePreviewRuntime INSTANCE = new S3PackagePreviewRuntime();

    // One pending package is the complete S3 admission bound. A producer that
    // outruns the independent renderer replaces only this pending reference;
    // it never grows history or blocks the G2 publisher.
    private final AtomicReference<SemanticFramePackage> pending = new AtomicReference<>();
    private final AtomicReference<RenderedFrame> latest = new AtomicReference<>();
    private final AtomicLong received = new AtomicLong();
    private final AtomicLong rendered = new AtomicLong();
    private final AtomicLong dropped = new AtomicLong();
    private final AtomicLong coalesced = new AtomicLong();
    private final AtomicLong incompletePackages = new AtomicLong();
    private final AtomicLong failures = new AtomicLong();
    private final AtomicLong diagnosticWarnings = new AtomicLong();
    private final ConcurrentHashMap<String, AtomicLong> diagnosticWarningCounts = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Long, SemanticTextureDescription> textureDescriptions = new ConcurrentHashMap<>();
    private final AtomicLong frameSequences = new AtomicLong();
    private final AtomicLong firstRenderedNanos = new AtomicLong();
    private final AtomicLong lastRenderedNanos = new AtomicLong();
    private final Object frameMonitor = new Object();
    private final Object packageMonitor = new Object();
    private volatile String failure;
    private volatile boolean terminalFailure;
    private volatile boolean started;
    private volatile HttpServer server;
    private volatile Thread rendererThread;
    private volatile ThreadPoolExecutor httpExecutor;

    private S3PackagePreviewRuntime() {
    }

    private static int configuredPort() {
        String value = System.getProperty("mcvulkanrt.s3.port", "8080");
        try {
            return Integer.parseInt(value);
        } catch (RuntimeException invalidPort) {
            return -1;
        }
    }

    public static boolean enabled() {
        // S3 validates ordinary production packages. High-observation mode is
        // a separate consumer and must never silently become S3's input.
        return Boolean.getBoolean("mcvulkanrt.s3.enabled")
                && !Boolean.getBoolean("mcvulkanrt.capture.highObservation");
    }

    /** Starts only from the explicit ordinary-mode S3 entry point. */
    public static void start() {
        if (enabled()) INSTANCE.startInternal();
    }

    /** Offers a published package without blocking the G2 publisher. */
    public static void acceptPublished(SemanticFramePackage packageValue) {
        if (!enabled() || packageValue == null || !packageValue.worldPackage()) return;
        INSTANCE.startInternal();
        INSTANCE.accept(packageValue);
    }

    static void acceptPublishedForTesting(SemanticFramePackage packageValue) {
        if (packageValue == null) return;
        INSTANCE.startInternal();
        INSTANCE.accept(packageValue);
    }

    private synchronized void startInternal() {
        if (started) return;
        resetState();
        started = true;
        if (PORT < 1 || PORT > 65535) {
            failures.incrementAndGet();
            failTerminal("invalid S3 port: " + PORT);
            return;
        }
        try {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", PORT), 0);
            server.createContext("/", this::serveIndex);
            server.createContext("/status", this::serveStatus);
            server.createContext("/stream.mjpeg", this::serveStream);
            httpExecutor = new ThreadPoolExecutor(1, 4, 30L, TimeUnit.SECONDS,
                    new java.util.concurrent.ArrayBlockingQueue<>(HTTP_QUEUE_CAPACITY), new DaemonThreadFactory(),
                    new ThreadPoolExecutor.AbortPolicy());
            server.setExecutor(httpExecutor);
            server.start();
            rendererThread = new Thread(this::runRenderer, "MCVulkanRT-S3-PackageRenderer");
            rendererThread.setDaemon(true);
            rendererThread.setPriority(Thread.MIN_PRIORITY);
            rendererThread.start();
            System.out.println("S3 package-only preview listening at http://127.0.0.1:" + PORT);
        } catch (IOException | RuntimeException startFailure) {
            failures.incrementAndGet();
            failTerminal("S3 server start failed: " + startFailure.getClass().getSimpleName() + ": "
                    + String.valueOf(startFailure.getMessage()));
            closeServerResources();
        }
    }

    public static void stop() {
        INSTANCE.stopInternal();
    }

    private synchronized void stopInternal() {
        if (started && DIAGNOSTIC) printDiagnosticSummary();
        Thread worker = rendererThread;
        if (worker != null) {
            failTerminal("S3 runtime stopped");
            worker.interrupt();
        }
        if (worker != null && worker != Thread.currentThread()) {
            try {
                worker.join(2000L);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        }
        if (worker != null && worker.isAlive()) {
            // Do not reset shared state while the GL-owning thread can still
            // publish a frame. It will finish its own context cleanup.
            closeServerResources();
            return;
        }
        closeServerResources();
        started = false;
        resetState();
    }

    private void closeServerResources() {
        ThreadPoolExecutor executor = httpExecutor;
        if (executor != null) executor.shutdownNow();
        HttpServer activeServer = server;
        if (activeServer != null) activeServer.stop(0);
        rendererThread = null;
        httpExecutor = null;
        server = null;
    }

    private void resetState() {
        pending.set(null);
        latest.set(null);
        received.set(0L);
        rendered.set(0L);
        dropped.set(0L);
        coalesced.set(0L);
        incompletePackages.set(0L);
        failures.set(0L);
        diagnosticWarnings.set(0L);
        diagnosticWarningCounts.clear();
        textureDescriptions.clear();
        frameSequences.set(0L);
        firstRenderedNanos.set(0L);
        lastRenderedNanos.set(0L);
        failure = null;
        terminalFailure = false;
    }

    private void accept(SemanticFramePackage packageValue) {
        if (terminalFailure) return;
        received.incrementAndGet();
        if (!packageValue.complete()) {
            incompletePackages.incrementAndGet();
            // G2 deliberately allows a bounded warm-up interval while a
            // persistent render target acquires its first owned generation.
            // S3 has no pixels to show for that package, so wait for the first
            // complete package instead of manufacturing a frame. Once S3 has
            // rendered a complete package, a later incomplete package breaks
            // continuity and is a terminal failure.
            if (!DIAGNOSTIC && rendered.get() > 0L) {
                failures.incrementAndGet();
                failTerminal("S3 received an incomplete package after presentation began: "
                        + packageValue.firstRejectionReason());
            }
            // A rejected fixture may contain no replayable facts. A real
            // incomplete package is still useful in diagnostic mode because
            // its surviving events can expose later stages in this run.
            if (packageValue.eventCount() == 0L) return;
        }
        SemanticFramePackage previous = pending.getAndSet(packageValue);
        if (previous != null) coalesced.incrementAndGet();
        synchronized (packageMonitor) {
            packageMonitor.notifyAll();
        }
    }

    private void runRenderer() {
        try {
            while (!Thread.currentThread().isInterrupted() && !terminalFailure) {
                SemanticFramePackage packageValue;
                try {
                    packageValue = takePendingPackage();
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return;
                }
                try {
                    long sequence = frameSequences.incrementAndGet();
                    RenderedFrame frame = PackageFrameRenderer.render(packageValue, sequence,
                            textureDescriptions,
                            warning -> recordDiagnosticWarning(packageValue.packageId(), warning));
                    latest.set(frame);
                    long now = frame.renderedAtNanos();
                    rendered.incrementAndGet();
                    firstRenderedNanos.compareAndSet(0L, now);
                    lastRenderedNanos.set(now);
                    synchronized (frameMonitor) {
                        frameMonitor.notifyAll();
                    }
                } catch (Throwable renderFailure) {
                    failures.incrementAndGet();
                    failTerminal("S3 package render failed: " + renderFailure.getClass().getSimpleName() + ": "
                            + String.valueOf(renderFailure.getMessage()));
                    System.out.println(failure);
                    return;
                }
            }
        } finally {
            // The OpenGL context and all objects are owned by this thread.
            PackageFrameRenderer.close();
        }
    }

    private void failTerminal(String reason) {
        terminalFailure = true;
        failure = reason;
        pending.set(null);
        synchronized (packageMonitor) {
            packageMonitor.notifyAll();
        }
        synchronized (frameMonitor) {
            frameMonitor.notifyAll();
        }
    }

    private SemanticFramePackage takePendingPackage() throws InterruptedException {
        synchronized (packageMonitor) {
            while (pending.get() == null && !terminalFailure) packageMonitor.wait(1000L);
            if (terminalFailure) throw new InterruptedException("S3 runtime is in terminal failure");
            return pending.getAndSet(null);
        }
    }

    private void serveIndex(HttpExchange exchange) throws IOException {
        if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
            send(exchange, 405, "text/plain; charset=utf-8", "method not allowed");
            return;
        }
        String html = "<!doctype html><meta charset=utf-8><title>MCVulkanRT S3</title>"
                + "<style>body{margin:0;background:#10141b;color:#e8edf5;font:14px sans-serif}"
                + "main{max-width:1320px;margin:18px auto;padding:0 16px}img{display:block;width:100%;"
                + "background:#000;border:1px solid #394454}pre{white-space:pre-wrap;color:#b9c4d4}</style>"
                + "<main><h2>S3 G2 package-only preview</h2><img id='preview' src='/stream.mjpeg' alt='package preview'>"
                + "<pre id='status'>waiting for a published G2 package...</pre></main>"
                + "<script>async function tick(){try{let r=await fetch('/status',{cache:'no-store'});"
                + "if(!r.ok)throw new Error('HTTP '+r.status);"
                + "document.getElementById('status').textContent=JSON.stringify(await r.json(),null,2)}"
                + "catch(e){document.getElementById('status').textContent='S3 server unavailable: '+e.message;}}"
                + "const preview=document.getElementById('preview');"
                + "preview.onerror=()=>{document.getElementById('status').textContent='S3 frame stream disconnected; reconnecting...';"
                + "setTimeout(()=>{preview.src='/stream.mjpeg?retry='+Date.now()},1000)};"
                + "setInterval(tick,1000);tick();</script>";
        send(exchange, 200, "text/html; charset=utf-8", html);
    }

    private void serveStatus(HttpExchange exchange) throws IOException {
        if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
            send(exchange, 405, "text/plain; charset=utf-8", "method not allowed");
            return;
        }
        RenderedFrame frame = latest.get();
        StringBuilder json = new StringBuilder(640);
        json.append('{')
                .append("\"enabled\":true,")
                .append("\"source\":\"G2 SemanticFramePackage only\",")
                .append("\"started\":").append(started).append(',')
                .append("\"terminalFailure\":").append(terminalFailure).append(',')
                .append("\"received\":").append(received.get()).append(',')
                .append("\"rendered\":").append(rendered.get()).append(',')
                .append("\"dropped\":").append(dropped.get()).append(',')
                .append("\"coalesced\":").append(coalesced.get()).append(',')
                .append("\"incompletePackages\":").append(incompletePackages.get()).append(',')
                .append("\"failures\":").append(failures.get()).append(',')
                .append("\"diagnosticMode\":").append(DIAGNOSTIC).append(',')
                .append("\"diagnosticWarnings\":").append(diagnosticWarnings.get()).append(',')
                .append("\"diagnosticIncomplete\":").append(diagnosticWarnings.get() > 0L).append(',')
                .append("\"fps\":").append(String.format(Locale.ROOT, "%.3f", averageFps()));
        if (frame != null) {
            json.append(",\"sequence\":").append(frame.sequence())
                    .append(",\"packageId\":").append(frame.packageId())
                    .append(",\"submitIndex\":").append(frame.submitIndex())
                    .append(",\"digest\":\"").append(Long.toUnsignedString(frame.digest(), 16)).append('"')
                    .append(",\"complete\":").append(frame.complete())
                    .append(",\"warnings\":").append(frame.warnings())
                    .append(",\"eventCount\":").append(frame.eventCount())
                    .append(",\"draws\":").append(frame.draws())
                    .append(",\"passes\":").append(frame.passes())
                    .append(",\"presentNanos\":").append(frame.presentNanos())
                    .append(",\"renderedAtNanos\":").append(frame.renderedAtNanos())
                    .append(",\"width\":").append(frame.width())
                    .append(",\"height\":").append(frame.height());
        }
        if (failure != null) json.append(",\"failure\":\"").append(escapeJson(failure)).append('"');
        json.append('}');
        send(exchange, 200, "application/json; charset=utf-8", json.toString());
    }

    private void serveStream(HttpExchange exchange) throws IOException {
        if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
            send(exchange, 405, "text/plain; charset=utf-8", "method not allowed");
            return;
        }
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.getResponseHeaders().set("Content-Type", "multipart/x-mixed-replace; boundary=frame");
        exchange.sendResponseHeaders(200, 0);
        long seen = -1L;
        try (OutputStream output = exchange.getResponseBody()) {
            while (true) {
                RenderedFrame frame = awaitFrame(seen);
                if (frame == null) return;
                seen = frame.sequence();
                output.write("--frame\r\nContent-Type: image/jpeg\r\nContent-Length: ".getBytes(StandardCharsets.US_ASCII));
                output.write(Integer.toString(frame.jpeg().length).getBytes(StandardCharsets.US_ASCII));
                output.write("\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
                output.write(frame.jpeg());
                output.write("\r\n".getBytes(StandardCharsets.US_ASCII));
                output.flush();
            }
        } catch (IOException disconnected) {
            // A browser closing the MJPEG connection is expected.
        }
    }

    private RenderedFrame awaitFrame(long seen) {
        synchronized (frameMonitor) {
            while (!terminalFailure) {
                RenderedFrame frame = latest.get();
                if (frame != null && frame.sequence() != seen) return frame;
                try {
                    frameMonitor.wait(1000L);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return null;
                }
            }
            return null;
        }
    }

    private static void send(HttpExchange exchange, int status, String contentType, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", contentType);
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream output = exchange.getResponseBody()) {
            output.write(bytes);
        }
    }

    private static String escapeJson(String value) {
        return value.replace("\\", "\\\\").replace("\"", "\\\"")
                .replace("\r", "\\r").replace("\n", "\\n");
    }

    private double averageFps() {
        long first = firstRenderedNanos.get();
        long last = lastRenderedNanos.get();
        long count = rendered.get();
        if (count == 0L) return 0.0;
        if (count < 2L || last <= first) return 1.0;
        return (count - 1L) * 1_000_000_000.0 / (last - first);
    }

    private void recordDiagnosticWarning(long packageId, String warning) {
        diagnosticWarnings.incrementAndGet();
        String key = warning.replaceAll("pass \\d+", "pass *")
                .replaceAll("name [^:]+$", "name *")
                .replaceAll("0\\(\\d+\\)", "0(*)");
        long count = diagnosticWarningCounts.computeIfAbsent(key, ignored -> new AtomicLong())
                .incrementAndGet();
        if (count == 1L || count == 10L || count == 100L || count == 1_000L
                || count == 10_000L || count == 100_000L) {
            System.out.println("S3 diagnostic warning: package=" + packageId
                    + " occurrences=" + count + " " + warning);
        }
    }

    private void printDiagnosticSummary() {
        StringBuilder summary = new StringBuilder("S3 diagnostic summary: totalWarnings=")
                .append(diagnosticWarnings.get()).append(" kinds=");
        boolean first = true;
        for (Map.Entry<String, AtomicLong> entry : diagnosticWarningCounts.entrySet()) {
            if (!first) summary.append(" | ");
            first = false;
            summary.append(entry.getValue().get()).append("x ").append(entry.getKey());
        }
        System.out.println(summary);
    }

    private static final class DaemonThreadFactory implements ThreadFactory {
        private final AtomicLong ids = new AtomicLong();

        @Override public Thread newThread(Runnable task) {
            Thread thread = new Thread(task, "MCVulkanRT-S3-Http-" + ids.incrementAndGet());
            thread.setDaemon(true);
            thread.setPriority(Thread.MIN_PRIORITY);
            return thread;
        }
    }

    private record RenderedFrame(long sequence, long renderedAtNanos, long packageId, long submitIndex,
            long digest, boolean complete, int warnings, int eventCount, int draws, int passes, long presentNanos,
            int width, int height, byte[] jpeg) {
    }

    private static final class PackageFrameRenderer {
        private static final S3OpenGlPackageRenderer GPU = new S3OpenGlPackageRenderer();

        private static void close() { GPU.close(); }

        private static RenderedFrame render(SemanticFramePackage packageValue, long sequence,
                ConcurrentHashMap<Long, SemanticTextureDescription> textureDescriptions,
                java.util.function.Consumer<String> warningSink) throws IOException {
            if (packageValue == null) throw new IllegalStateException("published G2 package is null");
            S3PackageRenderPlan plan = DIAGNOSTIC
                    ? S3PackageRenderPlan.translateDiagnostic(packageValue, textureDescriptions)
                    : S3PackageRenderPlan.translate(packageValue);
            textureDescriptions.putAll(plan.textureDescriptions());
            AtomicInteger warnings = new AtomicInteger(plan.diagnosticWarnings().size());
            for (String warning : plan.diagnosticWarnings()) warningSink.accept(warning);
            byte[] jpeg = GPU.render(plan, warning -> {
                warnings.incrementAndGet();
                warningSink.accept(warning);
            });
            if (jpeg.length == 0) throw new IOException("package renderer returned an empty frame");
            return new RenderedFrame(sequence, System.nanoTime(), packageValue.packageId(),
                    packageValue.submitIndex(), packageValue.digest(), packageValue.complete() && warnings.get() == 0,
                    warnings.get(), packageValue.eventCount(),
                    plan.drawCount(), plan.passes().size(), plan.presentNanos(),
                    plan.presentWidth(), plan.presentHeight(), jpeg);
        }
    }
}
