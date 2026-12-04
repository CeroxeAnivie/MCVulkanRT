package top.ceroxe.mcvulkanrt.renderer;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.PriorityQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import top.ceroxe.mcvulkanrt.MCVulkanRTClient;
import top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming;
import top.ceroxe.rt.renderer.api.Renderer;
import top.ceroxe.rt.renderer.rtxpt.RtxptDiagnosticAccess;
import top.ceroxe.rt.renderer.rtxpt.RtxptDiagnostics;

/** Opt-in diagnostics. Recorder cursors stay on the native owner, while CSV writes run in the background. */
final class NativeSlowFrameCapture {
    private static final Comparator<Capture> WORST_FIRST = Comparator.comparingLong(Capture::duration)
            .thenComparing(Comparator.comparingLong(Capture::sequence).reversed());
    private final Path output;
    private final long thresholdNanos;
    private final int limit;
    private final boolean windowOnly;
    private final int ordinaryStride;
    private final BooleanSupplier windowActive;
    private final PriorityQueue<Capture> slowest = new PriorityQueue<>(WORST_FIRST);
    private final ExecutorService exporter = Executors.newSingleThreadExecutor(task -> {
        var thread = new Thread(task, "MCVulkanRT-diagnostic-export");
        thread.setDaemon(true);
        thread.setPriority(Thread.MIN_PRIORITY);
        return thread;
    });
    private RtxptDiagnosticAccess access;
    private RtxptDiagnostics.Monitor javaMonitor;
    private RtxptDiagnostics.NativeMonitor nativeMonitor;
    private boolean inWindow;
    private boolean windowFinished;
    private Runnable unregisterWindowEnd;
    private int streamed;
    private boolean notesWritten;
    private volatile boolean exportFailed;

    private record Capture(long sequence, long revision, long begin, long end, Instant capturedAt,
            boolean nativeReady, RtxptDiagnostics.Snapshot javaSnapshot,
            RtxptDiagnostics.NativeSnapshot nativeSnapshot, long snapshotPollNanos) {
        long duration() { return end - begin; }
        boolean matches(long eventSequence, long eventRevision) {
            return sequence == eventSequence && revision == eventRevision;
        }
    }

    NativeSlowFrameCapture() {
        this(Path.of(System.getProperty("mcvulkanrt.nativeSlowFrameDirectory",
                        "build/acceptance/api8-current-diagnostic/native-slow-frames")),
                Duration.ofMillis(Math.max(1, Long.getLong("mcvulkanrt.nativeSlowFrameMillis", 100))).toNanos(),
                Math.max(1, Integer.getInteger("mcvulkanrt.nativeSlowFrameLimit", 64)),
                Boolean.getBoolean("mcvulkanrt.nativeSlowFrameWindowOnly"),
                Math.max(0, Integer.getInteger("mcvulkanrt.nativeSampleStride", 0)), ComponentTiming::windowActive);
    }

    NativeSlowFrameCapture(Path output, long thresholdNanos, int limit, boolean windowOnly,
            int ordinaryStride, BooleanSupplier windowActive) {
        this.output = output;
        this.thresholdNanos = thresholdNanos;
        this.limit = limit;
        this.windowOnly = windowOnly;
        this.ordinaryStride = ordinaryStride;
        this.windowActive = windowActive;
    }

    void initialize(RtxptDiagnosticAccess access, ExecutorService owner) {
        this.access = access;
        access.diagnosticLevel(RtxptDiagnostics.Level.DEEP);
        javaMonitor = access.diagnosticMonitor();
        if (windowOnly) {
            unregisterWindowEnd = ComponentTiming.onWindowEnd(() -> {
                // Queue behind any last in-flight submit. Disk export stays off both render threads.
                try {
                    owner.execute(this::finishWindow);
                } catch (RejectedExecutionException closed) {
                    // Owner shutdown already drained the capture.
                }
            });
        }
    }

    void warmupComplete() {
        if (!windowOnly || exportFailed) return;
        try {
            nativeMonitor = access.nativeDiagnosticMonitor();
        } catch (RuntimeException failure) {
            failExport(failure);
        }
    }

    long beginSubmit() {
        if (exportFailed || windowFinished || (!windowOnly && streamed >= limit)) return 0;
        if (windowOnly) {
            // A committed frame can reach the presentation thread before trySubmit returns.
            // Take window membership at the start so the closing frame is still eligible.
            boolean active = windowActive.getAsBoolean();
            if (active && !inWindow) {
                try {
                    javaMonitor.skipToLatest();
                    if (nativeMonitor != null) nativeMonitor.skipToLatest();
                } catch (RuntimeException failure) {
                    failExport(failure);
                    return 0;
                }
            }
            inWindow = active;
            if (!active) return 0;
        }
        return System.nanoTime();
    }

    void submitted(Renderer.FrameSubmissionResult submission, long begin, long end) {
        if (exportFailed) return;
        try {
            // Acquire the cursor as soon as warmup creates a native handle. Acquisition
            // starts at the current end, so native events for that first submit are unavailable.
            boolean nativeReady = nativeMonitor != null;
            if (!nativeReady) nativeMonitor = access.nativeDiagnosticMonitor();
            if (begin == 0) return;

            long sequence = submission.frameSequence(), duration = end - begin;
            boolean eligible = duration >= thresholdNanos || (ordinaryStride > 0 && sequence % ordinaryStride == 0);
            if (!eligible || (windowOnly && !qualifies(sequence, duration))) {
                javaMonitor.skipToLatest();
                nativeMonitor.skipToLatest();
                return;
            }

            // In formal mode the report clips by wall_time. Map the submit start to UTC
            // only for candidates, including ones that return after the closing marker.
            Instant submitUtc = windowOnly ? Instant.now().minusNanos(System.nanoTime() - begin) : null;
            long pollBegin = System.nanoTime();
            var javaSnapshot = javaMonitor.poll();
            var nativeSnapshot = nativeMonitor.poll();
            long pollNanos = System.nanoTime() - pollBegin;
            Instant capturedAt = windowOnly ? submitUtc : Instant.now();
            var capture = new Capture(sequence, submission.scheduledSceneRevision(), begin, end,
                    capturedAt, nativeReady, javaSnapshot, nativeSnapshot, pollNanos);
            if (windowOnly) {
                if (slowest.size() == limit) slowest.remove();
                slowest.add(capture);
            } else {
                exporter.execute(() -> write(List.of(capture)));
                streamed++;
            }
        } catch (RuntimeException failure) {
            failExport(failure);
        }
    }

    private boolean qualifies(long sequence, long duration) {
        if (slowest.size() < limit) return true;
        var cutoff = slowest.element();
        return duration > cutoff.duration() || (duration == cutoff.duration() && sequence < cutoff.sequence());
    }

    private void write(List<Capture> captures) {
        if (exportFailed) return;
        try {
            Files.createDirectories(output);
            if (!notesWritten) {
                String selection = windowOnly
                        ? "selection=slowest_eligible; ranked by submit_ns (ties favor earlier sequence); exported at window end.\n"
                        + "wall_time is the estimated UTC at submit start; event rows match sequence and scene_revision.\n"
                        : "selection=first_eligible; exported as captured.\n"
                        + "Snapshots may include earlier frames: join by sequence and scene_revision.\n";
                Files.writeString(output.resolve("capture-notes.txt"),
                        "Opt-in DEEP diagnostics; threshold_ns=" + thresholdNanos + "; capture_limit=" + limit
                        + "; ordinary_stride=" + ordinaryStride + "\n" + selection
                        + "Deep diagnostics remain enabled for the renderer lifetime.\n"
                        + "Snapshots are polled after successful submits. Polling cost excludes disk export.\n"
                        + "Native and Java monotonic clocks are not calibrated to each other.\n"
                        + "Native monitor acquisition skips existing events; first native frame is unavailable.\n"
                        + "Recorder loss and native scope flags are exported.\n", StandardCharsets.UTF_8);
                notesWritten = true;
            }
            try (var javaCsv = openCsv("java-events.csv", "poll_sequence,ordinal,sequence,scene_revision,stage,begin_ns,duration_ns,items,bytes,failed");
                 var nativeCsv = openCsv("native-events.csv", "poll_sequence,generation,ordinal,sequence,scene_revision,thread_id,scope_id,parent_scope_id,stage,begin_ns,inclusive_ns,self_ns,thread_cpu_ns,thread_cpu_self_ns,items,bytes,flags,tasks,subject_hex");
                 var framesCsv = openCsv("slow-frames.csv", "sequence,scene_revision,submit_begin_ns,submit_end_ns,submit_ns,wall_time,native_frame_available,java_lost_events,native_lost_events,native_generation,native_next_ordinal,java_events,native_events,snapshot_poll_ns")) {
                for (var capture : captures) writeCapture(capture, javaCsv, nativeCsv, framesCsv);
            }
        } catch (IOException | RuntimeException failure) {
            failExport(failure);
        }
    }

    private void writeCapture(Capture capture, BufferedWriter javaCsv, BufferedWriter nativeCsv, BufferedWriter framesCsv)
            throws IOException {
        long sequence = capture.sequence();
        var javaSnapshot = capture.javaSnapshot();
        var nativeSnapshot = capture.nativeSnapshot();
        int javaEvents = 0, nativeEvents = 0;
        for (var event : javaSnapshot.events()) {
            if (windowOnly && !capture.matches(event.sequence(), event.sceneRevision())) continue;
            javaCsv.write(sequence + "," + event.ordinal() + "," + event.sequence() + "," + event.sceneRevision() + ","
                    + event.stage() + "," + event.beginNanos() + "," + event.durationNanos() + "," + event.items() + ","
                    + event.bytes() + "," + event.failed() + "\n");
            javaEvents++;
        }
        for (var event : nativeSnapshot.events()) {
            if (windowOnly && !capture.matches(event.sequence(), event.sceneRevision())) continue;
            nativeCsv.write(sequence + "," + nativeSnapshot.generation() + "," + event.ordinal() + "," + event.sequence() + ","
                    + event.sceneRevision() + "," + event.thread() + "," + event.scopeId() + "," + event.parentScopeId() + ","
                    + event.stage() + "," + event.beginNanos() + "," + event.inclusiveNanos() + "," + event.selfNanos() + ","
                    + event.threadCpuNanos() + "," + event.threadCpuSelfNanos() + "," + event.items() + "," + event.bytes() + ","
                    + event.flags() + "," + event.tasks() + "," + Long.toUnsignedString(event.subject(), 16) + "\n");
            nativeEvents++;
        }
        boolean nativeAvailable = capture.nativeReady() && (!windowOnly || nativeEvents > 0);
        framesCsv.write(sequence + "," + capture.revision() + "," + capture.begin() + "," + capture.end() + ","
                + capture.duration() + "," + capture.capturedAt() + "," + nativeAvailable + "," + javaSnapshot.lostEvents() + ","
                + nativeSnapshot.lostEvents() + "," + nativeSnapshot.generation() + "," + nativeSnapshot.nextOrdinal() + ","
                + javaEvents + "," + nativeEvents + "," + capture.snapshotPollNanos() + "\n");
    }

    private BufferedWriter openCsv(String file, String header) throws IOException {
        Path path = output.resolve(file);
        if (!Files.exists(path)) {
            Files.writeString(path, header + "\n", StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW);
        }
        return Files.newBufferedWriter(path, StandardCharsets.UTF_8, StandardOpenOption.APPEND);
    }

    private synchronized void failExport(Throwable failure) {
        if (exportFailed) return;
        exportFailed = true;
        MCVulkanRTClient.LOG.warn("Native slow-frame diagnostic export stopped; deep recording remains enabled", failure);
    }

    void finishWindow() {
        windowFinished = true;
        if (unregisterWindowEnd != null) unregisterWindowEnd.run();
        if (slowest.isEmpty()) return;
        var captures = new ArrayList<>(slowest);
        slowest.clear();
        captures.sort(Comparator.comparingLong(Capture::begin).thenComparingLong(Capture::sequence));
        exporter.execute(() -> write(captures));
    }

    void close() {
        if (windowOnly) finishWindow();
        exporter.shutdown();
        try {
            if (!exporter.awaitTermination(10, TimeUnit.SECONDS))
                MCVulkanRTClient.LOG.warn("Native slow-frame diagnostic export did not drain before shutdown");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }
}
