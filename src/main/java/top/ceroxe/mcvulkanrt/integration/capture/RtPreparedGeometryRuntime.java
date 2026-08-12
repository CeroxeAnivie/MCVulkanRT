package top.ceroxe.mcvulkanrt.integration.capture;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Bounded latest-only worker for final world-feature geometry. */
public final class RtPreparedGeometryRuntime {
    private static final Logger LOGGER = LoggerFactory.getLogger("MCVulkanRT/CaptureFirst");
    private static final long RETRY_MILLIS = 2L;
    private static final long REPORT_INTERVAL_NANOS = 5_000_000_000L;
    private static final AtomicReference<RtPreparedSceneSnapshot> LATEST = new AtomicReference<>();
    private static final RtPreparedGeometryCompiler COMPILER = new RtPreparedGeometryCompiler();
    private static final RtPreparedCaptureDemand CAPTURE_DEMAND = new RtPreparedCaptureDemand();

    private static RtPreparedGeometryFrame pending;
    private static boolean scheduled;
    private static boolean closed;
    private static long worldEpoch = 1L;
    /** Accessed only by the prepared-geometry worker. */
    private static long compilerEpoch;
    private static long accepted;
    private static long coalesced;
    private static long pendingRetries;
    private static long blocked;
    private static long unchanged;
    private static long captureRejected;
    private static String lastFailure = "none";
    private static long lastReportNanos;

    private RtPreparedGeometryRuntime() {
    }

    public static synchronized void submit(RtPreparedGeometryFrame frame) {
        if (frame == null || closed) return;
        if (pending != null) coalesced = increment(coalesced);
        pending = frame;
        schedule(0L);
    }

    public static RtPreparedSceneSnapshot latest() {
        return LATEST.getAcquire();
    }

    public static synchronized Diagnostics diagnostics() {
        return new Diagnostics(accepted, unchanged, coalesced, pendingRetries, blocked,
                captureRejected, pending != null, scheduled, lastFailure);
    }

    /** Claims one non-blocking capture permit issued by the downstream RT frame owner. */
    public static boolean tryClaimCapture() {
        return CAPTURE_DEMAND.tryClaim();
    }

    /** Requests the newest complete vanilla frame; repeated requests intentionally coalesce. */
    public static void requestCapture() {
        CAPTURE_DEMAND.request();
    }

    public static synchronized void rejectCapture(long frameSequence, String detail) {
        if (closed) return;
        captureRejected = increment(captureRejected);
        lastFailure = detail == null || detail.isBlank() ? "unknown capture failure" : detail;
        LATEST.setRelease(null);
        CAPTURE_DEMAND.request();
        LOGGER.error("MCVulkanRT capture-first prepared geometry: state=BLOCKED frame={} "
                        + "captureRejected={} detail={}",
                frameSequence, captureRejected, lastFailure);
    }

    public static void reset() {
        synchronized (RtPreparedGeometryRuntime.class) {
            if (closed) return;
            pending = null;
            LATEST.setRelease(null);
            worldEpoch = worldEpoch == Long.MAX_VALUE ? 1L : worldEpoch + 1L;
            accepted = 0L;
            coalesced = 0L;
            pendingRetries = 0L;
            blocked = 0L;
            unchanged = 0L;
            captureRejected = 0L;
            lastFailure = "none";
            lastReportNanos = 0L;
            CAPTURE_DEMAND.request();
            schedule(0L);
        }
    }

    public static void close() {
        synchronized (RtPreparedGeometryRuntime.class) {
            if (closed) return;
            closed = true;
            pending = null;
            LATEST.setRelease(null);
            CAPTURE_DEMAND.close();
        }
        Future<?> closeTask = WorkerHolder.EXECUTOR.submit(COMPILER::close);
        try {
            closeTask.get(5L, TimeUnit.SECONDS);
        } catch (Exception failure) {
            closeTask.cancel(true);
            LOGGER.error("MCVulkanRT prepared geometry close did not complete", failure);
        } finally {
            WorkerHolder.EXECUTOR.shutdownNow();
        }
    }

    private static void drain() {
        RtPreparedGeometryFrame frame;
        long epoch;
        synchronized (RtPreparedGeometryRuntime.class) {
            if (closed) {
                scheduled = false;
                return;
            }
            frame = pending;
            pending = null;
            epoch = worldEpoch;
        }

        RtPreparedGeometryCompiler.Result result;
        try {
            if (compilerEpoch != epoch) {
                COMPILER.reset();
                compilerEpoch = epoch;
            }
            if (frame == null) {
                synchronized (RtPreparedGeometryRuntime.class) {
                    scheduled = false;
                    if (!closed && pending != null) schedule(0L);
                }
                return;
            }
            result = COMPILER.compile(frame, epoch);
        } catch (RuntimeException failure) {
            result = RtPreparedGeometryCompiler.Result.blocked(
                    failure.getMessage() == null
                            ? failure.getClass().getSimpleName() : failure.getMessage());
        }

        synchronized (RtPreparedGeometryRuntime.class) {
            if (closed || epoch != worldEpoch) {
                scheduled = false;
                if (pending != null) schedule(0L);
                return;
            }
            if (result.status() == RtPreparedGeometryCompiler.Status.PENDING) {
                pendingRetries = increment(pendingRetries);
                lastFailure = result.detail();
                RtPreparedSceneSnapshot latest = LATEST.getAcquire();
                if (latest != null
                        && latest.resourceGeneration() != frame.resourceGeneration()) {
                    LATEST.setRelease(null);
                }
                if (pending == null) pending = frame;
                scheduled = false;
                schedule(RETRY_MILLIS);
                report("WAITING", frame, result);
                return;
            }
            if (result.status() == RtPreparedGeometryCompiler.Status.BLOCKED) {
                blocked = increment(blocked);
                lastFailure = result.detail();
                LATEST.setRelease(null);
                scheduled = false;
                report("BLOCKED", frame, result);
                if (pending != null) schedule(0L);
                return;
            }
            if (result.status() == RtPreparedGeometryCompiler.Status.UNCHANGED) {
                unchanged = increment(unchanged);
                lastFailure = "none";
                scheduled = false;
                report("UNCHANGED", frame, result);
                if (pending != null) schedule(0L);
                return;
            }
            LATEST.setRelease(result.snapshot());
            accepted = increment(accepted);
            lastFailure = "none";
            scheduled = false;
            report("READY", frame, result);
            if (pending != null) schedule(0L);
        }
    }

    private static void report(
            String state,
            RtPreparedGeometryFrame frame,
            RtPreparedGeometryCompiler.Result result
    ) {
        long now = System.nanoTime();
        if (!"BLOCKED".equals(state) && lastReportNanos != 0L
                && now - lastReportNanos < REPORT_INTERVAL_NANOS) return;
        lastReportNanos = now;
        String reportedFailure = "WAITING".equals(state) || "BLOCKED".equals(state)
                ? result.detail() : lastFailure;
        LOGGER.info("MCVulkanRT capture-first prepared geometry: state={} frame={} draws={} "
                        + "skipped={} bytes={} accepted={} unchanged={} coalesced={} retries={} "
                        + "blocked={} captureRejected={} pendingCapacity=1 failure={}",
                state, frame.frameSequence(), result.draws(), result.skipped(),
                result.capturedBytes(), accepted, unchanged, coalesced, pendingRetries, blocked,
                captureRejected, reportedFailure);
    }

    private static void schedule(long delayMillis) {
        if (scheduled || closed) return;
        scheduled = true;
        if (delayMillis <= 0L) WorkerHolder.EXECUTOR.execute(RtPreparedGeometryRuntime::drain);
        else WorkerHolder.EXECUTOR.schedule(
                RtPreparedGeometryRuntime::drain, delayMillis, TimeUnit.MILLISECONDS);
    }

    private static long increment(long value) {
        return value == Long.MAX_VALUE ? Long.MAX_VALUE : value + 1L;
    }

    public record Diagnostics(
            long accepted,
            long unchanged,
            long coalesced,
            long pendingRetries,
            long blocked,
            long captureRejected,
            boolean pending,
            boolean scheduled,
            String lastFailure) { }

    private static final class WorkerHolder {
        private static final ScheduledExecutorService EXECUTOR =
                Executors.newSingleThreadScheduledExecutor(task -> {
                    Thread thread = new Thread(task, "mcvulkanrt-prepared-geometry");
                    thread.setDaemon(true);
                    return thread;
                });

        private WorkerHolder() {
        }
    }
}
