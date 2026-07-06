package top.ceroxe.mcvulkanrt.renderer;

import top.ceroxe.mcvulkanrt.MCVulkanRT;
import top.ceroxe.mcvulkanrt.renderer.scene.ChunkSnapshot;
import top.ceroxe.mcvulkanrt.renderer.scene.SceneDatabase;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 第一阶段 renderer telemetry：只观察，不接管 Minecraft 渲染。
 *
 * <p>日志被刻意限流。frame/chunk hook 是高频入口，如果每次都写日志，会把 I/O
 * 开销伪装成 renderer 问题，污染后续性能判断。</p>
 */
public final class RendererTelemetry {
    private static final long INITIAL_VERBOSE_EVENTS = 8;
    private static final long FRAME_LOG_INTERVAL = 600;
    private static final long WORLD_EVENT_LOG_INTERVAL = 256;
    private static final long SLOW_FRAME_NANOS = 50_000_000L;

    private final SceneDatabase sceneDatabase;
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
    private final AtomicLong sectionDirtyEvents = new AtomicLong();
    private final AtomicLong sectionRangeDirtyEvents = new AtomicLong();
    private final AtomicLong blockMutationEvents = new AtomicLong();
    private final AtomicLong chunkPacketReplacementEvents = new AtomicLong();
    private final AtomicLong chunkUnloadEvents = new AtomicLong();

    public RendererTelemetry(SceneDatabase sceneDatabase) {
        this.sceneDatabase = Objects.requireNonNull(sceneDatabase, "sceneDatabase");
    }

    public void onFrameStart(boolean tick) {
        long now = System.nanoTime();
        long previousStart = lastFrameStartNanos.getAndSet(now);
        if (previousStart != 0L) {
            recordFrameInterval(now - previousStart);
        }
        long frame = framesStarted.incrementAndGet();
        if (shouldLog(frame, FRAME_LOG_INTERVAL)) {
            MCVulkanRT.LOGGER.info(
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
        if (shouldLog(frame, FRAME_LOG_INTERVAL)) {
            MCVulkanRT.LOGGER.info(
                    "frame lifecycle end count={}, {}, scene={}",
                    frame,
                    frameRateSummary(),
                    sceneDatabase.summary()
            );
        }
    }

    public void onGameLevelRenderStart() {
        long count = gameLevelRenderStarted.incrementAndGet();
        if (shouldLog(count, FRAME_LOG_INTERVAL)) {
            MCVulkanRT.LOGGER.info("game renderer level render start count={}", count);
        }
    }

    public void onGameLevelRenderEnd() {
        long count = gameLevelRenderFinished.incrementAndGet();
        if (shouldLog(count, FRAME_LOG_INTERVAL)) {
            MCVulkanRT.LOGGER.info("game renderer level render end count={}", count);
        }
    }

    public void onLevelRendererStart(boolean renderBlockOutline, boolean renderBlockEntities) {
        long count = levelRendererStarted.incrementAndGet();
        if (shouldLog(count, FRAME_LOG_INTERVAL)) {
            MCVulkanRT.LOGGER.info(
                    "level renderer main pass start count={}, blockOutline={}, blockEntities={}",
                    count,
                    renderBlockOutline,
                    renderBlockEntities
            );
        }
    }

    public void onLevelRendererEnd() {
        long count = levelRendererFinished.incrementAndGet();
        if (shouldLog(count, FRAME_LOG_INTERVAL)) {
            MCVulkanRT.LOGGER.info("level renderer main pass end count={}", count);
        }
    }

    public void onSectionDirtyWithNeighbors(int sectionX, int sectionY, int sectionZ) {
        sceneDatabase.markSectionDirty(sectionX, sectionY, sectionZ);
        long count = sectionDirtyEvents.incrementAndGet();
        if (shouldLog(count, WORLD_EVENT_LOG_INTERVAL)) {
            MCVulkanRT.LOGGER.info(
                    "section dirty count={}, section=({}, {}, {}), scene={}",
                    count,
                    sectionX,
                    sectionY,
                    sectionZ,
                    sceneDatabase.summary()
            );
        }
    }

    public void onSectionRangeDirty(int sectionMinX, int sectionMinY, int sectionMinZ,
                                    int sectionMaxX, int sectionMaxY, int sectionMaxZ) {
        sceneDatabase.markSectionRangeDirty(sectionMinX, sectionMinY, sectionMinZ, sectionMaxX, sectionMaxY, sectionMaxZ);
        long count = sectionRangeDirtyEvents.incrementAndGet();
        if (shouldLog(count, WORLD_EVENT_LOG_INTERVAL)) {
            MCVulkanRT.LOGGER.info(
                    "section range dirty count={}, min=({}, {}, {}), max=({}, {}, {}), scene={}",
                    count,
                    sectionMinX,
                    sectionMinY,
                    sectionMinZ,
                    sectionMaxX,
                    sectionMaxY,
                    sectionMaxZ,
                    sceneDatabase.summary()
            );
        }
    }

    public void onBlockMutation(int blockX, int blockY, int blockZ, boolean changed) {
        if (changed) {
            sceneDatabase.markBlockMutation(blockX, blockY, blockZ);
        }
        long count = blockMutationEvents.incrementAndGet();
        if (shouldLog(count, WORLD_EVENT_LOG_INTERVAL)) {
            MCVulkanRT.LOGGER.info(
                    "block mutation count={}, changed={}, block=({}, {}, {}), scene={}",
                    count,
                    changed,
                    blockX,
                    blockY,
                    blockZ,
                    sceneDatabase.summary()
            );
        }
    }

    public void onChunkPacketReplacement(int chunkX, int chunkZ) {
        sceneDatabase.markChunkPacketReplacement(chunkX, chunkZ);
        long count = chunkPacketReplacementEvents.incrementAndGet();
        if (shouldLog(count, WORLD_EVENT_LOG_INTERVAL)) {
            MCVulkanRT.LOGGER.info(
                    "chunk packet replacement count={}, chunk=({}, {}), scene={}",
                    count,
                    chunkX,
                    chunkZ,
                    sceneDatabase.summary()
            );
        }
    }

    public void onChunkSnapshotReplacement(ChunkSnapshot snapshot) {
        sceneDatabase.replaceChunkSnapshot(snapshot);
        long count = chunkPacketReplacementEvents.get();
        if (shouldLog(Math.max(1L, count), WORLD_EVENT_LOG_INTERVAL)) {
            MCVulkanRT.LOGGER.info(
                    "chunk snapshot replacement chunk=({}, {}), sections={}, scene={}",
                    snapshot.chunkKey().x(),
                    snapshot.chunkKey().z(),
                    snapshot.sectionCount(),
                    sceneDatabase.summary()
            );
        }
    }

    public void onChunkUnload(int chunkX, int chunkZ) {
        sceneDatabase.unloadChunk(chunkX, chunkZ);
        long count = chunkUnloadEvents.incrementAndGet();
        if (shouldLog(count, WORLD_EVENT_LOG_INTERVAL)) {
            MCVulkanRT.LOGGER.info(
                    "chunk unload count={}, chunk=({}, {}), scene={}",
                    count,
                    chunkX,
                    chunkZ,
                    sceneDatabase.summary()
            );
        }
    }

    public String summary() {
        return "frames=" + framesFinished.get() + "/" + framesStarted.get()
                + ", " + frameRateSummary()
                + ", gameLevelRender=" + gameLevelRenderFinished.get() + "/" + gameLevelRenderStarted.get()
                + ", levelRenderer=" + levelRendererFinished.get() + "/" + levelRendererStarted.get()
                + ", sectionDirty=" + sectionDirtyEvents.get()
                + ", sectionRangeDirty=" + sectionRangeDirtyEvents.get()
                + ", blockMutations=" + blockMutationEvents.get()
                + ", chunkPackets=" + chunkPacketReplacementEvents.get()
                + ", chunkUnloads=" + chunkUnloadEvents.get()
                + ", scene=" + sceneDatabase.summary();
    }

    private void recordFrameInterval(long intervalNanos) {
        if (intervalNanos <= 0L) {
            return;
        }
        lastFrameIntervalNanos.set(intervalNanos);
        totalFrameIntervalNanos.addAndGet(intervalNanos);
        sampledFrameIntervals.incrementAndGet();
        maxFrameIntervalNanos.accumulateAndGet(intervalNanos, Math::max);
        if (intervalNanos >= SLOW_FRAME_NANOS) {
            slowFrameIntervals.incrementAndGet();
        }
    }

    private String frameRateSummary() {
        long samples = sampledFrameIntervals.get();
        long lastNanos = lastFrameIntervalNanos.get();
        long averageNanos = samples == 0L ? 0L : totalFrameIntervalNanos.get() / samples;
        return "fpsCurrent=" + fpsString(lastNanos)
                + ", fpsAverage=" + fpsString(averageNanos)
                + ", frameMillisCurrent=" + nanosToMillis(lastNanos)
                + ", frameMillisAverage=" + nanosToMillis(averageNanos)
                + ", frameMillisMax=" + nanosToMillis(maxFrameIntervalNanos.get())
                + ", slowFrames=" + slowFrameIntervals.get();
    }

    private static String fpsString(long frameNanos) {
        if (frameNanos <= 0L) {
            return "0.0";
        }
        long tenths = 10_000_000_000L / frameNanos;
        return (tenths / 10L) + "." + (tenths % 10L);
    }

    private static long nanosToMillis(long nanos) {
        return nanos / 1_000_000L;
    }

    private static boolean shouldLog(long count, long interval) {
        return count <= INITIAL_VERBOSE_EVENTS || count % interval == 0;
    }
}
