package top.ceroxe.mcvulkanrt.renderer.orchestration.takeover;

import top.ceroxe.mcvulkanrt.renderer.diagnostics.RtTakeoverTimeline;

import top.ceroxe.mcvulkanrt.renderer.RendererCore;
import top.ceroxe.mcvulkanrt.renderer.RendererDiagnosticSnapshot;
import top.ceroxe.mcvulkanrt.renderer.RendererTelemetry;
import top.ceroxe.mcvulkanrt.renderer.LevelRendererStageTiming;
import top.ceroxe.mcvulkanrt.renderer.MinecraftFramePacingPolicy;

import top.ceroxe.mcvulkanrt.MCVulkanRT;

import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;

import jdk.jfr.Category;
import jdk.jfr.Event;
import jdk.jfr.Label;
import jdk.jfr.Name;
import jdk.jfr.StackTrace;

/**
 * Render-thread timing for Minecraft's outer {@code renderFrame} loop.
 *
 * <p>{@link RendererCore}'s frame-end timing intentionally measures RT update
 * ingestion. It does not include Minecraft's final command submission,
 * {@code GpuSurface.present()}, or frame limiter. The 60 FPS failure mode lives
 * in that outer shell, so this class keeps a separate UE-style present timing
 * breakdown without mixing it into RT scene readiness logic.</p>
 */
public final class MinecraftRenderFrameTiming {
    public static final String ENABLED_PROPERTY = "mcvulkanrt.mcFrameTiming.enabled";
    public static final String SLOW_FRAME_MICROS_PROPERTY = "mcvulkanrt.mcFrameTiming.slowFrameMicros";
    public static final String LOG_INTERVAL_PROPERTY = "mcvulkanrt.mcFrameTiming.logInterval";
    public static final String SAMPLE_INTERVAL_PROPERTY = "mcvulkanrt.mcFrameTiming.sampleInterval";

    private static final long DEFAULT_SLOW_FRAME_MICROS = 1_000L;
    private static final long DEFAULT_LOG_INTERVAL = 30L;
    private static final long DEFAULT_SMOKE_LOG_INTERVAL = 1_000L;
    private static final long DEFAULT_SAMPLE_INTERVAL = 64L;
    private static final long LOW_FPS_WINDOW_NANOS = 250_000_000L;
    static final long COMPLETED_FRAME_WINDOW_NANOS = 200_000_000L;
    private static final long SEVERE_VISIBLE_STALL_NANOS = 50_000_000L;
    private static final List<GarbageCollectorMXBean> GC_BEANS = ManagementFactory.getGarbageCollectorMXBeans();
    private static final ThreadMXBean THREAD_MX_BEAN = ManagementFactory.getThreadMXBean();
    private static final boolean THREAD_CPU_TIME_SUPPORTED = THREAD_MX_BEAN.isCurrentThreadCpuTimeSupported();
    private static final ThreadLocal<FrameSample> CURRENT = ThreadLocal.withInitial(FrameSample::new);
    private static final StageTiming[] STAGE_TIMINGS = Arrays.stream(Stage.values())
            .map(StageTiming::new)
            .toArray(StageTiming[]::new);
    private static final StageTiming TOTAL_TIMING = new StageTiming(null);
    private static final AtomicLong frames = new AtomicLong();
    private static final AtomicLong slowFrames = new AtomicLong();
    private static final AtomicLong observedFrames = new AtomicLong();
    private static volatile FrameSummary latest = FrameSummary.empty();
    private static volatile String latestCompletedWindowLowFps = "0.0";
    private static volatile long latestCompletedFrameAverageNanos;
    private static long smokeWindowStartNanos;
    private static long smokeWindowFrames;
    private static long smokeWindowTotalNanos;
    private static long smokeWindowUnaccountedNanos;
    private static long smokeLowFpsWindows;
    private static long smokeLowFpsMaxIntervalNanos;
    private static long smokeLowFpsMaxOutsideFrameNanos;
    private static double smokeMinimumLowFps = Double.POSITIVE_INFINITY;
    private static FrameSummary smokeLowFpsSlowestFrame = FrameSummary.empty();
    private static long previousFrameStartNanos;
    private static volatile FrameSummary previousCompletedFrame = FrameSummary.empty();
    private static final LowFpsWindow LOW_FPS_WINDOW = new LowFpsWindow();
    private static final CompletedFrameRateWindow COMPLETED_FRAME_RATE_WINDOW = new CompletedFrameRateWindow();
    private static final long[] smokeWindowStageNanos = new long[Stage.values().length];

    private MinecraftRenderFrameTiming() {
    }

    public static void beginFrame() {
        FrameSample sample = CURRENT.get();
        long now = System.nanoTime();
        long intervalNanos = previousFrameStartNanos == 0L ? 0L : Math.max(0L, now - previousFrameStartNanos);
        previousFrameStartNanos = now;
        recordLowFpsWindow(now, intervalNanos, previousCompletedFrame);
        long observedFrame = observedFrames.incrementAndGet();
        boolean severeVisibleStall = intervalNanos >= SEVERE_VISIBLE_STALL_NANOS
                && MCVulkanRT.diagnostics().diagnosticsSnapshot().renderReplacementFrames() > 0L;
        boolean lowFpsEvidenceEnabled = RtTakeoverTimeline.edgeLoggingEnabled();
        if (!lowFpsEvidenceEnabled && !severeVisibleStall && !shouldSampleFrame(observedFrame, sampleInterval())) {
            sample.clear();
            return;
        }
        sample.begin(now, observedFrame, intervalNanos, severeVisibleStall, previousCompletedFrame);
    }

    public static void beginStage(Stage stage) {
        FrameSample sample = CURRENT.get();
        if (sample.active()) {
            sample.beginStage(stage, System.nanoTime());
        }
    }

    public static void endStage(Stage stage) {
        FrameSample sample = CURRENT.get();
        if (sample.active()) {
            sample.endStage(stage, System.nanoTime());
        }
    }

    public static void endFrame() {
        latestCompletedFrameAverageNanos = COMPLETED_FRAME_RATE_WINDOW.observe(System.nanoTime());
        FrameSample sample = CURRENT.get();
        if (!sample.active()) {
            return;
        }
        FrameSummary summary = sample.finish();
        latest = summary;
        if (!summary.valid()) {
            return;
        }

        long frameCount = frames.incrementAndGet();
        TOTAL_TIMING.record(summary.totalNanos());
        for (Stage stage : Stage.values()) {
            STAGE_TIMINGS[stage.ordinal()].record(summary.stageNanos(stage));
        }
        recordSmokeWindow(summary);
        if (sample.severeVisibleStall()) {
            logSevereVisibleStall(sample.intervalNanos(), sample.previousFrame(), summary);
        }
        previousCompletedFrame = summary;

        boolean slow = summary.totalMicros() >= slowFrameMicros();
        long slowCount = slow ? slowFrames.incrementAndGet() : slowFrames.get();
        long interval = logInterval();
        if (frameCount <= 4L || (slow && (slowCount <= 4L || slowCount % interval == 0L))
                || frameCount % Math.max(interval * 20L, interval) == 0L) {
            MCVulkanRT.LOGGER.info(
                    "mc render-frame timing: reason={}, frame={}, slowFrames={}, {}, {}",
                    slow ? "slowFrame" : "sample",
                    frameCount,
                    slowCount,
                    summary.asLogFragment(),
                    MinecraftFramePacingPolicy.summary()
            );
        }
    }

    private static void logSevereVisibleStall(
            long intervalNanos,
            FrameSummary previousFrame,
            FrameSummary recoveryFrame
    ) {
        long gcCollections = gcCollectionCount();
        long gcMillis = gcCollectionMillis();
        Runtime runtime = Runtime.getRuntime();
        long heapUsedBytes = runtime.totalMemory() - runtime.freeMemory();
        RendererDiagnosticSnapshot diagnostics = MCVulkanRT.diagnostics().diagnosticsSnapshot();
        String runtimeState = diagnostics.runtimeActivity().asLogFragment();
        String presentationState = diagnostics.presentation().asLogFragment();
        MCVulkanRT.LOGGER.warn(
                "rt visible stall evidence: intervalMicros={}, intervalMillis={}, gcCollectionsTotal={}, gcMillisTotal={}, heapUsedMiB={}, previous={}, recovery={}, runtime={}, presentation={}",
                intervalNanos / 1_000L,
                intervalNanos / 1_000_000L,
                gcCollections,
                gcMillis,
                heapUsedBytes / (1024L * 1024L),
                previousFrame.asLogFragment(),
                recoveryFrame.asLogFragment(),
                runtimeState,
                presentationState
        );
        VisibleStallEvent event = new VisibleStallEvent();
        event.intervalMicros = intervalNanos / 1_000L;
        event.previousFrameTotalMicros = previousFrame.totalMicros();
        event.recoveryFrameTotalMicros = recoveryFrame.totalMicros();
        event.gcCollectionsTotal = gcCollections;
        event.gcMillisTotal = gcMillis;
        event.heapUsedBytes = heapUsedBytes;
        event.previousFrameStages = previousFrame.asLogFragment();
        event.previousLevelRendererStages = LevelRendererStageTiming.completedFrameAsLogFragment(
                previousFrame.frameSequence()
        );
        event.recoveryFrameStages = recoveryFrame.asLogFragment();
        event.runtimeState = runtimeState;
        event.presentationState = presentationState;
        event.commit();
    }

    /**
     * Records the acceptance metric independently from the sampled stage
     * profiler. The hot path is allocation-free; only the four window closes
     * per second format text and commit JFR data.
     */
    private static void recordLowFpsWindow(long nowNanos, long intervalNanos, FrameSummary previousFrame) {
        LowFpsWindowObservation observation = LOW_FPS_WINDOW.observe(nowNanos, intervalNanos, previousFrame);
        boolean causalityEnabled = RtTakeoverTimeline.edgeLoggingEnabled();
        if (causalityEnabled && observation.newMaximum()) {
            commitSlowFrameCandidate(nowNanos, intervalNanos, previousFrame);
        }
        LowFpsWindowSnapshot completed = observation.completedWindow();
        if (completed == null) {
            return;
        }
        latestCompletedWindowLowFps = RendererTelemetry.fpsString(completed.maxIntervalNanos());
        if (!causalityEnabled) {
            return;
        }
        smokeLowFpsWindows++;
        if (completed.maxIntervalNanos() > smokeLowFpsMaxIntervalNanos) {
            smokeLowFpsMaxIntervalNanos = completed.maxIntervalNanos();
            smokeLowFpsMaxOutsideFrameNanos = completed.outsideFrameNanos();
            smokeLowFpsSlowestFrame = completed.slowestPreviousFrame();
        }
        smokeMinimumLowFps = Math.min(smokeMinimumLowFps, completed.lowFps());
        LowFpsWindowEvent event = new LowFpsWindowEvent();
        event.windowNanos = completed.windowNanos();
        event.frames = completed.frames();
        event.maxIntervalNanos = completed.maxIntervalNanos();
        event.outsideFrameNanos = completed.outsideFrameNanos();
        event.lowFps = completed.lowFps();
        populateLowFpsWindowEvent(event, completed.slowestPreviousFrame());
        event.commit();
    }

    /**
     * Anchors a newly observed window maximum to the frame boundary where it
     * became known. Offline analysis subtracts {@code intervalNanos} from the
     * JFR timestamp to recover the exact interval occupied by the previous
     * frame and can therefore intersect it with GC and blocking events.
     *
     * <p>This path runs only when a 250 ms window establishes a new maximum;
     * ordinary frames allocate no event and perform no string formatting.</p>
     */
    private static void commitSlowFrameCandidate(long boundaryNanos, long intervalNanos, FrameSummary frame) {
        SlowFrameCandidateEvent event = new SlowFrameCandidateEvent();
        event.intervalNanos = intervalNanos;
        event.outsideFrameNanos = Math.max(0L, intervalNanos - frame.totalNanos());
        event.previousFrameSequence = frame.frameSequence();
        event.previousFrameTotalNanos = frame.totalNanos();
        event.previousFrameThreadCpuNanos = frame.threadCpuNanos();
        event.previousFrameOffCpuNanos = frame.threadCpuNanos() == 0L
                ? -1L
                : Math.max(0L, frame.totalNanos() - frame.threadCpuNanos());
        event.gameExtractNanos = frame.stageNanos(Stage.GAME_EXTRACT);
        event.executePendingTasksNanos = frame.stageNanos(Stage.EXECUTE_PENDING_TASKS);
        event.gameRenderNanos = frame.stageNanos(Stage.GAME_RENDER);
        event.gameLevelWorldNanos = frame.stageNanos(Stage.GAME_LEVEL_WORLD);
        event.surfaceBlitNanos = frame.stageNanos(Stage.SURFACE_BLIT);
        event.submitNanos = frame.stageNanos(Stage.SUBMIT);
        event.surfacePresentNanos = frame.stageNanos(Stage.SURFACE_PRESENT);
        event.frameEndFlushNanos = frame.stageNanos(Stage.FRAME_END_FLUSH);
        event.frameEndRtCoreNanos = frame.stageNanos(Stage.FRAME_END_RT_CORE);
        event.frameEndSmokeNanos = frame.stageNanos(Stage.FRAME_END_SMOKE);
        event.levelRendererStages = LevelRendererStageTiming.completedFrameAsLogFragment(frame.frameSequence());
        event.boundaryCommitDelayNanos = Math.max(0L, System.nanoTime() - boundaryNanos);
        event.commit();
    }

    private static void populateLowFpsWindowEvent(LowFpsWindowEvent event, FrameSummary frame) {
        event.slowestPreviousFrameSequence = frame.frameSequence();
        event.slowestPreviousFrameTotalNanos = frame.totalNanos();
        event.gameExtractNanos = frame.stageNanos(Stage.GAME_EXTRACT);
        event.executePendingTasksNanos = frame.stageNanos(Stage.EXECUTE_PENDING_TASKS);
        event.gameRenderNanos = frame.stageNanos(Stage.GAME_RENDER);
        event.gameLevelWorldNanos = frame.stageNanos(Stage.GAME_LEVEL_WORLD);
        event.surfaceBlitNanos = frame.stageNanos(Stage.SURFACE_BLIT);
        event.submitNanos = frame.stageNanos(Stage.SUBMIT);
        event.surfacePresentNanos = frame.stageNanos(Stage.SURFACE_PRESENT);
        event.frameEndFlushNanos = frame.stageNanos(Stage.FRAME_END_FLUSH);
        event.frameEndRtCoreNanos = frame.stageNanos(Stage.FRAME_END_RT_CORE);
        event.frameEndSmokeNanos = frame.stageNanos(Stage.FRAME_END_SMOKE);
        event.levelRendererStages = LevelRendererStageTiming.completedFrameAsLogFragment(frame.frameSequence());
    }

    private static long gcCollectionCount() {
        long total = 0L;
        for (GarbageCollectorMXBean bean : GC_BEANS) {
            total += Math.max(0L, bean.getCollectionCount());
        }
        return total;
    }

    private static long gcCollectionMillis() {
        long total = 0L;
        for (GarbageCollectorMXBean bean : GC_BEANS) {
            total += Math.max(0L, bean.getCollectionTime());
        }
        return total;
    }

    private static void recordSmokeWindow(FrameSummary summary) {
        if (!RtTakeoverTimeline.edgeLoggingEnabled()) {
            return;
        }
        long now = System.nanoTime();
        if (smokeWindowStartNanos == 0L) {
            smokeWindowStartNanos = now;
        }
        long accountedNanos = 0L;
        for (Stage stage : Stage.values()) {
            long stageNanos = Math.max(0L, summary.stageNanos(stage));
            smokeWindowStageNanos[stage.ordinal()] += stageNanos;
            accountedNanos += stageNanos;
        }
        smokeWindowFrames++;
        smokeWindowTotalNanos += summary.totalNanos();
        smokeWindowUnaccountedNanos += Math.max(0L, summary.totalNanos() - accountedNanos);
        if (now - smokeWindowStartNanos < 1_000_000_000L) {
            return;
        }
        RtTakeoverTimeline.logSmokeAggregate(
                "minecraftFrameStages",
                "windowMs=" + (now - smokeWindowStartNanos) / 1_000_000L
                        + ", frames=" + smokeWindowFrames
                        + ", fps=" + String.format(java.util.Locale.ROOT, "%.1f",
                        smokeWindowFrames * 1_000_000_000.0 / Math.max(1L, now - smokeWindowStartNanos))
                        + ", totalMicros=" + smokeWindowTotalNanos / 1_000L
                        + ", avgFrameMicros=" + smokeWindowTotalNanos / Math.max(1L, smokeWindowFrames) / 1_000L
                        + ", gameExtractMicros=" + smokeStageMicros(Stage.GAME_EXTRACT)
                        + ", executePendingTasksMicros=" + smokeStageMicros(Stage.EXECUTE_PENDING_TASKS)
                        + ", gameRenderMicros=" + smokeStageMicros(Stage.GAME_RENDER)
                        + ", gameLevelWorldMicros=" + smokeStageMicros(Stage.GAME_LEVEL_WORLD)
                        + ", surfacePresentMicros=" + smokeStageMicros(Stage.SURFACE_PRESENT)
                        + ", frameEndFlushMicros=" + smokeStageMicros(Stage.FRAME_END_FLUSH)
                        + ", frameEndRtCoreMicros=" + smokeStageMicros(Stage.FRAME_END_RT_CORE)
                        + ", frameEndSmokeMicros=" + smokeStageMicros(Stage.FRAME_END_SMOKE)
                        + ", low250Windows=" + smokeLowFpsWindows
                        + ", low250Fps=" + String.format(java.util.Locale.ROOT, "%.1f",
                        smokeLowFpsWindows == 0L ? 0.0D : smokeMinimumLowFps)
                        + ", low250MaxIntervalMicros=" + smokeLowFpsMaxIntervalNanos / 1_000L
                        + ", low250OutsideFrameMicros=" + smokeLowFpsMaxOutsideFrameNanos / 1_000L
                        + ", low250SlowestPrevious=" + smokeLowFpsSlowestFrame.asLogFragment()
                        + ", unaccountedMicros=" + smokeWindowUnaccountedNanos / 1_000L
        );
        smokeWindowStartNanos = now;
        smokeWindowFrames = 0L;
        smokeWindowTotalNanos = 0L;
        smokeWindowUnaccountedNanos = 0L;
        smokeLowFpsWindows = 0L;
        smokeLowFpsMaxIntervalNanos = 0L;
        smokeLowFpsMaxOutsideFrameNanos = 0L;
        smokeMinimumLowFps = Double.POSITIVE_INFINITY;
        smokeLowFpsSlowestFrame = FrameSummary.empty();
        Arrays.fill(smokeWindowStageNanos, 0L);
    }

    private static long smokeStageMicros(Stage stage) {
        return smokeWindowStageNanos[stage.ordinal()] / 1_000L;
    }

    public static String summary() {
        return "mcFrameTiming{frames=" + frames.get()
                + ", slowFrames=" + slowFrames.get()
                + ", latest=" + latest.asLogFragment()
                + ", total=" + TOTAL_TIMING.snapshot().asLogFragment()
                + ", configure=" + STAGE_TIMINGS[Stage.CONFIGURE.ordinal()].snapshot().asLogFragment()
                + ", acquire=" + STAGE_TIMINGS[Stage.ACQUIRE.ordinal()].snapshot().asLogFragment()
                + ", frameUpdate=" + STAGE_TIMINGS[Stage.FRAME_UPDATE.ordinal()].snapshot().asLogFragment()
                + ", gameExtract=" + STAGE_TIMINGS[Stage.GAME_EXTRACT.ordinal()].snapshot().asLogFragment()
                + ", executePendingTasks=" + STAGE_TIMINGS[Stage.EXECUTE_PENDING_TASKS.ordinal()].snapshot().asLogFragment()
                + ", gameRender=" + STAGE_TIMINGS[Stage.GAME_RENDER.ordinal()].snapshot().asLogFragment()
                + ", gameLevelSetup=" + STAGE_TIMINGS[Stage.GAME_LEVEL_SETUP.ordinal()].snapshot().asLogFragment()
                + ", gameLevelWorld=" + STAGE_TIMINGS[Stage.GAME_LEVEL_WORLD.ordinal()].snapshot().asLogFragment()
                + ", gameLevelTail=" + STAGE_TIMINGS[Stage.GAME_LEVEL_TAIL.ordinal()].snapshot().asLogFragment()
                + ", surfaceBlit=" + STAGE_TIMINGS[Stage.SURFACE_BLIT.ordinal()].snapshot().asLogFragment()
                + ", gpuQuery=" + STAGE_TIMINGS[Stage.GPU_QUERY.ordinal()].snapshot().asLogFragment()
                + ", submit=" + STAGE_TIMINGS[Stage.SUBMIT.ordinal()].snapshot().asLogFragment()
                + ", surfacePresent=" + STAGE_TIMINGS[Stage.SURFACE_PRESENT.ordinal()].snapshot().asLogFragment()
                + ", postPresent=" + STAGE_TIMINGS[Stage.POST_PRESENT.ordinal()].snapshot().asLogFragment()
                + ", tailCleanup=" + STAGE_TIMINGS[Stage.TAIL_CLEANUP.ordinal()].snapshot().asLogFragment()
                + ", frameLimiter=" + STAGE_TIMINGS[Stage.FRAME_LIMITER.ordinal()].snapshot().asLogFragment()
                + ", fpsUpdate=" + STAGE_TIMINGS[Stage.FPS_UPDATE.ordinal()].snapshot().asLogFragment()
                + ", frameEndHook=" + STAGE_TIMINGS[Stage.FRAME_END_HOOK.ordinal()].snapshot().asLogFragment()
                + ", frameEndFlush=" + STAGE_TIMINGS[Stage.FRAME_END_FLUSH.ordinal()].snapshot().asLogFragment()
                + ", frameEndRtCore=" + STAGE_TIMINGS[Stage.FRAME_END_RT_CORE.ordinal()].snapshot().asLogFragment()
                + ", frameEndSmoke=" + STAGE_TIMINGS[Stage.FRAME_END_SMOKE.ordinal()].snapshot().asLogFragment()
                + "}";
    }

    /** Latest completed sampled outer frame. The value stays invalid until the first sample ends. */
    public static FrameSummary latest() {
        return latest;
    }

    /** HUD/JFR/text diagnostics share this single completed 250 ms window. */
    public static String latestCompletedWindowLowFps() {
        return latestCompletedWindowLowFps;
    }

    /** HUD value: average duration of frames completed in the trailing 200 ms. */
    public static String latestCompletedFrameAverageFps() {
        return RendererTelemetry.fpsString(latestCompletedFrameAverageNanos);
    }

    /** Correlation id for the outer frame currently being observed on this thread. */
    public static long currentFrameSequence() {
        FrameSample sample = CURRENT.get();
        return sample.active() ? sample.frameSequence() : 0L;
    }

    private static boolean enabled() {
        return MinecraftFramePacingPolicy.booleanProperty(ENABLED_PROPERTY, true);
    }

    private static long slowFrameMicros() {
        return positiveLongProperty(SLOW_FRAME_MICROS_PROPERTY, DEFAULT_SLOW_FRAME_MICROS);
    }

    private static long logInterval() {
        long defaultInterval = MinecraftFramePacingPolicy.smokeHighFpsBenchmarkEnabled()
                ? DEFAULT_SMOKE_LOG_INTERVAL
                : DEFAULT_LOG_INTERVAL;
        return positiveLongProperty(LOG_INTERVAL_PROPERTY, defaultInterval);
    }

    private static long sampleInterval() {
        return positiveLongProperty(SAMPLE_INTERVAL_PROPERTY, DEFAULT_SAMPLE_INTERVAL);
    }

    public static boolean shouldSampleFrame(long frame, long interval) {
        if (frame <= 0L) {
            throw new IllegalArgumentException("frame must be positive");
        }
        if (interval <= 0L) {
            throw new IllegalArgumentException("interval must be positive");
        }
        return enabled() && (frame == 1L || frame % interval == 0L);
    }

    private static long positiveLongProperty(String property, long defaultValue) {
        String value = System.getProperty(property);
        if (value == null || value.isBlank()) {
            return defaultValue;
        }
        try {
            long parsed = Long.parseLong(value.trim());
            return parsed > 0L ? parsed : defaultValue;
        } catch (NumberFormatException ignored) {
            return defaultValue;
        }
    }

    public enum Stage {
        CONFIGURE,
        ACQUIRE,
        FRAME_UPDATE,
        GAME_EXTRACT,
        EXECUTE_PENDING_TASKS,
        GAME_RENDER,
        GAME_LEVEL_SETUP,
        GAME_LEVEL_WORLD,
        GAME_LEVEL_TAIL,
        SURFACE_BLIT,
        GPU_QUERY,
        SUBMIT,
        SURFACE_PRESENT,
        POST_PRESENT,
        TAIL_CLEANUP,
        FRAME_LIMITER,
        FPS_UPDATE,
        FRAME_END_HOOK,
        FRAME_END_FLUSH,
        FRAME_END_RT_CORE,
        FRAME_END_SMOKE
    }

    private static final class FrameSample {
        private final long[] stageStarts = new long[Stage.values().length];
        private final long[] stageNanos = new long[Stage.values().length];
        private long frameStartNanos;
        private long frameSequence;
        private long intervalNanos;
        private long frameStartThreadCpuNanos;
        private boolean severeVisibleStall;
        private FrameSummary previousFrame = FrameSummary.empty();

        private void begin(
                long now,
                long sequence,
                long intervalNanos,
                boolean severeVisibleStall,
                FrameSummary previousFrame
        ) {
            frameStartNanos = now;
            frameSequence = sequence;
            this.intervalNanos = intervalNanos;
            this.severeVisibleStall = severeVisibleStall;
            this.previousFrame = Objects.requireNonNull(previousFrame, "previousFrame");
            frameStartThreadCpuNanos = currentThreadCpuTime();
            Arrays.fill(stageStarts, 0L);
            Arrays.fill(stageNanos, 0L);
        }

        private boolean active() {
            return frameStartNanos > 0L;
        }

        private long frameSequence() {
            return frameSequence;
        }

        private long intervalNanos() {
            return intervalNanos;
        }

        private boolean severeVisibleStall() {
            return severeVisibleStall;
        }

        private FrameSummary previousFrame() {
            return previousFrame;
        }

        private void clear() {
            frameStartNanos = 0L;
            frameSequence = 0L;
            intervalNanos = 0L;
            frameStartThreadCpuNanos = 0L;
            severeVisibleStall = false;
            previousFrame = FrameSummary.empty();
            Arrays.fill(stageStarts, 0L);
        }

        private void beginStage(Stage stage, long now) {
            Objects.requireNonNull(stage, "stage");
            stageStarts[stage.ordinal()] = now;
        }

        private void endStage(Stage stage, long now) {
            Objects.requireNonNull(stage, "stage");
            int index = stage.ordinal();
            long start = stageStarts[index];
            if (start <= 0L || now < start) {
                return;
            }
            stageNanos[index] += now - start;
            stageStarts[index] = 0L;
        }

        private FrameSummary finish() {
            long endThreadCpuNanos = currentThreadCpuTime();
            long now = System.nanoTime();
            if (frameStartNanos <= 0L || now < frameStartNanos) {
                return FrameSummary.empty();
            }
            for (Stage stage : Stage.values()) {
                endStage(stage, now);
            }
            long threadCpuNanos = frameStartThreadCpuNanos <= 0L || endThreadCpuNanos < frameStartThreadCpuNanos
                    ? 0L
                    : endThreadCpuNanos - frameStartThreadCpuNanos;
            long wallNanos = now - frameStartNanos;
            if (threadCpuNanos > wallNanos) {
                /* Windows exposes this counter at a coarse scheduler quantum. */
                threadCpuNanos = 0L;
            }
            FrameSummary summary = new FrameSummary(
                    frameSequence,
                    wallNanos,
                    threadCpuNanos,
                    stageNanos.clone(),
                    true
            );
            frameStartNanos = 0L;
            frameStartThreadCpuNanos = 0L;
            frameSequence = 0L;
            return summary;
        }
    }

    @Name("top.ceroxe.mcvulkanrt.VisibleStall")
    @Label("MCVulkanRT Visible Stall")
    @Category({"MCVulkanRT", "Frame"})
    static final class VisibleStallEvent extends Event {
        @Label("Frame interval us") long intervalMicros;
        @Label("Previous frame body us") long previousFrameTotalMicros;
        @Label("Recovery frame body us") long recoveryFrameTotalMicros;
        @Label("GC collections total") long gcCollectionsTotal;
        @Label("GC time total ms") long gcMillisTotal;
        @Label("Heap used bytes") long heapUsedBytes;
        @Label("Previous frame stages") String previousFrameStages;
        @Label("Previous level renderer stages") String previousLevelRendererStages;
        @Label("Recovery frame stages") String recoveryFrameStages;
        @Label("RT runtime") String runtimeState;
        @Label("Presentation") String presentationState;
    }

    @Name("top.ceroxe.mcvulkanrt.LowFpsWindow")
    @Label("MCVulkanRT 250 ms Low FPS Window")
    @Category({"MCVulkanRT", "Frame"})
    @StackTrace(false)
    static final class LowFpsWindowEvent extends Event {
        @Label("Window ns") long windowNanos;
        @Label("Frames") long frames;
        @Label("Maximum frame interval ns") long maxIntervalNanos;
        @Label("Interval outside previous frame body ns") long outsideFrameNanos;
        @Label("Minimum instantaneous FPS") double lowFps;
        @Label("Slowest previous frame sequence") long slowestPreviousFrameSequence;
        @Label("Slowest previous frame total ns") long slowestPreviousFrameTotalNanos;
        @Label("Game extract ns") long gameExtractNanos;
        @Label("Execute pending tasks ns") long executePendingTasksNanos;
        @Label("Game render ns") long gameRenderNanos;
        @Label("Game level world ns") long gameLevelWorldNanos;
        @Label("Surface blit ns") long surfaceBlitNanos;
        @Label("Submit ns") long submitNanos;
        @Label("Surface present ns") long surfacePresentNanos;
        @Label("Frame-end flush ns") long frameEndFlushNanos;
        @Label("Frame-end RT core ns") long frameEndRtCoreNanos;
        @Label("Frame-end smoke ns") long frameEndSmokeNanos;
        @Label("LevelRenderer stages") String levelRendererStages;
    }

    @Name("top.ceroxe.mcvulkanrt.SlowFrameCandidate")
    @Label("MCVulkanRT Slow Frame Candidate")
    @Category({"MCVulkanRT", "Frame"})
    @StackTrace(false)
    static final class SlowFrameCandidateEvent extends Event {
        @Label("Frame interval ns") long intervalNanos;
        @Label("Frame boundary to JFR commit delay ns") long boundaryCommitDelayNanos;
        @Label("Interval outside previous frame body ns") long outsideFrameNanos;
        @Label("Previous frame sequence") long previousFrameSequence;
        @Label("Previous frame total ns") long previousFrameTotalNanos;
        @Label("Previous frame render-thread CPU ns") long previousFrameThreadCpuNanos;
        @Label("Previous frame off-CPU ns") long previousFrameOffCpuNanos;
        @Label("Game extract ns") long gameExtractNanos;
        @Label("Execute pending tasks ns") long executePendingTasksNanos;
        @Label("Game render ns") long gameRenderNanos;
        @Label("Game level world ns") long gameLevelWorldNanos;
        @Label("Surface blit ns") long surfaceBlitNanos;
        @Label("Submit ns") long submitNanos;
        @Label("Surface present ns") long surfacePresentNanos;
        @Label("Frame-end flush ns") long frameEndFlushNanos;
        @Label("Frame-end RT core ns") long frameEndRtCoreNanos;
        @Label("Frame-end smoke ns") long frameEndSmokeNanos;
        @Label("LevelRenderer stages") String levelRendererStages;
    }

    static final class LowFpsWindow {
        private long windowStartNanos;
        private long frames;
        private long maxIntervalNanos;
        private FrameSummary slowestPreviousFrame = FrameSummary.empty();

        LowFpsWindowObservation observe(long nowNanos, long intervalNanos, FrameSummary previousFrame) {
            if (nowNanos < 0L || intervalNanos < 0L) {
                throw new IllegalArgumentException("low-FPS window timestamps must not be negative");
            }
            Objects.requireNonNull(previousFrame, "previousFrame");
            if (windowStartNanos == 0L) {
                windowStartNanos = nowNanos;
            }
            boolean newMaximum = false;
            if (intervalNanos > 0L) {
                frames++;
                if (intervalNanos > maxIntervalNanos) {
                    maxIntervalNanos = intervalNanos;
                    slowestPreviousFrame = previousFrame;
                    newMaximum = true;
                }
            }
            long elapsedNanos = nowNanos - windowStartNanos;
            if (elapsedNanos < LOW_FPS_WINDOW_NANOS) {
                return new LowFpsWindowObservation(null, newMaximum);
            }
            LowFpsWindowSnapshot snapshot = new LowFpsWindowSnapshot(
                    elapsedNanos,
                    frames,
                    maxIntervalNanos,
                    Math.max(0L, maxIntervalNanos - slowestPreviousFrame.totalNanos()),
                    maxIntervalNanos == 0L ? 0.0D : 1_000_000_000.0D / maxIntervalNanos,
                    slowestPreviousFrame
            );
            windowStartNanos = nowNanos;
            frames = 0L;
            maxIntervalNanos = 0L;
            slowestPreviousFrame = FrameSummary.empty();
            return new LowFpsWindowObservation(snapshot, newMaximum);
        }
    }

    /**
     * Allocation-free trailing window keyed by frame completion, not frame
     * start. This keeps the visible FPS number aligned with work that actually
     * finished while the independent low-FPS gate still retains the worst
     * interval and its JFR causality evidence.
     */
    static final class CompletedFrameRateWindow {
        private long[] completionNanos = new long[512];
        private long[] intervalNanos = new long[512];
        private int head;
        private int size;
        private long intervalSumNanos;
        private long previousCompletionNanos;

        long observe(long nowNanos) {
            if (nowNanos < 0L) {
                throw new IllegalArgumentException("frame completion timestamp must not be negative");
            }
            if (previousCompletionNanos != 0L && nowNanos > previousCompletionNanos) {
                add(nowNanos, nowNanos - previousCompletionNanos);
            }
            previousCompletionNanos = nowNanos;
            evictCompletedAtOrBefore(nowNanos - COMPLETED_FRAME_WINDOW_NANOS);
            return size == 0 ? 0L : intervalSumNanos / size;
        }

        int size() {
            return size;
        }

        private void add(long completion, long interval) {
            if (size == completionNanos.length) {
                grow();
            }
            int tail = (head + size) % completionNanos.length;
            completionNanos[tail] = completion;
            intervalNanos[tail] = interval;
            intervalSumNanos = Math.addExact(intervalSumNanos, interval);
            size++;
        }

        private void evictCompletedAtOrBefore(long cutoffNanos) {
            while (size > 0 && completionNanos[head] <= cutoffNanos) {
                intervalSumNanos -= intervalNanos[head];
                head = (head + 1) % completionNanos.length;
                size--;
            }
        }

        private void grow() {
            int nextCapacity = Math.multiplyExact(completionNanos.length, 2);
            long[] nextCompletions = new long[nextCapacity];
            long[] nextIntervals = new long[nextCapacity];
            for (int index = 0; index < size; index++) {
                int source = (head + index) % completionNanos.length;
                nextCompletions[index] = completionNanos[source];
                nextIntervals[index] = intervalNanos[source];
            }
            completionNanos = nextCompletions;
            intervalNanos = nextIntervals;
            head = 0;
        }
    }

    record LowFpsWindowObservation(LowFpsWindowSnapshot completedWindow, boolean newMaximum) {
    }

    record LowFpsWindowSnapshot(
            long windowNanos,
            long frames,
            long maxIntervalNanos,
            long outsideFrameNanos,
            double lowFps,
            FrameSummary slowestPreviousFrame
    ) {
        LowFpsWindowSnapshot {
            Objects.requireNonNull(slowestPreviousFrame, "slowestPreviousFrame");
            if (windowNanos < 0L || frames < 0L || maxIntervalNanos < 0L || outsideFrameNanos < 0L
                    || !Double.isFinite(lowFps) || lowFps < 0.0D) {
                throw new IllegalArgumentException("invalid low-FPS window snapshot");
            }
        }
    }

    public record FrameSummary(
            long frameSequence,
            long totalNanos,
            long threadCpuNanos,
            long[] stageNanos,
            boolean valid
    ) {
        public FrameSummary {
            if (frameSequence < 0L || totalNanos < 0L || threadCpuNanos < 0L) {
                throw new IllegalArgumentException("frame timing values must not be negative");
            }
            stageNanos = stageNanos == null ? new long[Stage.values().length] : stageNanos.clone();
        }

        static FrameSummary empty() {
            return new FrameSummary(0L, 0L, 0L, new long[Stage.values().length], false);
        }

        long stageNanos(Stage stage) {
            return stageNanos[stage.ordinal()];
        }

        long totalMicros() {
            return nanosToMicros(totalNanos);
        }

        String asLogFragment() {
            long accounted = 0L;
            for (long nanos : stageNanos) {
                accounted += Math.max(0L, nanos);
            }
            long unaccounted = Math.max(0L, totalNanos - accounted);
            return "frame{seq=" + frameSequence
                    + ", valid=" + valid
                    + ", totalMicros=" + nanosToMicros(totalNanos)
                    + ", threadCpuMicros=" + nanosToMicros(threadCpuNanos)
                    + ", offCpuMicros=" + (threadCpuNanos == 0L
                            ? "unavailable"
                            : Long.toString(nanosToMicros(Math.max(0L, totalNanos - threadCpuNanos))))
                    + ", configureMicros=" + nanosToMicros(stageNanos[Stage.CONFIGURE.ordinal()])
                    + ", acquireMicros=" + nanosToMicros(stageNanos[Stage.ACQUIRE.ordinal()])
                    + ", frameUpdateMicros=" + nanosToMicros(stageNanos[Stage.FRAME_UPDATE.ordinal()])
                    + ", gameExtractMicros=" + nanosToMicros(stageNanos[Stage.GAME_EXTRACT.ordinal()])
                    + ", executePendingTasksMicros=" + nanosToMicros(stageNanos[Stage.EXECUTE_PENDING_TASKS.ordinal()])
                    + ", gameRenderMicros=" + nanosToMicros(stageNanos[Stage.GAME_RENDER.ordinal()])
                    + ", gameLevelSetupMicros=" + nanosToMicros(stageNanos[Stage.GAME_LEVEL_SETUP.ordinal()])
                    + ", gameLevelWorldMicros=" + nanosToMicros(stageNanos[Stage.GAME_LEVEL_WORLD.ordinal()])
                    + ", gameLevelTailMicros=" + nanosToMicros(stageNanos[Stage.GAME_LEVEL_TAIL.ordinal()])
                    + ", surfaceBlitMicros=" + nanosToMicros(stageNanos[Stage.SURFACE_BLIT.ordinal()])
                    + ", gpuQueryMicros=" + nanosToMicros(stageNanos[Stage.GPU_QUERY.ordinal()])
                    + ", submitMicros=" + nanosToMicros(stageNanos[Stage.SUBMIT.ordinal()])
                    + ", surfacePresentMicros=" + nanosToMicros(stageNanos[Stage.SURFACE_PRESENT.ordinal()])
                    + ", postPresentMicros=" + nanosToMicros(stageNanos[Stage.POST_PRESENT.ordinal()])
                    + ", tailCleanupMicros=" + nanosToMicros(stageNanos[Stage.TAIL_CLEANUP.ordinal()])
                    + ", frameLimiterMicros=" + nanosToMicros(stageNanos[Stage.FRAME_LIMITER.ordinal()])
                    + ", fpsUpdateMicros=" + nanosToMicros(stageNanos[Stage.FPS_UPDATE.ordinal()])
                    + ", frameEndHookMicros=" + nanosToMicros(stageNanos[Stage.FRAME_END_HOOK.ordinal()])
                    + ", frameEndFlushMicros=" + nanosToMicros(stageNanos[Stage.FRAME_END_FLUSH.ordinal()])
                    + ", frameEndRtCoreMicros=" + nanosToMicros(stageNanos[Stage.FRAME_END_RT_CORE.ordinal()])
                    + ", frameEndSmokeMicros=" + nanosToMicros(stageNanos[Stage.FRAME_END_SMOKE.ordinal()])
                    + ", unaccountedMicros=" + nanosToMicros(unaccounted)
                    + "}";
        }
    }

    private static long currentThreadCpuTime() {
        if (!THREAD_CPU_TIME_SUPPORTED) {
            return 0L;
        }
        long cpuNanos = THREAD_MX_BEAN.getCurrentThreadCpuTime();
        return Math.max(0L, cpuNanos);
    }

    private record TimingSnapshot(long samples, long lastMicros, long maxMicros, long avgMicros) {
        String asLogFragment() {
            return "{samples=" + samples
                    + ", lastMicros=" + lastMicros
                    + ", maxMicros=" + maxMicros
                    + ", avgMicros=" + avgMicros
                    + "}";
        }
    }

    private static final class StageTiming {
        private final AtomicLong samples = new AtomicLong();
        private final AtomicLong lastMicros = new AtomicLong();
        private final AtomicLong maxMicros = new AtomicLong();
        private final AtomicLong totalMicros = new AtomicLong();

        private StageTiming(Stage ignored) {
        }

        private void record(long nanos) {
            long micros = nanosToMicros(Math.max(0L, nanos));
            samples.incrementAndGet();
            lastMicros.set(micros);
            maxMicros.accumulateAndGet(micros, Math::max);
            totalMicros.addAndGet(micros);
        }

        private TimingSnapshot snapshot() {
            long count = samples.get();
            return new TimingSnapshot(
                    count,
                    lastMicros.get(),
                    maxMicros.get(),
                    count == 0L ? 0L : totalMicros.get() / count
            );
        }
    }

    private static long nanosToMicros(long nanos) {
        return nanos / 1_000L;
    }
}
