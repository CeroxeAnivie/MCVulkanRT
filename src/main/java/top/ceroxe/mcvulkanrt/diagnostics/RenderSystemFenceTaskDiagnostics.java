package top.ceroxe.mcvulkanrt.diagnostics;

import jdk.jfr.Category;
import jdk.jfr.Event;
import jdk.jfr.Label;
import jdk.jfr.Name;
import jdk.jfr.StackTrace;
import top.ceroxe.mcvulkanrt.MCVulkanRT;

import java.lang.StackWalker.StackFrame;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;

/**
 * Attributes Mojang's fenced OpenGL readback callbacks without changing their
 * FIFO ownership or completion semantics.
 *
 * <p>The diagnostic is deliberately smoke-only. Capturing an enqueue stack is
 * valuable causality evidence but is not acceptable work in the production
 * frame path, so the disabled branch returns before allocating metadata.</p>
 */
public final class RenderSystemFenceTaskDiagnostics {
    static final String ENABLED_PROPERTY = "mcvulkanrt.takeoverFlightRecorder.enabled";
    private static final long JFR_THRESHOLD_NANOS = Duration.ofMillis(1L).toNanos();
    private static final long LOG_THRESHOLD_NANOS = Duration.ofMillis(10L).toNanos();
    private static final int MAX_STACK_FRAMES = 16;
    private static final StackWalker STACK_WALKER = StackWalker.getInstance();
    private static final AtomicLong NEXT_SEQUENCE = new AtomicLong();
    private static final ThreadLocal<Deque<TaskMetadata>> TASKS = ThreadLocal.withInitial(ArrayDeque::new);
    private static final ThreadLocal<DrainSample> ACTIVE_DRAIN = new ThreadLocal<>();

    private RenderSystemFenceTaskDiagnostics() {
    }

    public static void taskQueued(Runnable callback) {
        if (!enabled()) {
            return;
        }
        long sequence = NEXT_SEQUENCE.incrementAndGet();
        String callbackClass = callback == null ? "null" : callback.getClass().getName();
        String enqueueStack = STACK_WALKER.walk(frames -> frames
                .dropWhile(RenderSystemFenceTaskDiagnostics::isDiagnosticFrame)
                .limit(MAX_STACK_FRAMES)
                .map(RenderSystemFenceTaskDiagnostics::formatFrame)
                .collect(Collectors.joining(" <- ")));
        TASKS.get().addLast(new TaskMetadata(sequence, System.nanoTime(), callbackClass, enqueueStack));
    }

    public static boolean awaitFence(FenceWait operation) {
        if (!enabled()) {
            return operation.await();
        }
        TaskMetadata task = TASKS.get().peekFirst();
        long started = System.nanoTime();
        boolean completed = operation.await();
        long durationNanos = System.nanoTime() - started;
        DrainSample drain = ACTIVE_DRAIN.get();
        if (drain != null) {
            drain.recordFence(task, durationNanos, completed);
        }
        record(task, "fencePoll", durationNanos, completed, null);
        return completed;
    }

    public static void runCallback(Runnable callback) {
        if (!enabled()) {
            callback.run();
            return;
        }
        Deque<TaskMetadata> tasks = TASKS.get();
        TaskMetadata task = tasks.peekFirst();
        long started = System.nanoTime();
        try {
            callback.run();
            long durationNanos = System.nanoTime() - started;
            DrainSample drain = ACTIVE_DRAIN.get();
            if (drain != null) {
                drain.recordCallback(task, durationNanos, true);
            }
            record(task, "callback", durationNanos, true, null);
            removeCompletedTask(tasks, task);
        } catch (RuntimeException | Error failure) {
            long durationNanos = System.nanoTime() - started;
            DrainSample drain = ACTIVE_DRAIN.get();
            if (drain != null) {
                drain.recordCallback(task, durationNanos, false);
            }
            record(task, "callback", durationNanos, false, failure.getClass().getName());
            throw failure;
        }
    }

    public static void beginDrain() {
        if (!enabled()) {
            return;
        }
        Deque<TaskMetadata> tasks = TASKS.get();
        if (tasks.isEmpty()) {
            return;
        }
        ACTIVE_DRAIN.set(new DrainSample(System.nanoTime(), tasks.size()));
    }

    public static void endDrain() {
        if (!enabled()) {
            return;
        }
        DrainSample drain = ACTIVE_DRAIN.get();
        ACTIVE_DRAIN.remove();
        if (drain == null) {
            return;
        }
        long durationNanos = System.nanoTime() - drain.startedNanos;
        if (durationNanos < JFR_THRESHOLD_NANOS && drain.failures == 0) {
            return;
        }
        int endingDepth = TASKS.get().size();
        String sources = drain.sourceStats.entrySet().stream()
                .map(entry -> entry.getKey() + "=" + entry.getValue().asLogFragment())
                .collect(Collectors.joining(",", "{", "}"));

        FenceTaskDrainEvent event = new FenceTaskDrainEvent();
        event.durationMicros = nanosToMicros(durationNanos);
        event.startingDepth = drain.startingDepth;
        event.endingDepth = endingDepth;
        event.fencePolls = drain.fencePolls;
        event.incompleteFencePolls = drain.incompleteFencePolls;
        event.callbacks = drain.callbacks;
        event.failures = drain.failures;
        event.fenceMicros = nanosToMicros(drain.fenceNanos);
        event.callbackMicros = nanosToMicros(drain.callbackNanos);
        event.maxFenceMicros = nanosToMicros(drain.maxFenceNanos);
        event.maxCallbackMicros = nanosToMicros(drain.maxCallbackNanos);
        event.sources = sources;
        event.commit();

        if (durationNanos >= LOG_THRESHOLD_NANOS || drain.failures > 0) {
            MCVulkanRT.LOGGER.warn(
                    "render fence task drain stall: durationMicros={}, startingDepth={}, endingDepth={}, "
                            + "fencePolls={}, incompleteFencePolls={}, callbacks={}, failures={}, "
                            + "fenceMicros={}, callbackMicros={}, maxFenceMicros={}, maxCallbackMicros={}, sources={}",
                    nanosToMicros(durationNanos),
                    drain.startingDepth,
                    endingDepth,
                    drain.fencePolls,
                    drain.incompleteFencePolls,
                    drain.callbacks,
                    drain.failures,
                    nanosToMicros(drain.fenceNanos),
                    nanosToMicros(drain.callbackNanos),
                    nanosToMicros(drain.maxFenceNanos),
                    nanosToMicros(drain.maxCallbackNanos),
                    sources
            );
        }
    }

    static void resetForTest() {
        TASKS.remove();
        ACTIVE_DRAIN.remove();
    }

    static List<String> pendingTasksForTest() {
        return TASKS.get().stream().map(TaskMetadata::callbackClass).toList();
    }

    private static void removeCompletedTask(Deque<TaskMetadata> tasks, TaskMetadata task) {
        if (task == null) {
            return;
        }
        TaskMetadata removed = tasks.pollFirst();
        if (removed != task) {
            tasks.clear();
            MCVulkanRT.LOGGER.error(
                    "render fence task diagnostic FIFO divergence: expectedSequence={}, removedSequence={}",
                    task.sequence(),
                    removed == null ? -1L : removed.sequence()
            );
        }
    }

    private static void record(
            TaskMetadata task,
            String phase,
            long durationNanos,
            boolean completed,
            String failureClass
    ) {
        if (durationNanos < JFR_THRESHOLD_NANOS && completed && failureClass == null) {
            return;
        }
        long now = System.nanoTime();
        long sequence = task == null ? -1L : task.sequence();
        long queueAgeNanos = task == null ? -1L : Math.max(0L, now - task.enqueueNanos());
        String callbackClass = task == null ? "unattributed" : task.callbackClass();
        String enqueueStack = task == null ? "unattributed" : task.enqueueStack();
        int queueDepth = TASKS.get().size();

        FenceTaskEvent event = new FenceTaskEvent();
        event.sequence = sequence;
        event.phase = phase;
        event.durationMicros = nanosToMicros(durationNanos);
        event.queueAgeMicros = queueAgeNanos < 0L ? -1L : nanosToMicros(queueAgeNanos);
        event.queueDepth = queueDepth;
        event.completed = completed;
        event.callbackClass = callbackClass;
        event.enqueueStack = enqueueStack;
        event.failureClass = failureClass == null ? "none" : failureClass;
        event.commit();

        if (durationNanos >= LOG_THRESHOLD_NANOS || failureClass != null) {
            MCVulkanRT.LOGGER.warn(
                    "render fence task stall: sequence={}, phase={}, durationMicros={}, queueAgeMicros={}, "
                            + "queueDepth={}, completed={}, callbackClass={}, failureClass={}, enqueueStack={}",
                    sequence,
                    phase,
                    nanosToMicros(durationNanos),
                    queueAgeNanos < 0L ? -1L : nanosToMicros(queueAgeNanos),
                    queueDepth,
                    completed,
                    callbackClass,
                    failureClass == null ? "none" : failureClass,
                    enqueueStack
            );
        }
    }

    private static boolean enabled() {
        return Boolean.getBoolean(ENABLED_PROPERTY);
    }

    private static boolean isDiagnosticFrame(StackFrame frame) {
        String owner = frame.getClassName();
        return owner.equals(RenderSystemFenceTaskDiagnostics.class.getName())
                || owner.startsWith("top.ceroxe.mcvulkanrt.mixin.RenderSystem");
    }

    private static String formatFrame(StackFrame frame) {
        return frame.getClassName() + "." + frame.getMethodName() + ":" + frame.getLineNumber();
    }

    private static long nanosToMicros(long nanos) {
        return nanos / 1_000L;
    }

    @FunctionalInterface
    public interface FenceWait {
        boolean await();
    }

    private record TaskMetadata(long sequence, long enqueueNanos, String callbackClass, String enqueueStack) {
        private String sourceKey() {
            return callbackClass + " @ " + enqueueStack;
        }
    }

    private static final class DrainSample {
        private final long startedNanos;
        private final int startingDepth;
        private final Map<String, SourceStats> sourceStats = new LinkedHashMap<>();
        private long fenceNanos;
        private long callbackNanos;
        private long maxFenceNanos;
        private long maxCallbackNanos;
        private int fencePolls;
        private int incompleteFencePolls;
        private int callbacks;
        private int failures;

        private DrainSample(long startedNanos, int startingDepth) {
            this.startedNanos = startedNanos;
            this.startingDepth = startingDepth;
        }

        private void recordFence(TaskMetadata task, long durationNanos, boolean completed) {
            fencePolls++;
            fenceNanos += durationNanos;
            maxFenceNanos = Math.max(maxFenceNanos, durationNanos);
            if (!completed) {
                incompleteFencePolls++;
            }
            source(task).recordFence(durationNanos, completed);
        }

        private void recordCallback(TaskMetadata task, long durationNanos, boolean completed) {
            callbacks++;
            callbackNanos += durationNanos;
            maxCallbackNanos = Math.max(maxCallbackNanos, durationNanos);
            if (!completed) {
                failures++;
            }
            source(task).recordCallback(durationNanos, completed);
        }

        private SourceStats source(TaskMetadata task) {
            String key = task == null ? "unattributed" : task.sourceKey();
            return sourceStats.computeIfAbsent(key, ignored -> new SourceStats());
        }
    }

    private static final class SourceStats {
        private long fenceNanos;
        private long callbackNanos;
        private int fencePolls;
        private int incompleteFencePolls;
        private int callbacks;
        private int failures;

        private void recordFence(long durationNanos, boolean completed) {
            fencePolls++;
            fenceNanos += durationNanos;
            if (!completed) {
                incompleteFencePolls++;
            }
        }

        private void recordCallback(long durationNanos, boolean completed) {
            callbacks++;
            callbackNanos += durationNanos;
            if (!completed) {
                failures++;
            }
        }

        private String asLogFragment() {
            return "stats{fencePolls=" + fencePolls
                    + ", incompleteFencePolls=" + incompleteFencePolls
                    + ", callbacks=" + callbacks
                    + ", failures=" + failures
                    + ", fenceMicros=" + nanosToMicros(fenceNanos)
                    + ", callbackMicros=" + nanosToMicros(callbackNanos)
                    + "}";
        }
    }

    @Name("top.ceroxe.mcvulkanrt.RenderFenceTask")
    @Label("Render Fence Task Phase")
    @Category({"MCVulkanRT", "Smoke"})
    @StackTrace(false)
    static final class FenceTaskEvent extends Event {
        long sequence;
        String phase;
        long durationMicros;
        long queueAgeMicros;
        int queueDepth;
        boolean completed;
        String callbackClass;
        String enqueueStack;
        String failureClass;
    }

    @Name("top.ceroxe.mcvulkanrt.RenderFenceTaskDrain")
    @Label("Render Fence Task Drain")
    @Category({"MCVulkanRT", "Smoke"})
    @StackTrace(false)
    static final class FenceTaskDrainEvent extends Event {
        long durationMicros;
        int startingDepth;
        int endingDepth;
        int fencePolls;
        int incompleteFencePolls;
        int callbacks;
        int failures;
        long fenceMicros;
        long callbackMicros;
        long maxFenceMicros;
        long maxCallbackMicros;
        String sources;
    }
}
