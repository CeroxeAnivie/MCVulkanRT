package top.ceroxe.mcvulkanrt.renderer;

import top.ceroxe.mcvulkanrt.MCVulkanRT;

import java.util.Arrays;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;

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
    private static final ThreadLocal<FrameSample> CURRENT = ThreadLocal.withInitial(FrameSample::new);
    private static final StageTiming[] STAGE_TIMINGS = Arrays.stream(Stage.values())
            .map(StageTiming::new)
            .toArray(StageTiming[]::new);
    private static final StageTiming TOTAL_TIMING = new StageTiming(null);
    private static final AtomicLong frames = new AtomicLong();
    private static final AtomicLong slowFrames = new AtomicLong();
    private static final AtomicLong observedFrames = new AtomicLong();
    private static volatile FrameSummary latest = FrameSummary.empty();

    private MinecraftRenderFrameTiming() {
    }

    public static void beginFrame() {
        FrameSample sample = CURRENT.get();
        if (!shouldSampleFrame(observedFrames.incrementAndGet(), sampleInterval())) {
            sample.clear();
            return;
        }
        sample.begin(System.nanoTime(), observedFrames.get());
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
        FrameSample sample = CURRENT.get();
        if (!sample.active()) {
            return;
        }
        FrameSummary summary = sample.finish(System.nanoTime());
        latest = summary;
        if (!summary.valid()) {
            return;
        }

        long frameCount = frames.incrementAndGet();
        TOTAL_TIMING.record(summary.totalNanos());
        for (Stage stage : Stage.values()) {
            STAGE_TIMINGS[stage.ordinal()].record(summary.stageNanos(stage));
        }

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

    static boolean shouldSampleFrame(long frame, long interval) {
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

        private void begin(long now, long sequence) {
            frameStartNanos = now;
            frameSequence = sequence;
            Arrays.fill(stageStarts, 0L);
            Arrays.fill(stageNanos, 0L);
        }

        private boolean active() {
            return frameStartNanos > 0L;
        }

        private long frameSequence() {
            return frameSequence;
        }

        private void clear() {
            frameStartNanos = 0L;
            frameSequence = 0L;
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

        private FrameSummary finish(long now) {
            if (frameStartNanos <= 0L || now < frameStartNanos) {
                return FrameSummary.empty();
            }
            for (Stage stage : Stage.values()) {
                endStage(stage, now);
            }
            FrameSummary summary = new FrameSummary(frameSequence, now - frameStartNanos, stageNanos.clone(), true);
            frameStartNanos = 0L;
            frameSequence = 0L;
            return summary;
        }
    }

    public record FrameSummary(long frameSequence, long totalNanos, long[] stageNanos, boolean valid) {
        public FrameSummary {
            if (frameSequence < 0L) {
                throw new IllegalArgumentException("frameSequence must not be negative");
            }
            stageNanos = stageNanos == null ? new long[Stage.values().length] : stageNanos.clone();
        }

        static FrameSummary empty() {
            return new FrameSummary(0L, 0L, new long[Stage.values().length], false);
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
