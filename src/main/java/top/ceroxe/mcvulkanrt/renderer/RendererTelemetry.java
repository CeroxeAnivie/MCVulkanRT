package top.ceroxe.mcvulkanrt.renderer;

import top.ceroxe.mcvulkanrt.diagnostics.HardwarePressureMonitor;
import top.ceroxe.mcvulkanrt.renderer.orchestration.takeover.MinecraftRenderFrameTiming;
import top.ceroxe.mcvulkanrt.renderer.scene.SceneDatabase;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Renderer telemetry：只观察，不写入 Minecraft 或 renderer 场景状态。
 *
 * <p>日志被刻意限流。frame/chunk hook 是高频入口，如果每次都写日志，会把 I/O
 * 开销伪装成 renderer 问题，污染后续性能判断。</p>
 */
public final class RendererTelemetry {
    private static final long INITIAL_VERBOSE_EVENTS = 8;
    private static final long DEFAULT_FRAME_LOG_INTERVAL = 600;
    private static final long DEFAULT_SLOW_FRAME_MILLIS = 16L;
    private static final long DEFAULT_SLOW_FRAME_NANOS = DEFAULT_SLOW_FRAME_MILLIS * 1_000_000L;
    private static final long DEFAULT_SLOW_FRAME_LOG_INTERVAL = 16L;
    private static final String FRAME_LOG_INTERVAL_PROPERTY = "mcvulkanrt.telemetry.frameLogInterval";
    private static final String SLOW_FRAME_MILLIS_PROPERTY = "mcvulkanrt.telemetry.slowFrameMillis";
    private static final String SLOW_FRAME_LOG_INTERVAL_PROPERTY =
            "mcvulkanrt.telemetry.slowFrameLogInterval";

    private final SceneDatabase sceneDatabase;
    private final HardwarePressureMonitor hardwarePressureMonitor;
    private final long frameLogInterval;
    private final long slowFrameNanos;
    private final long slowFrameLogInterval;
    private final AtomicLong framesStarted = new AtomicLong();
    private final AtomicLong framesFinished = new AtomicLong();
    private final AtomicLong lastFrameStartNanos = new AtomicLong();
    private final AtomicLong lastFrameIntervalNanos = new AtomicLong();
    private final AtomicLong maxFrameIntervalNanos = new AtomicLong();
    private final AtomicLong totalFrameIntervalNanos = new AtomicLong();
    private final AtomicLong sampledFrameIntervals = new AtomicLong();
    private final AtomicLong slowFrameIntervals = new AtomicLong();
    private final AtomicLong gameLevelRenderStarted = new AtomicLong();
    private final AtomicLong gameLevelRenderFinished = new AtomicLong();
    private final AtomicLong levelRendererStarted = new AtomicLong();
    private final AtomicLong levelRendererFinished = new AtomicLong();
    private final AtomicReference<String> latestFrameThrottleState =
            new AtomicReference<>("frameThrottle{available=false, reason=notSampledYet}");

    public RendererTelemetry(SceneDatabase sceneDatabase) {
        this(
                sceneDatabase,
                positiveLongProperty(FRAME_LOG_INTERVAL_PROPERTY, DEFAULT_FRAME_LOG_INTERVAL),
                positiveLongProperty(SLOW_FRAME_MILLIS_PROPERTY, DEFAULT_SLOW_FRAME_MILLIS) * 1_000_000L,
                positiveLongProperty(SLOW_FRAME_LOG_INTERVAL_PROPERTY, DEFAULT_SLOW_FRAME_LOG_INTERVAL)
        );
    }

    RendererTelemetry(
            SceneDatabase sceneDatabase,
            long frameLogInterval,
            long slowFrameNanos
    ) {
        this(
                sceneDatabase,
                frameLogInterval,
                slowFrameNanos,
                DEFAULT_SLOW_FRAME_LOG_INTERVAL
        );
    }

    RendererTelemetry(
            SceneDatabase sceneDatabase,
            long frameLogInterval,
            long slowFrameNanos,
            long slowFrameLogInterval
    ) {
        this.sceneDatabase = Objects.requireNonNull(sceneDatabase, "sceneDatabase");
        this.hardwarePressureMonitor = new HardwarePressureMonitor();
        if (frameLogInterval <= 0L) {
            throw new IllegalArgumentException("frameLogInterval must be positive");
        }
        if (slowFrameNanos <= 0L) {
            throw new IllegalArgumentException("slowFrameNanos must be positive");
        }
        if (slowFrameLogInterval <= 0L) {
            throw new IllegalArgumentException("slowFrameLogInterval must be positive");
        }
        this.frameLogInterval = frameLogInterval;
        this.slowFrameNanos = slowFrameNanos;
        this.slowFrameLogInterval = slowFrameLogInterval;
    }

    public void onFrameStart(boolean tick) {
        long now = System.nanoTime();
        long previousStart = lastFrameStartNanos.getAndSet(now);
        if (previousStart != 0L) {
            recordFrameInterval(now - previousStart);
        }
        long frame = framesStarted.incrementAndGet();
        if (shouldLog(frame, frameLogInterval)) {
            top.ceroxe.mcvulkanrt.renderer.RendererLog.info(
                    "frame lifecycle start count={}, tick={}, {}, scene={}",
                    frame,
                    tick,
                    frameRateSummary(),
                    sceneDatabase.summary()
            );
        }
    }

    public void onFrameEnd() {
        long frame = framesFinished.incrementAndGet();
        hardwarePressureMonitor.requestSample();
        if (shouldLog(frame, frameLogInterval)) {
            top.ceroxe.mcvulkanrt.renderer.RendererLog.info(
                    "frame lifecycle end count={}, {}, {}, scene={}",
                    frame,
                    frameRateSummary(),
                    hardwarePressureMonitor.snapshot().asLogFragment(),
                    sceneDatabase.summary()
            );
        }
    }

    public void onFrameThrottleState(String frameThrottleState) {
        latestFrameThrottleState.set(
                frameThrottleState == null || frameThrottleState.isBlank()
                        ? "frameThrottle{available=false, reason=blankSample}"
                        : frameThrottleState
        );
    }

    public void onGameLevelRenderStart() {
        long count = gameLevelRenderStarted.incrementAndGet();
        if (shouldLog(count, frameLogInterval)) {
            top.ceroxe.mcvulkanrt.renderer.RendererLog.info("game renderer level render start count={}", count);
        }
    }

    public void onGameLevelRenderEnd() {
        long count = gameLevelRenderFinished.incrementAndGet();
        if (shouldLog(count, frameLogInterval)) {
            top.ceroxe.mcvulkanrt.renderer.RendererLog.info("game renderer level render end count={}", count);
        }
    }

    public void onLevelRendererStart(boolean renderBlockOutline, boolean renderBlockEntities) {
        long count = levelRendererStarted.incrementAndGet();
        if (shouldLog(count, frameLogInterval)) {
            top.ceroxe.mcvulkanrt.renderer.RendererLog.info(
                    "level renderer main pass start count={}, blockOutline={}, blockEntities={}",
                    count,
                    renderBlockOutline,
                    renderBlockEntities
            );
        }
    }

    public void onLevelRendererEnd() {
        long count = levelRendererFinished.incrementAndGet();
        if (shouldLog(count, frameLogInterval)) {
            top.ceroxe.mcvulkanrt.renderer.RendererLog.info("level renderer main pass end count={}", count);
        }
    }

    public String summary() {
        return "frames=" + framesFinished.get() + "/" + framesStarted.get()
                + ", " + frameRateSummary()
                + ", " + hardwarePressureMonitor.snapshot().asLogFragment()
                + ", gameLevelRender=" + gameLevelRenderFinished.get() + "/" + gameLevelRenderStarted.get()
                + ", levelRenderer=" + levelRendererFinished.get() + "/" + levelRendererStarted.get()
                + ", scene=" + sceneDatabase.summary();
    }

    public FrameRateSnapshot frameRateSnapshot() {
        long samples = sampledFrameIntervals.get();
        long lastNanos = lastFrameIntervalNanos.get();
        long averageNanos = samples == 0L ? 0L : totalFrameIntervalNanos.get() / samples;
        long maxNanos = maxFrameIntervalNanos.get();
        return new FrameRateSnapshot(
                fpsString(lastNanos),
                fpsString(averageNanos),
                fpsString(maxNanos),
                nanosToMicros(lastNanos),
                nanosToMicros(averageNanos),
                nanosToMicros(maxNanos),
                nanosToMillis(lastNanos),
                nanosToMillis(averageNanos),
                nanosToMillis(maxNanos),
                slowFrameIntervals.get(),
                nanosToMillis(slowFrameNanos)
        );
    }

    public long slowFrameCount() {
        return slowFrameIntervals.get();
    }

    /**
     * Closes the overlay's current 250 ms sample window. Minimum instantaneous
     * FPS is the reciprocal of the largest frame interval in that window.
     * getAndSet preserves a concurrently arriving next-window sample instead
     * of clearing it with a separate read/reset pair.
     */
    public String consumeOverlayWindowLowFps() {
        return MinecraftRenderFrameTiming.latestCompletedWindowLowFps();
    }

    public String overlayCompletedFrameAverageFps() {
        return MinecraftRenderFrameTiming.latestCompletedFrameAverageFps();
    }

    public HardwarePressureMonitor.Snapshot hardwarePressureSnapshot() {
        hardwarePressureMonitor.requestSample();
        return hardwarePressureMonitor.snapshot();
    }

    /** Returns the latest asynchronous sample without scheduling another probe. */
    public HardwarePressureMonitor.Snapshot latestHardwarePressureSnapshot() {
        return hardwarePressureMonitor.snapshot();
    }

    private void recordFrameInterval(long intervalNanos) {
        if (intervalNanos <= 0L) {
            return;
        }
        lastFrameIntervalNanos.set(intervalNanos);
        totalFrameIntervalNanos.addAndGet(intervalNanos);
        sampledFrameIntervals.incrementAndGet();
        maxFrameIntervalNanos.accumulateAndGet(intervalNanos, Math::max);
        boolean slowFrame = intervalNanos >= slowFrameNanos;
        if (slowFrame) {
            long slowFrames = slowFrameIntervals.incrementAndGet();
            if (shouldLog(slowFrames, slowFrameLogInterval)) {
                top.ceroxe.mcvulkanrt.renderer.RendererLog.warn(
                        "slow renderer frame: count={}, intervalMillis={}, {}",
                        slowFrames,
                        nanosToMillis(intervalNanos),
                        frameRateSummary()
                );
            }
        }
    }

    private String frameRateSummary() {
        FrameRateSnapshot snapshot = frameRateSnapshot();
        return "fpsCurrent=" + snapshot.currentFps()
                + ", fpsAverage=" + snapshot.averageFps()
                + ", fpsLow=" + snapshot.lowFps()
                + ", frameMicrosCurrent=" + snapshot.currentFrameMicros()
                + ", frameMicrosAverage=" + snapshot.averageFrameMicros()
                + ", frameMicrosMax=" + snapshot.maxFrameMicros()
                + ", frameMillisCurrent=" + snapshot.currentFrameMillis()
                + ", frameMillisAverage=" + snapshot.averageFrameMillis()
                + ", frameMillisMax=" + snapshot.maxFrameMillis()
                + ", slowFrames=" + snapshot.slowFrames()
                + ", slowFrameMillisThreshold=" + snapshot.slowFrameThresholdMillis()
                + ", " + latestFrameThrottleState.get();
    }

    public static String fpsString(long frameNanos) {
        if (frameNanos <= 0L) {
            return "0.0";
        }
        long tenths = 10_000_000_000L / frameNanos;
        return (tenths / 10L) + "." + (tenths % 10L);
    }

    private static long nanosToMillis(long nanos) {
        return nanos / 1_000_000L;
    }

    private static long nanosToMicros(long nanos) {
        return nanos / 1_000L;
    }

    private static boolean shouldLog(long count, long interval) {
        return count <= INITIAL_VERBOSE_EVENTS || count % interval == 0;
    }

    private static long positiveLongProperty(String name, long defaultValue) {
        String value = System.getProperty(name);
        if (value == null || value.isBlank()) {
            return defaultValue;
        }
        try {
            long parsed = Long.parseLong(value);
            return parsed > 0L ? parsed : defaultValue;
        } catch (NumberFormatException ignored) {
            return defaultValue;
        }
    }

    public record FrameRateSnapshot(
            String currentFps,
            String averageFps,
            String lowFps,
            long currentFrameMicros,
            long averageFrameMicros,
            long maxFrameMicros,
            long currentFrameMillis,
            long averageFrameMillis,
            long maxFrameMillis,
            long slowFrames,
            long slowFrameThresholdMillis
    ) {
        public FrameRateSnapshot {
            currentFps = Objects.requireNonNull(currentFps, "currentFps");
            averageFps = Objects.requireNonNull(averageFps, "averageFps");
            lowFps = Objects.requireNonNull(lowFps, "lowFps");
            if (currentFrameMicros < 0L
                    || averageFrameMicros < 0L
                    || maxFrameMicros < 0L
                    || currentFrameMillis < 0L
                    || averageFrameMillis < 0L
                    || maxFrameMillis < 0L
                    || slowFrames < 0L
                    || slowFrameThresholdMillis < 0L) {
                throw new IllegalArgumentException("frame rate values must not be negative");
            }
        }

        String asLogFragment() {
            return "frameRate{currentFps=" + currentFps
                    + ", averageFps=" + averageFps
                    + ", lowFps=" + lowFps
                    + ", currentFrameMicros=" + currentFrameMicros
                    + ", averageFrameMicros=" + averageFrameMicros
                    + ", maxFrameMicros=" + maxFrameMicros
                    + ", currentFrameMillis=" + currentFrameMillis
                    + ", averageFrameMillis=" + averageFrameMillis
                    + ", maxFrameMillis=" + maxFrameMillis
                    + ", slowFrames=" + slowFrames
                    + ", slowFrameThresholdMillis=" + slowFrameThresholdMillis
                    + "}";
        }
    }

    public record FrameIntervalSample(
            long intervalNanos,
            long intervalMicros,
            long intervalMillis,
            String fps,
            long sampledIntervals,
            boolean slowFrame,
            long slowFrames,
            boolean shouldLogSlowFrame,
            long maxIntervalMicros,
            String lowFps
    ) {
        public FrameIntervalSample {
            fps = Objects.requireNonNull(fps, "fps");
            lowFps = Objects.requireNonNull(lowFps, "lowFps");
            if (intervalNanos < 0L
                    || intervalMicros < 0L
                    || intervalMillis < 0L
                    || sampledIntervals < 0L
                    || slowFrames < 0L
                    || maxIntervalMicros < 0L) {
                throw new IllegalArgumentException("frame interval values must not be negative");
            }
        }

        String asLogFragment() {
            return "frameInterval{fps=" + fps
                    + ", intervalMicros=" + intervalMicros
                    + ", intervalMillis=" + intervalMillis
                    + ", sampledIntervals=" + sampledIntervals
                    + ", slowFrame=" + slowFrame
                    + ", slowFrames=" + slowFrames
                    + ", maxIntervalMicros=" + maxIntervalMicros
                    + ", lowFps=" + lowFps
                    + "}";
        }
    }
}
