package top.ceroxe.mcvulkanrt.renderer.orchestration.takeover;

import top.ceroxe.mcvulkanrt.MCVulkanRT;

import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Process-local monotonic clock shared by every RT takeover layer.
 *
 * <p>Wall-clock log prefixes are too coarse for queue causality and can move when
 * the system clock is adjusted. All takeover diagnostics use this origin so a
 * smoke parser can subtract Minecraft, bridge, native, and presentation events
 * without correlating independent clocks.</p>
 */
public final class RtTakeoverTimeline {
    private static final long ORIGIN_NANOS = System.nanoTime();
    private static final boolean EDGE_LOGGING_ENABLED =
            Boolean.getBoolean("mcvulkanrt.takeoverFlightRecorder.enabled");
    private static final boolean VERBOSE_IO_ENABLED =
            Boolean.getBoolean("mcvulkanrt.takeoverFlightRecorder.verboseIo");
    private static final Set<String> OBSERVED_EDGE_KEYS = ConcurrentHashMap.newKeySet();
    private static final AsyncDiagnosticSink ASYNC_DIAGNOSTICS = new AsyncDiagnosticSink(512);

    private RtTakeoverTimeline() {
    }

    public static long elapsedMillis() {
        return Math.max(0L, (System.nanoTime() - ORIGIN_NANOS) / 1_000_000L);
    }

    public static void resetEdges() {
        if (EDGE_LOGGING_ENABLED) {
            OBSERVED_EDGE_KEYS.clear();
        }
    }

    public static void logEdge(String edge, String details) {
        if (!EDGE_LOGGING_ENABLED) {
            return;
        }
        if (!VERBOSE_IO_ENABLED && !OBSERVED_EDGE_KEYS.add("edge:" + edge)) {
            return;
        }
        ASYNC_DIAGNOSTICS.offer(new DiagnosticEntry(
                false,
                "rt takeover edge: T=" + elapsedMillis() + "ms, edge=" + edge + ", "
                        + normalizedDetails(details)
        ));
    }

    public static void logEdgeOnce(String key, String edge, String details) {
        if (EDGE_LOGGING_ENABLED && OBSERVED_EDGE_KEYS.add(key)) {
            logEdge(edge, details);
        }
    }

    /**
     * Writes a deliberately rate-limited smoke aggregate without participating
     * in edge de-duplication.  Callers must keep the hot path allocation-free
     * and invoke this only at their own fixed reporting boundary.
     */
    public static void logSmokeAggregate(String aggregate, String details) {
        if (!EDGE_LOGGING_ENABLED) {
            return;
        }
        ASYNC_DIAGNOSTICS.offer(new DiagnosticEntry(
                false,
                "rt smoke aggregate: T=" + elapsedMillis() + "ms, aggregate=" + aggregate + ", "
                        + normalizedDetails(details)
        ));
    }

    /** Moves rare host-stall formatting and Log4j I/O off the render thread. */
    public static void logCommandHostStall(
            String thread,
            long commandPool,
            String stage,
            long waitNanos,
            long workNanos
    ) {
        ASYNC_DIAGNOSTICS.offer(new DiagnosticEntry(
                true,
                "rt command host stall: T=" + elapsedMillis()
                        + "ms, thread=" + thread
                        + ", commandPool=0x" + Long.toHexString(commandPool)
                        + ", stage=" + stage
                        + ", waitMicros=" + waitNanos / 1_000L
                        + ", workMicros=" + workNanos / 1_000L
        ));
    }

    private static String normalizedDetails(String details) {
        return details == null || details.isBlank() ? "details=none" : details;
    }

    public static boolean verboseIoEnabled() {
        return VERBOSE_IO_ENABLED;
    }

    /**
     * Exposes the smoke switch to bounded aggregate diagnostics.  Producers
     * still use their allocation-free flight recorders; this is deliberately
     * not a general runtime logging flag.
     */
    public static boolean edgeLoggingEnabled() {
        return EDGE_LOGGING_ENABLED;
    }

    record DiagnosticEntry(boolean warning, String message) {
        DiagnosticEntry {
            if (message == null || message.isBlank()) {
                throw new IllegalArgumentException("diagnostic message must not be blank");
            }
        }
    }

    /**
     * Bounded single-consumer sink. Producers never wait for console/file I/O;
     * overload is explicit through a cumulative dropped count on the next
     * successfully written message.
     */
    static final class AsyncDiagnosticSink {
        private final ArrayBlockingQueue<DiagnosticEntry> queue;
        private final AtomicLong dropped = new AtomicLong();
        private final AtomicBoolean started = new AtomicBoolean();

        AsyncDiagnosticSink(int capacity) {
            if (capacity < 1) {
                throw new IllegalArgumentException("diagnostic queue capacity must be positive");
            }
            queue = new ArrayBlockingQueue<>(capacity);
        }

        boolean offer(DiagnosticEntry entry) {
            return offer(entry, true);
        }

        boolean offerWithoutConsumerForTest(DiagnosticEntry entry) {
            return offer(entry, false);
        }

        DiagnosticEntry pollForTest() {
            return queue.poll();
        }

        private boolean offer(DiagnosticEntry entry, boolean startConsumer) {
            if (entry == null) {
                throw new IllegalArgumentException("diagnostic entry must not be null");
            }
            if (startConsumer) {
                startConsumer();
            }
            if (queue.offer(entry)) {
                return true;
            }
            dropped.incrementAndGet();
            return false;
        }

        int pending() {
            return queue.size();
        }

        long dropped() {
            return dropped.get();
        }

        private void startConsumer() {
            if (!started.compareAndSet(false, true)) {
                return;
            }
            Thread consumer = new Thread(this::consume, "MCVulkanRT-DiagnosticLog");
            consumer.setDaemon(true);
            consumer.setPriority(Thread.MIN_PRIORITY);
            consumer.start();
        }

        private void consume() {
            while (true) {
                try {
                    DiagnosticEntry entry = queue.take();
                    long droppedBefore = dropped.getAndSet(0L);
                    String message = droppedBefore == 0L
                            ? entry.message()
                            : entry.message() + ", asyncDiagnosticDropped=" + droppedBefore;
                    if (entry.warning()) {
                        MCVulkanRT.LOGGER.warn(message);
                    } else {
                        MCVulkanRT.LOGGER.info(message);
                    }
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return;
                } catch (RuntimeException | LinkageError ignored) {
                    /* Diagnostics must never terminate renderer ownership. */
                }
            }
        }
    }
}
