package top.ceroxe.mcvulkanrt.bridge;

import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import com.mojang.blaze3d.pipeline.RenderTarget;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4fc;
import top.ceroxe.mcvulkanrt.MCVulkanRT;
import top.ceroxe.mcvulkanrt.renderer.RendererTelemetry;
import top.ceroxe.mcvulkanrt.renderer.RendererFrameState;
import top.ceroxe.mcvulkanrt.renderer.RendererUpdateLoop;
import top.ceroxe.mcvulkanrt.renderer.scene.ChunkSnapshot;
import top.ceroxe.mcvulkanrt.renderer.scene.ChunkKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionVoxelSnapshot;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Mixin 到 renderer core 的窄桥。
 *
 * <p>所有异常都在这里吞掉并限流记录。观测层绝不能因为我们的诊断逻辑让 Minecraft
 * 原渲染路径崩溃；真正要失败的只应该是未来显式启用的 Vulkan RT backend。</p>
 */
public final class RenderObservationHooks {
    private static final long ERROR_LOG_INTERVAL = 64L;
    private static final int DEFAULT_MAX_CHUNK_SNAPSHOTS_PER_FRAME = 8;
    private static final int CHUNK_PRIORITY_FAIR_DRAIN_INTERVAL = 8;
    private static final int CHUNK_PRIORITY_FAIR_QUOTA_DIVISOR = 8;
    private static final String MAX_CHUNK_SNAPSHOTS_PER_FRAME_PROPERTY =
            "mcvulkanrt.bridge.maxChunkSnapshotsPerFrame";
    private static final AtomicLong hookErrors = new AtomicLong();
    private static final AtomicLong levelFrameStates = new AtomicLong();
    private static final AtomicReference<RendererFrameState> LATEST_FRAME_STATE =
            new AtomicReference<>(RendererFrameState.unavailable());
    private static final ChunkSectionExtractor CHUNK_SECTION_EXTRACTOR = new ChunkSectionExtractor();
    private static final PendingChunkReplacements<LevelChunk> PENDING_CHUNK_REPLACEMENTS =
            new PendingChunkReplacements<>();
    private static final Object PENDING_BLOCK_MUTATION_LOCK = new Object();
    private static final Map<SectionKey, PendingBlockMutationSection> PENDING_BLOCK_MUTATION_SECTIONS =
            new LinkedHashMap<>();

    private RenderObservationHooks() {
    }

    public static void frameStart(boolean tick) {
        invokeCore("frameStart", renderer -> renderer.onObservedFrameStart(tick));
    }

    public static void frameEnd() {
        flushPendingChunkReplacements();
        flushPendingBlockMutationSections();
        invokeCore("frameEnd", renderer -> renderer.onObservedFrameEnd());
    }

    public static void gameLevelRenderStart() {
        invoke("gameLevelRenderStart", RendererTelemetry::onGameLevelRenderStart);
    }

    public static void gameLevelRenderEnd() {
        invoke("gameLevelRenderEnd", RendererTelemetry::onGameLevelRenderEnd);
    }

    public static void levelRendererStart(boolean renderBlockOutline, boolean renderBlockEntities) {
        invoke("levelRendererStart", telemetry -> telemetry.onLevelRendererStart(renderBlockOutline, renderBlockEntities));
    }

    public static void levelRendererFrameState(
            CameraRenderState cameraRenderState,
            Matrix4fc projectionMatrix,
            int targetWidth,
            int targetHeight,
            boolean renderBlockOutline,
            boolean renderBlockEntities
    ) {
        long sequence = levelFrameStates.incrementAndGet();
        if (cameraRenderState == null || projectionMatrix == null || targetWidth <= 0 || targetHeight <= 0) {
            LATEST_FRAME_STATE.set(RendererFrameState.unavailable(sequence));
            invokeCore("levelRendererFrameState.unavailable", renderer ->
                    renderer.onObservedLevelFrameState(RendererFrameState.unavailable(sequence))
            );
            return;
        }

        Vec3 cameraPos = cameraRenderState.pos;
        if (cameraPos == null) {
            LATEST_FRAME_STATE.set(RendererFrameState.unavailable(sequence));
            invokeCore("levelRendererFrameState.missingCamera", renderer ->
                    renderer.onObservedLevelFrameState(RendererFrameState.unavailable(sequence))
            );
            return;
        }

        RendererFrameState frameState = new RendererFrameState(
                sequence,
                true,
                targetWidth,
                targetHeight,
                cameraPos.x,
                cameraPos.y,
                cameraPos.z,
                cameraRenderState.xRot,
                cameraRenderState.yRot,
                projectionMatrix.m00(),
                projectionMatrix.m11(),
                projectionMatrix.m22(),
                projectionMatrix.m23(),
                projectionMatrix.m32(),
                projectionMatrix.m33(),
                renderBlockOutline,
                renderBlockEntities
        );
        LATEST_FRAME_STATE.set(frameState);
        invokeCore("levelRendererFrameState", renderer -> renderer.onObservedLevelFrameState(frameState));
    }

    public static void levelRendererEnd(RenderTarget mainRenderTarget) {
        invoke("levelRendererEnd", RendererTelemetry::onLevelRendererEnd);
        invokeCore("levelRendererPresentation", renderer -> renderer.onObservedLevelRendererEnd(mainRenderTarget));
    }

    public static boolean tryReplaceLevelRender(RenderTarget mainRenderTarget) {
        try {
            return MCVulkanRT.renderer().tryReplaceLevelRender(mainRenderTarget);
        } catch (RuntimeException | LinkageError throwable) {
            long count = hookErrors.incrementAndGet();
            if (count <= 4 || count % ERROR_LOG_INTERVAL == 0) {
                MCVulkanRT.LOGGER.warn("observation hook failed: hook=levelRendererReplacement, failures={}", count, throwable);
            }
            return false;
        }
    }

    public static void sectionDirtyWithNeighbors(int sectionX, int sectionY, int sectionZ) {
        invoke("sectionDirtyWithNeighbors", telemetry -> telemetry.onSectionDirtyWithNeighbors(sectionX, sectionY, sectionZ));
    }

    public static void sectionRangeDirty(int sectionMinX, int sectionMinY, int sectionMinZ,
                                         int sectionMaxX, int sectionMaxY, int sectionMaxZ) {
        invoke("sectionRangeDirty", telemetry -> telemetry.onSectionRangeDirty(
                sectionMinX,
                sectionMinY,
                sectionMinZ,
                sectionMaxX,
                sectionMaxY,
                sectionMaxZ
        ));
    }

    public static void blockStateChanged(BlockPos pos, boolean changed) {
        if (pos == null) {
            return;
        }
        invoke("blockStateChanged", telemetry -> telemetry.onBlockMutation(pos.getX(), pos.getY(), pos.getZ(), changed));
    }

    public static void blockStateChanged(LevelChunk chunk, BlockPos pos, boolean changed) {
        if (chunk == null || pos == null) {
            return;
        }
        if (!changed) {
            blockStateChanged(pos, false);
            return;
        }

        int sectionY = SectionPos.blockToSectionCoord(pos.getY());
        ChunkPos chunkPos = chunk.getPos();
        SectionKey key = new SectionKey(chunkPos.x(), sectionY, chunkPos.z());
        synchronized (PENDING_BLOCK_MUTATION_LOCK) {
            PENDING_BLOCK_MUTATION_SECTIONS.put(key, new PendingBlockMutationSection(key, chunk, sectionY));
        }
    }

    public static void chunkPacketReplaced(ChunkPos pos) {
        if (pos == null) {
            return;
        }
        invoke("chunkPacketReplaced", telemetry -> telemetry.onChunkPacketReplacement(pos.x(), pos.z()));
    }

    public static void chunkPacketReplaced(LevelChunk chunk) {
        if (chunk == null) {
            return;
        }

        ChunkPos pos = chunk.getPos();
        discardPendingBlockMutationSections(pos);
        chunkPacketReplaced(pos);
        PENDING_CHUNK_REPLACEMENTS.enqueue(new ChunkKey(pos.x(), pos.z()), chunk);
    }

    public static void chunkDropped(ChunkPos pos) {
        if (pos == null) {
            return;
        }
        PENDING_CHUNK_REPLACEMENTS.discard(new ChunkKey(pos.x(), pos.z()));
        discardPendingBlockMutationSections(pos);
        invoke("chunkDropped", telemetry -> telemetry.onChunkUnload(pos.x(), pos.z()));
    }

    private static void flushPendingChunkReplacements() {
        List<PendingChunk<LevelChunk>> pending = PENDING_CHUNK_REPLACEMENTS.drain(
                chunkSnapshotBudgetThisFrame(rendererBacklogSnapshot()),
                LATEST_FRAME_STATE.get()
        );
        for (PendingChunk<LevelChunk> chunk : pending) {
            flushPendingChunkReplacement(chunk);
        }
    }

    private static void flushPendingChunkReplacement(PendingChunk<LevelChunk> pending) {
        invoke("chunkSnapshotReplaced", telemetry -> {
            ChunkSnapshot snapshot = CHUNK_SECTION_EXTRACTOR.extract(pending.value());
            telemetry.onChunkSnapshotReplacement(snapshot);
        });
    }

    private static void flushPendingBlockMutationSections() {
        List<PendingBlockMutationSection> pending;
        synchronized (PENDING_BLOCK_MUTATION_LOCK) {
            if (PENDING_BLOCK_MUTATION_SECTIONS.isEmpty()) {
                return;
            }
            pending = new ArrayList<>(PENDING_BLOCK_MUTATION_SECTIONS.values());
            PENDING_BLOCK_MUTATION_SECTIONS.clear();
        }

        for (PendingBlockMutationSection section : pending) {
            flushPendingBlockMutationSection(section);
        }
    }

    private static void flushPendingBlockMutationSection(PendingBlockMutationSection section) {
        invoke("blockSectionSnapshotFlush", telemetry -> {
            Optional<SectionVoxelSnapshot> snapshot =
                    CHUNK_SECTION_EXTRACTOR.extractSection(section.chunk(), section.sectionY());
            if (snapshot.isPresent()) {
                telemetry.onBlockMutationSectionSnapshot(snapshot.get());
                return;
            }
            telemetry.onBlockMutationSectionRemoved(section.key());
        });
    }

    private static void discardPendingBlockMutationSections(ChunkPos pos) {
        synchronized (PENDING_BLOCK_MUTATION_LOCK) {
            PENDING_BLOCK_MUTATION_SECTIONS.keySet().removeIf(key -> key.x() == pos.x() && key.z() == pos.z());
        }
    }

    private static int maxChunkSnapshotsPerFrame() {
        return positiveIntProperty(MAX_CHUNK_SNAPSHOTS_PER_FRAME_PROPERTY, DEFAULT_MAX_CHUNK_SNAPSHOTS_PER_FRAME);
    }

    static int chunkSnapshotBudgetThisFrame(RendererUpdateLoop.BacklogSnapshot backlog) {
        RendererUpdateLoop.BacklogSnapshot effectiveBacklog =
                backlog == null ? RendererUpdateLoop.BacklogSnapshot.empty() : backlog;
        int maxChunks = maxChunkSnapshotsPerFrame();
        if (maxChunks <= 1) {
            return 1;
        }
        if (effectiveBacklog.isCpuBackpressured()) {
            return 1;
        }
        if (effectiveBacklog.hasLargeSceneBacklog()) {
            return Math.max(1, maxChunks / 4);
        }
        if (effectiveBacklog.pendingSceneSections() >= effectiveBacklog.adaptiveSectionSnapshotsPerFrame() * 2L) {
            return Math.max(1, maxChunks / 2);
        }
        return maxChunks;
    }

    private static RendererUpdateLoop.BacklogSnapshot rendererBacklogSnapshot() {
        try {
            return MCVulkanRT.renderer().rendererBacklogSnapshot();
        } catch (RuntimeException | LinkageError throwable) {
            long count = hookErrors.incrementAndGet();
            if (count <= 4 || count % ERROR_LOG_INTERVAL == 0) {
                MCVulkanRT.LOGGER.warn(
                        "observation hook failed: hook=rendererBacklogSnapshot, failures={}",
                        count,
                        throwable
                );
            }
            return RendererUpdateLoop.BacklogSnapshot.empty();
        }
    }

    private static int positiveIntProperty(String name, int defaultValue) {
        String value = System.getProperty(name);
        if (value == null || value.isBlank()) {
            return defaultValue;
        }
        try {
            int parsed = Integer.parseInt(value);
            return parsed > 0 ? parsed : defaultValue;
        } catch (NumberFormatException ignored) {
            return defaultValue;
        }
    }

    private static void invoke(String hookName, TelemetryCall call) {
        try {
            call.accept(MCVulkanRT.renderer().telemetry());
        } catch (RuntimeException | LinkageError throwable) {
            long count = hookErrors.incrementAndGet();
            if (count <= 4 || count % ERROR_LOG_INTERVAL == 0) {
                MCVulkanRT.LOGGER.warn("observation hook failed: hook={}, failures={}", hookName, count, throwable);
            }
        }
    }

    private static void invokeCore(String hookName, CoreCall call) {
        try {
            call.accept(MCVulkanRT.renderer());
        } catch (RuntimeException | LinkageError throwable) {
            long count = hookErrors.incrementAndGet();
            if (count <= 4 || count % ERROR_LOG_INTERVAL == 0) {
                MCVulkanRT.LOGGER.warn("observation hook failed: hook={}, failures={}", hookName, count, throwable);
            }
        }
    }

    @FunctionalInterface
    private interface TelemetryCall {
        void accept(RendererTelemetry telemetry);
    }

    @FunctionalInterface
    private interface CoreCall {
        void accept(top.ceroxe.mcvulkanrt.renderer.RendererCore renderer);
    }

    private record PendingBlockMutationSection(SectionKey key, LevelChunk chunk, int sectionY) {
        private PendingBlockMutationSection {
            if (key == null || chunk == null) {
                throw new IllegalArgumentException("pending block mutation section requires key and chunk");
            }
        }
    }

    static final class PendingChunkReplacements<T> {
        private final LinkedHashMap<ChunkKey, PendingChunk<T>> pendingChunks = new LinkedHashMap<>();
        private long nextPendingSequence = 1L;
        private long cameraPriorityDrainFrames;

        synchronized void enqueue(ChunkKey key, T value) {
            if (key == null || value == null) {
                throw new IllegalArgumentException("pending chunk replacement requires key and value");
            }
            PendingChunk<T> previous = pendingChunks.get(key);
            long sequence = previous == null ? nextPendingSequence() : previous.sequence();
            pendingChunks.put(key, new PendingChunk<>(key, value, sequence));
        }

        synchronized void discard(ChunkKey key) {
            if (key == null) {
                return;
            }
            pendingChunks.remove(key);
        }

        synchronized List<PendingChunk<T>> drain(int maxChunks, RendererFrameState frameState) {
            if (maxChunks < 0) {
                throw new IllegalArgumentException("maxChunks must not be negative");
            }
            int selectedCount = Math.min(maxChunks, pendingChunks.size());
            if (selectedCount <= 0) {
                return List.of();
            }

            List<ChunkKey> selectedKeys = selectPendingChunkKeys(selectedCount, frameState);
            List<PendingChunk<T>> selectedChunks = new ArrayList<>(selectedKeys.size());
            for (ChunkKey key : selectedKeys) {
                PendingChunk<T> pending = pendingChunks.remove(key);
                if (pending != null) {
                    selectedChunks.add(pending);
                }
            }
            return selectedChunks;
        }

        synchronized int pendingChunks() {
            return pendingChunks.size();
        }

        synchronized void clear() {
            pendingChunks.clear();
            nextPendingSequence = 1L;
            cameraPriorityDrainFrames = 0L;
        }

        private List<ChunkKey> selectPendingChunkKeys(int selectedCount, RendererFrameState frameState) {
            RendererFrameState effectiveFrameState = frameState == null ? RendererFrameState.unavailable() : frameState;
            if (!effectiveFrameState.valid() || pendingChunks.size() <= selectedCount) {
                return oldestPendingChunkKeys(selectedCount);
            }

            cameraPriorityDrainFrames++;
            LinkedHashSet<ChunkKey> selected = new LinkedHashSet<>(selectedCount);
            // Keep a small FIFO escape hatch so far terrain eventually catches up while nearby chunks stream first.
            addOldestPendingChunkKeys(selected, fairDrainSlots(selectedCount));

            List<Map.Entry<ChunkKey, PendingChunk<T>>> prioritized = new ArrayList<>(pendingChunks.size());
            for (Map.Entry<ChunkKey, PendingChunk<T>> entry : pendingChunks.entrySet()) {
                if (!selected.contains(entry.getKey())) {
                    prioritized.add(entry);
                }
            }
            prioritized.sort(cameraPriorityComparator(effectiveFrameState));
            for (Map.Entry<ChunkKey, PendingChunk<T>> entry : prioritized) {
                if (selected.size() >= selectedCount) {
                    break;
                }
                selected.add(entry.getKey());
            }
            return new ArrayList<>(selected);
        }

        private List<ChunkKey> oldestPendingChunkKeys(int count) {
            LinkedHashSet<ChunkKey> selected = new LinkedHashSet<>(count);
            addOldestPendingChunkKeys(selected, count);
            return new ArrayList<>(selected);
        }

        private void addOldestPendingChunkKeys(Set<ChunkKey> selected, int count) {
            if (count <= 0) {
                return;
            }
            for (ChunkKey key : pendingChunks.keySet()) {
                if (selected.size() >= count || selected.size() >= pendingChunks.size()) {
                    return;
                }
                selected.add(key);
            }
        }

        private int fairDrainSlots(int selectedCount) {
            if (cameraPriorityDrainFrames % CHUNK_PRIORITY_FAIR_DRAIN_INTERVAL != 0L) {
                return 0;
            }
            if (selectedCount <= 1) {
                return selectedCount;
            }
            return Math.max(1, selectedCount / CHUNK_PRIORITY_FAIR_QUOTA_DIVISOR);
        }

        private long nextPendingSequence() {
            if (nextPendingSequence == Long.MAX_VALUE) {
                renumberPendingChunks();
            }
            return nextPendingSequence++;
        }

        private void renumberPendingChunks() {
            long sequence = 1L;
            for (Map.Entry<ChunkKey, PendingChunk<T>> entry : pendingChunks.entrySet()) {
                PendingChunk<T> pending = entry.getValue();
                entry.setValue(new PendingChunk<>(pending.key(), pending.value(), sequence++));
            }
            nextPendingSequence = sequence;
        }
    }

    record PendingChunk<T>(ChunkKey key, T value, long sequence) {
        PendingChunk {
            if (key == null || value == null) {
                throw new IllegalArgumentException("pending chunk requires key and value");
            }
            if (sequence <= 0L) {
                throw new IllegalArgumentException("sequence must be positive");
            }
        }
    }

    private record CameraChunk(int x, int z) {
        static CameraChunk from(RendererFrameState frameState) {
            return new CameraChunk(blockToChunkCoord(frameState.cameraX()), blockToChunkCoord(frameState.cameraZ()));
        }
    }

    private static <T> Comparator<Map.Entry<ChunkKey, PendingChunk<T>>> cameraPriorityComparator(
            RendererFrameState frameState
    ) {
        CameraChunk cameraChunk = CameraChunk.from(frameState);
        return Comparator
                .comparingLong((Map.Entry<ChunkKey, PendingChunk<T>> entry) ->
                        chunkManhattanDistance(entry.getKey(), cameraChunk))
                .thenComparingLong(entry -> entry.getValue().sequence())
                .thenComparingInt(entry -> entry.getKey().x())
                .thenComparingInt(entry -> entry.getKey().z());
    }

    private static long chunkManhattanDistance(ChunkKey key, CameraChunk cameraChunk) {
        return absDifference(key.x(), cameraChunk.x()) + absDifference(key.z(), cameraChunk.z());
    }

    private static long absDifference(int first, int second) {
        return Math.abs((long) first - second);
    }

    private static int blockToChunkCoord(double blockCoord) {
        double chunkCoord = Math.floor(blockCoord / 16.0D);
        if (chunkCoord <= Integer.MIN_VALUE) {
            return Integer.MIN_VALUE;
        }
        if (chunkCoord >= Integer.MAX_VALUE) {
            return Integer.MAX_VALUE;
        }
        return (int) chunkCoord;
    }
}
