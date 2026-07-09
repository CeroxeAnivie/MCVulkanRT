package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.FramerateLimitTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.state.LightmapRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.SkyRenderState;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.MapColor;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4fc;
import org.joml.Quaternionfc;
import org.joml.Vector3f;
import top.ceroxe.mcvulkanrt.MCVulkanRT;
import top.ceroxe.mcvulkanrt.diagnostics.SmokeCameraRaycastProbe;
import top.ceroxe.mcvulkanrt.renderer.CameraRayMath;
import top.ceroxe.mcvulkanrt.renderer.CameraFluidMedium;
import top.ceroxe.mcvulkanrt.renderer.DynamicRenderScene;
import top.ceroxe.mcvulkanrt.renderer.FastInverseSqrt;
import top.ceroxe.mcvulkanrt.renderer.MinecraftSkySceneAdapter;
import top.ceroxe.mcvulkanrt.renderer.RendererTelemetry;
import top.ceroxe.mcvulkanrt.renderer.RendererFrameState;
import top.ceroxe.mcvulkanrt.renderer.RendererUpdateLoop;
import top.ceroxe.mcvulkanrt.renderer.VanillaLightmapState;
import top.ceroxe.mcvulkanrt.renderer.scene.ChunkSnapshot;
import top.ceroxe.mcvulkanrt.renderer.scene.ChunkKey;
import top.ceroxe.mcvulkanrt.renderer.scene.RtTextureCatalog;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionVoxelSnapshot;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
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
    private static final int DEFAULT_MAX_CHUNK_SNAPSHOTS_PER_FRAME = 1;
    private static final int DEFAULT_MAX_DIRTY_SECTION_REFRESHES_PER_FRAME = 2;
    private static final int MAX_SECTION_REFRESH_ENQUEUES_PER_EVENT = 4096;
    private static final int CHUNK_PRIORITY_FAIR_DRAIN_INTERVAL = 8;
    private static final int CHUNK_PRIORITY_FAIR_QUOTA_DIVISOR = 8;
    private static final int DEFAULT_CAMERA_PROBE_INTERVAL = 120;
    private static final String MAX_CHUNK_SNAPSHOTS_PER_FRAME_PROPERTY =
            "mcvulkanrt.bridge.maxChunkSnapshotsPerFrame";
    private static final String MAX_DIRTY_SECTION_REFRESHES_PER_FRAME_PROPERTY =
            "mcvulkanrt.bridge.maxDirtySectionRefreshesPerFrame";
    private static final String CAMERA_PROBE_ENABLED_PROPERTY =
            "mcvulkanrt.bridge.cameraProbe.enabled";
    private static final String CAMERA_PROBE_INTERVAL_PROPERTY =
            "mcvulkanrt.bridge.cameraProbe.interval";
    private static final AtomicLong hookErrors = new AtomicLong();
    private static final AtomicLong levelFrameStates = new AtomicLong();
    private static final AtomicLong lightmapStates = new AtomicLong();
    private static final AtomicLong playerCompiledSectionReadySignals = new AtomicLong();
    private static final AtomicReference<RendererFrameState> LATEST_FRAME_STATE =
            new AtomicReference<>(RendererFrameState.unavailable());
    private static final ChunkSectionExtractor CHUNK_SECTION_EXTRACTOR = new ChunkSectionExtractor();
    private static final PendingChunkReplacements<LevelChunk> PENDING_CHUNK_REPLACEMENTS =
            new PendingChunkReplacements<>();
    private static final PendingSectionRefreshes<LevelChunk> PENDING_SECTION_REFRESHES =
            new PendingSectionRefreshes<>();
    private static final Vector3f MC_FORWARD = new Vector3f(0.0F, 0.0F, -1.0F);
    private static final Vector3f MC_LEFT = new Vector3f(-1.0F, 0.0F, 0.0F);
    private static final Vector3f MC_UP = new Vector3f(0.0F, 1.0F, 0.0F);

    private RenderObservationHooks() {
    }

    public static void frameStart(boolean tick) {
        if (tick) {
            RtTextureCatalog.advanceAnimations();
        }
        invokeCore("frameStart", renderer -> renderer.onObservedFrameStart(tick));
    }

    public static void frameThrottleState(Minecraft minecraft) {
        invoke("frameThrottleState", telemetry -> telemetry.onFrameThrottleState(frameThrottleSummary(minecraft)));
    }

    public static void frameEnd() {
        flushPendingChunkReplacements();
        flushPendingSectionRefreshes();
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
            Matrix4fc levelModelViewMatrix,
            int targetWidth,
            int targetHeight,
            boolean renderBlockOutline,
            boolean renderBlockEntities
    ) {
        long sequence = levelFrameStates.incrementAndGet();
        if (cameraRenderState == null || targetWidth <= 0 || targetHeight <= 0) {
            LATEST_FRAME_STATE.set(RendererFrameState.unavailable(sequence));
            invokeCore("levelRendererFrameState.unavailable", renderer ->
                    renderer.onObservedLevelFrameState(RendererFrameState.unavailable(sequence))
            );
            return;
        }

        Vec3 cameraPos = cameraRenderState.pos;
        CameraBasis cameraBasis = CameraBasis.fromOrientation(cameraRenderState.orientation);
        Matrix4fc cameraProjectionMatrix = cameraRenderState.projectionMatrix;
        if (cameraPos == null || cameraBasis == null || cameraProjectionMatrix == null) {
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
                cameraBasis.forward.x(),
                cameraBasis.forward.y(),
                cameraBasis.forward.z(),
                cameraBasis.right.x(),
                cameraBasis.right.y(),
                cameraBasis.right.z(),
                cameraBasis.up.x(),
                cameraBasis.up.y(),
                cameraBasis.up.z(),
                cameraProjectionMatrix.m00(),
                cameraProjectionMatrix.m11(),
                cameraProjectionMatrix.m22(),
                cameraProjectionMatrix.m23(),
                cameraProjectionMatrix.m32(),
                cameraProjectionMatrix.m33(),
                cameraFluidMedium(cameraPos),
                renderBlockOutline,
                renderBlockEntities
        );
        LATEST_FRAME_STATE.set(frameState);
        logCameraProbe(frameState, cameraRenderState, levelModelViewMatrix);
        SmokeCameraRaycastProbe.afterFrameState(frameState);
        invokeCore("levelRendererFrameState", renderer -> renderer.onObservedLevelFrameState(frameState));
    }

    private static CameraFluidMedium cameraFluidMedium(Vec3 cameraPos) {
        if (cameraPos == null) {
            return CameraFluidMedium.air();
        }
        try {
            Minecraft minecraft = Minecraft.getInstance();
            ClientLevel level = minecraft == null ? null : minecraft.level;
            if (level == null) {
                return CameraFluidMedium.air();
            }
            BlockPos cameraBlock = BlockPos.containing(cameraPos.x, cameraPos.y, cameraPos.z);
            FluidState fluidState = level.getFluidState(cameraBlock);
            if (fluidState == null || fluidState.isEmpty()) {
                return CameraFluidMedium.air();
            }
            float fluidHeight = Math.max(fluidState.getHeight(level, cameraBlock), fluidState.getOwnHeight());
            double localCameraY = cameraPos.y - cameraBlock.getY();
            if (!(localCameraY < fluidHeight - 1.0e-4D)) {
                return CameraFluidMedium.air();
            }

            boolean lava = fluidState.getType().is(FluidTags.LAVA);
            boolean water = fluidState.getType().is(FluidTags.WATER);
            int rgb = fluidMediumRgb(level, cameraBlock, fluidState, water, lava);
            int alpha = lava ? 255 : (water ? 175 : 210);
            float amountScale = Math.max(0.25F, Math.min(1.0F, fluidState.getAmount() / 8.0F));
            float density = (lava ? 2.60F : (water ? 0.22F : 0.48F)) * amountScale;
            return CameraFluidMedium.fluid(rgb, alpha, density);
        } catch (RuntimeException | LinkageError ex) {
            return CameraFluidMedium.air();
        }
    }

    private static int fluidMediumRgb(
            ClientLevel level,
            BlockPos pos,
            FluidState fluidState,
            boolean water,
            boolean lava
    ) {
        if (lava) {
            return 0xFF5A14;
        }
        int legacyColor = legacyFluidMapColor(level, pos, fluidState);
        if (legacyColor != -1) {
            return legacyColor;
        }
        if (water) {
            return 0x3F76E4;
        }
        return 0x8EA6A0;
    }

    private static int legacyFluidMapColor(ClientLevel level, BlockPos pos, FluidState fluidState) {
        try {
            BlockState legacyBlock = fluidState.createLegacyBlock();
            if (legacyBlock == null) {
                return -1;
            }
            MapColor mapColor = legacyBlock.getMapColor(level, pos);
            if (mapColor == null || mapColor == MapColor.NONE) {
                return -1;
            }
            return mapColor.col & 0x00FF_FFFF;
        } catch (RuntimeException | LinkageError ex) {
            return -1;
        }
    }

    public static void levelRendererEnd(RenderTarget mainRenderTarget) {
        invoke("levelRendererEnd", RendererTelemetry::onLevelRendererEnd);
        invokeCore("levelRendererPresentation", renderer -> renderer.onObservedLevelRendererEnd(mainRenderTarget));
    }

    public static void lightmapRenderState(LightmapRenderState state) {
        if (state == null
                || state.blockLightTint == null
                || state.skyLightColor == null
                || state.ambientColor == null
                || state.nightVisionColor == null) {
            return;
        }
        long revision = lightmapStates.incrementAndGet();
        VanillaLightmapState lightmapState = new VanillaLightmapState(
                revision,
                state.skyFactor,
                state.blockFactor,
                state.nightVisionEffectIntensity,
                state.darknessEffectScale,
                state.bossOverlayWorldDarkening,
                state.brightness,
                state.blockLightTint.x(),
                state.blockLightTint.y(),
                state.blockLightTint.z(),
                state.skyLightColor.x(),
                state.skyLightColor.y(),
                state.skyLightColor.z(),
                state.ambientColor.x(),
                state.ambientColor.y(),
                state.ambientColor.z(),
                state.nightVisionColor.x(),
                state.nightVisionColor.y(),
                state.nightVisionColor.z()
        );
        invokeCore("lightmapRenderState", renderer -> renderer.onObservedVanillaLightmapState(lightmapState));
    }

    public static void skyRenderState(SkyRenderState state) {
        if (state == null || state.skybox == null || state.skybox == DimensionType.Skybox.NONE) {
            return;
        }

        MinecraftSkySceneAdapter.DynamicFacts facts = switch (state.skybox) {
            case OVERWORLD -> MinecraftSkySceneAdapter.fromOverworldSky(
                    state.sunAngle,
                    state.moonAngle,
                    state.starAngle,
                    state.moonPhase == null ? 0 : state.moonPhase.index(),
                    state.rainBrightness,
                    state.starBrightness,
                    state.skyColor
            );
            case END -> MinecraftSkySceneAdapter.fromEndSky(
                    state.endFlashIntensity,
                    state.endFlashXAngle,
                    state.endFlashYAngle
            );
            case NONE -> MinecraftSkySceneAdapter.empty();
        };
        for (DynamicRenderScene.CelestialBody body : facts.celestialBodies()) {
            dynamicCelestialBody(body);
        }
        for (DynamicRenderScene.SceneLight light : facts.lights()) {
            dynamicLight(light);
        }
    }

    public static void dynamicScene(DynamicRenderScene dynamicScene) {
        if (dynamicScene == null) {
            return;
        }
        invokeCore("dynamicScene", renderer -> renderer.onObservedDynamicScene(dynamicScene));
    }

    public static void dynamicFrameCollectionStart() {
        invokeCore("dynamicFrameCollectionStart",
                top.ceroxe.mcvulkanrt.renderer.RendererCore::onObservedDynamicFrameCollectionStart);
    }

    public static void dynamicFrameCollectionEnd() {
        invokeCore("dynamicFrameCollectionEnd",
                top.ceroxe.mcvulkanrt.renderer.RendererCore::onObservedDynamicFrameCollectionEnd);
    }

    public static void dynamicPrimitive(DynamicRenderScene.DynamicPrimitive primitive) {
        if (primitive == null) {
            return;
        }
        invokeCore("dynamicPrimitive", renderer -> renderer.onObservedDynamicPrimitive(primitive));
    }

    public static void dynamicParticle(DynamicRenderScene.BillboardParticle particle) {
        if (particle == null) {
            return;
        }
        invokeCore("dynamicParticle", renderer -> renderer.onObservedDynamicParticle(particle));
    }

    public static void dynamicBeam(DynamicRenderScene.Beam beam) {
        if (beam == null) {
            return;
        }
        invokeCore("dynamicBeam", renderer -> renderer.onObservedDynamicBeam(beam));
    }

    public static void dynamicCelestialBody(DynamicRenderScene.CelestialBody body) {
        if (body == null) {
            return;
        }
        invokeCore("dynamicCelestialBody", renderer -> renderer.onObservedDynamicCelestialBody(body));
    }

    public static void dynamicLight(DynamicRenderScene.SceneLight light) {
        if (light == null) {
            return;
        }
        invokeCore("dynamicLight", renderer -> renderer.onObservedDynamicLight(light));
    }

    public static void clearDynamicScene() {
        invokeCore("clearDynamicScene", top.ceroxe.mcvulkanrt.renderer.RendererCore::onObservedDynamicSceneClear);
    }

    public static boolean tryReplaceLevelRender(RenderTarget mainRenderTarget) {
        try {
            return MCVulkanRT.renderer().tryReplaceLevelRender(
                    mainRenderTarget,
                    RenderObservationHooks::signalPlayerCompiledSectionReadyAfterRtPresentation
            );
        } catch (RuntimeException | LinkageError throwable) {
            long count = hookErrors.incrementAndGet();
            if (count <= 4 || count % ERROR_LOG_INTERVAL == 0) {
                MCVulkanRT.LOGGER.warn("observation hook failed: hook=levelRendererReplacement, failures={}", count, throwable);
            }
            return false;
        }
    }

    private static void signalPlayerCompiledSectionReadyAfterRtPresentation() {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null) {
            return;
        }
        ClientPacketListener connection = minecraft.getConnection();
        if (connection == null) {
            return;
        }
        Runnable callback = connection.getPlayerCompiledSectionCallback();
        if (callback == null) {
            return;
        }

        callback.run();
        long signals = playerCompiledSectionReadySignals.incrementAndGet();
        if (signals <= 4 || signals % ERROR_LOG_INTERVAL == 0L) {
            MCVulkanRT.LOGGER.info(
                    "rt replacement signalled Minecraft player compiled section ready after presented frame: signals={}",
                    signals
            );
        }
    }

    public static void sectionDirtyWithNeighbors(int sectionX, int sectionY, int sectionZ) {
        invoke("sectionDirtyWithNeighbors", telemetry -> telemetry.onSectionDirtyWithNeighbors(sectionX, sectionY, sectionZ));
    }

    public static void sectionDirtyWithNeighbors(ClientLevel level, int sectionX, int sectionY, int sectionZ) {
        sectionDirtyWithNeighbors(sectionX, sectionY, sectionZ);
        enqueueSectionRefreshWithNeighbors(level, sectionX, sectionY, sectionZ);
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

    public static void sectionRangeDirty(
            ClientLevel level,
            int sectionMinX,
            int sectionMinY,
            int sectionMinZ,
            int sectionMaxX,
            int sectionMaxY,
            int sectionMaxZ
    ) {
        sectionRangeDirty(sectionMinX, sectionMinY, sectionMinZ, sectionMaxX, sectionMaxY, sectionMaxZ);
        int minX = Math.min(sectionMinX, sectionMaxX);
        int minY = Math.min(sectionMinY, sectionMaxY);
        int minZ = Math.min(sectionMinZ, sectionMaxZ);
        int maxX = Math.max(sectionMinX, sectionMaxX);
        int maxY = Math.max(sectionMinY, sectionMaxY);
        int maxZ = Math.max(sectionMinZ, sectionMaxZ);
        long enqueues = 0L;
        for (long x = minX; x <= maxX; x++) {
            for (long y = minY; y <= maxY; y++) {
                for (long z = minZ; z <= maxZ; z++) {
                    if (enqueues >= MAX_SECTION_REFRESH_ENQUEUES_PER_EVENT) {
                        return;
                    }
                    enqueueSectionRefresh(level, (int) x, (int) y, (int) z);
                    enqueues++;
                }
            }
        }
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

        int sectionY = Math.floorDiv(pos.getY(), SectionVoxelSnapshot.SECTION_SIZE);
        ChunkPos chunkPos = chunk.getPos();
        SectionKey sectionKey = new SectionKey(chunkPos.x(), sectionY, chunkPos.z());
        invoke("blockStateChanged.sectionSnapshot", telemetry -> {
            var snapshot = CHUNK_SECTION_EXTRACTOR.extractSection(chunk, sectionY);
            if (snapshot.isPresent()) {
                telemetry.onBlockMutationSectionSnapshot(snapshot.get());
            } else {
                telemetry.onBlockMutationSectionRemoved(sectionKey);
            }
        });
        if (chunk.getLevel() instanceof ClientLevel clientLevel) {
            enqueueSectionRefreshWithNeighbors(clientLevel, chunkPos.x(), sectionY, chunkPos.z());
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
        chunkPacketReplaced(pos);
        PENDING_CHUNK_REPLACEMENTS.enqueue(new ChunkKey(pos.x(), pos.z()), chunk);
    }

    public static void chunkDropped(ChunkPos pos) {
        if (pos == null) {
            return;
        }
        PENDING_CHUNK_REPLACEMENTS.discard(new ChunkKey(pos.x(), pos.z()));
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

    private static void enqueueSectionRefresh(ClientLevel level, int sectionX, int sectionY, int sectionZ) {
        if (level == null || !level.hasChunk(sectionX, sectionZ)) {
            return;
        }
        try {
            LevelChunk chunk = level.getChunk(sectionX, sectionZ);
            if (chunk != null) {
                PENDING_SECTION_REFRESHES.enqueue(new SectionKey(sectionX, sectionY, sectionZ), chunk, sectionY);
            }
        } catch (RuntimeException | LinkageError throwable) {
            long count = hookErrors.incrementAndGet();
            if (count <= 4 || count % ERROR_LOG_INTERVAL == 0) {
                MCVulkanRT.LOGGER.warn(
                        "observation hook failed: hook=enqueueSectionRefresh, section=({}, {}, {}), failures={}",
                        sectionX,
                        sectionY,
                        sectionZ,
                        count,
                        throwable
                );
            }
        }
    }

    private static void flushPendingSectionRefreshes() {
        List<PendingSectionRefresh<LevelChunk>> pending = PENDING_SECTION_REFRESHES.drain(
                dirtySectionRefreshBudgetThisFrame(rendererBacklogSnapshot()),
                LATEST_FRAME_STATE.get()
        );
        for (PendingSectionRefresh<LevelChunk> refresh : pending) {
            flushPendingSectionRefresh(refresh);
        }
    }

    private static void flushPendingSectionRefresh(PendingSectionRefresh<LevelChunk> refresh) {
        invoke("renderDirtySectionRefresh", telemetry -> {
            var snapshot = CHUNK_SECTION_EXTRACTOR.extractSection(refresh.value(), refresh.sectionY());
            if (snapshot.isPresent()) {
                telemetry.onRenderDirtySectionSnapshot(snapshot.get());
            } else {
                telemetry.onRenderDirtySectionRemoved(refresh.key());
            }
        });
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

    static int dirtySectionRefreshBudgetThisFrame(RendererUpdateLoop.BacklogSnapshot backlog) {
        RendererUpdateLoop.BacklogSnapshot effectiveBacklog =
                backlog == null ? RendererUpdateLoop.BacklogSnapshot.empty() : backlog;
        int maxSections = positiveIntProperty(
                MAX_DIRTY_SECTION_REFRESHES_PER_FRAME_PROPERTY,
                DEFAULT_MAX_DIRTY_SECTION_REFRESHES_PER_FRAME
        );
        if (maxSections <= 1) {
            return 1;
        }
        /*
         * Dirty section refreshes carry the Minecraft-side truth for lighting,
         * fluid overlays, and neighbor-dependent faces. Treating them as optional
         * under renderer backlog leaves RT with stale material/light records right
         * where the player is editing the world. This mirrors UE5 GPUScene's dirty
         * upload contract: under pressure the budget shrinks, but visible dirty
         * records still make forward progress every frame.
         */
        if (PENDING_CHUNK_REPLACEMENTS.pendingChunks() > 0 || effectiveBacklog.isCpuBackpressured()) {
            return 1;
        }
        if (effectiveBacklog.hasLargeSceneBacklog()) {
            return Math.max(1, maxSections / 4);
        }
        if (effectiveBacklog.hasPendingRendererWork()) {
            return Math.max(1, maxSections / 2);
        }
        return maxSections;
    }

    private static void enqueueSectionRefreshWithNeighbors(ClientLevel level, int sectionX, int sectionY, int sectionZ) {
        for (int dx = -1; dx <= 1; dx++) {
            for (int dy = -1; dy <= 1; dy++) {
                for (int dz = -1; dz <= 1; dz++) {
                    enqueueSectionRefresh(level, sectionX + dx, sectionY + dy, sectionZ + dz);
                }
            }
        }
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

    private static void logCameraProbe(
            RendererFrameState frameState,
            CameraRenderState cameraRenderState,
            Matrix4fc levelModelViewMatrix
    ) {
        if (!Boolean.getBoolean(CAMERA_PROBE_ENABLED_PROPERTY)) {
            return;
        }
        long sequence = frameState.sequence();
        int interval = positiveIntProperty(CAMERA_PROBE_INTERVAL_PROPERTY, DEFAULT_CAMERA_PROBE_INTERVAL);
        if (sequence > 4L && sequence % interval != 0L) {
            return;
        }

        Matrix4fc viewRotationMatrix = cameraRenderState.viewRotationMatrix;
        String viewRotation = viewRotationMatrix == null
                ? "viewRotationMatrix=unavailable"
                : "viewRotationMatrix=["
                + viewRotationMatrix.m00() + ", " + viewRotationMatrix.m01() + ", " + viewRotationMatrix.m02() + "; "
                + viewRotationMatrix.m10() + ", " + viewRotationMatrix.m11() + ", " + viewRotationMatrix.m12() + "; "
                + viewRotationMatrix.m20() + ", " + viewRotationMatrix.m21() + ", " + viewRotationMatrix.m22() + "]";
        String levelModelView = levelModelViewMatrix == null
                ? "levelModelViewMatrix=unavailable"
                : "levelModelViewMatrix=["
                + levelModelViewMatrix.m00() + ", " + levelModelViewMatrix.m01() + ", " + levelModelViewMatrix.m02() + "; "
                + levelModelViewMatrix.m10() + ", " + levelModelViewMatrix.m11() + ", " + levelModelViewMatrix.m12() + "; "
                + levelModelViewMatrix.m20() + ", " + levelModelViewMatrix.m21() + ", " + levelModelViewMatrix.m22() + "]";
        MCVulkanRT.LOGGER.info(
                "camera probe {}, initialized={}, panoramic={}, cameraProjection=[{}, {}, {}, {}, {}, {}], {}, {}, {}",
                frameState.asLogFragment(),
                cameraRenderState.initialized,
                cameraRenderState.isPanoramicMode,
                frameState.projection00(),
                frameState.projection11(),
                frameState.projection22(),
                frameState.projection23(),
                frameState.projection32(),
                frameState.projection33(),
                levelModelView,
                viewRotation,
                rayProbeFragment(frameState)
        );
    }

    private static String rayProbeFragment(RendererFrameState frameState) {
        if (!frameState.valid()) {
            return "screenRays=unavailable";
        }

        CameraRayMath.RayScale rayScale =
                CameraRayMath.rayScale(frameState, frameState.targetWidth(), frameState.targetHeight());
        return "screenRays{" + rayScale.asLogFragment()
                + ", center=" + rayFragment(frameState, 0.0F, 0.0F, rayScale)
                + ", top=" + rayFragment(frameState, 0.0F, 1.0F, rayScale)
                + ", bottom=" + rayFragment(frameState, 0.0F, -1.0F, rayScale)
                + ", left=" + rayFragment(frameState, -1.0F, 0.0F, rayScale)
                + ", right=" + rayFragment(frameState, 1.0F, 0.0F, rayScale)
                + "}";
    }

    private static String rayFragment(
            RendererFrameState frameState,
            float ndcX,
            float ndcY,
            CameraRayMath.RayScale rayScale
    ) {
        return CameraRayMath.screenRay(frameState, ndcX, ndcY, rayScale).asLogFragment();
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

    private static String frameThrottleSummary(Minecraft minecraft) {
        if (minecraft == null) {
            return "frameThrottle{available=false, reason=minecraftUnavailable}";
        }
        FramerateLimitTracker tracker = minecraft.getFramerateLimitTracker();
        boolean iconified = minecraft.getWindow() != null && minecraft.getWindow().isIconified();
        return "frameThrottle{available=true"
                + ", reason=" + tracker.getThrottleReason()
                + ", limit=" + tracker.getFramerateLimit()
                + ", windowActive=" + minecraft.isWindowActive()
                + ", iconified=" + iconified
                + "}";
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

    record CameraBasis(Vector3f forward, Vector3f right, Vector3f up) {
        CameraBasis {
            if (forward == null || right == null || up == null) {
                throw new IllegalArgumentException("camera basis requires all axes");
            }
        }

        static CameraBasis fromOrientation(Quaternionfc orientation) {
            if (orientation == null) {
                return null;
            }

            Vector3f forward = new Vector3f(MC_FORWARD).rotate(orientation);
            Vector3f right = new Vector3f(MC_LEFT).rotate(orientation).negate();
            Vector3f up = new Vector3f(MC_UP).rotate(orientation);
            if (!normalize(forward) || !normalize(right) || !normalize(up)) {
                return null;
            }
            return new CameraBasis(forward, right, up);
        }

        private static boolean normalize(Vector3f vector) {
            float lengthSquared = vector.lengthSquared();
            if (!Float.isFinite(lengthSquared) || lengthSquared < 1.0e-12F) {
                return false;
            }
            vector.mul(FastInverseSqrt.inverseSqrt(lengthSquared));
            return Float.isFinite(vector.x()) && Float.isFinite(vector.y()) && Float.isFinite(vector.z());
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

    static final class PendingSectionRefreshes<T> {
        private final LinkedHashMap<SectionKey, PendingSectionRefresh<T>> pendingSections = new LinkedHashMap<>();
        private long nextPendingSequence = 1L;
        private long cameraPriorityDrainFrames;

        synchronized void enqueue(SectionKey key, T value, int sectionY) {
            if (key == null || value == null) {
                throw new IllegalArgumentException("pending section refresh requires key and value");
            }
            PendingSectionRefresh<T> previous = pendingSections.get(key);
            long sequence = previous == null ? nextPendingSequence() : previous.sequence();
            pendingSections.put(key, new PendingSectionRefresh<>(key, value, sectionY, sequence));
        }

        synchronized List<PendingSectionRefresh<T>> drain(int maxSections, RendererFrameState frameState) {
            if (maxSections < 0) {
                throw new IllegalArgumentException("maxSections must not be negative");
            }
            int selectedCount = Math.min(maxSections, pendingSections.size());
            if (selectedCount <= 0) {
                return List.of();
            }

            List<SectionKey> selectedKeys = selectPendingSectionKeys(selectedCount, frameState);
            List<PendingSectionRefresh<T>> selectedSections = new ArrayList<>(selectedKeys.size());
            for (SectionKey key : selectedKeys) {
                PendingSectionRefresh<T> pending = pendingSections.remove(key);
                if (pending != null) {
                    selectedSections.add(pending);
                }
            }
            return selectedSections;
        }

        synchronized int pendingSections() {
            return pendingSections.size();
        }

        synchronized void clear() {
            pendingSections.clear();
            nextPendingSequence = 1L;
            cameraPriorityDrainFrames = 0L;
        }

        private List<SectionKey> selectPendingSectionKeys(int selectedCount, RendererFrameState frameState) {
            RendererFrameState effectiveFrameState = frameState == null ? RendererFrameState.unavailable() : frameState;
            if (!effectiveFrameState.valid() || pendingSections.size() <= selectedCount) {
                return oldestPendingSectionKeys(selectedCount);
            }

            cameraPriorityDrainFrames++;
            LinkedHashSet<SectionKey> selected = new LinkedHashSet<>(selectedCount);
            addOldestPendingSectionKeys(selected, fairDrainSlots(selectedCount));

            List<Map.Entry<SectionKey, PendingSectionRefresh<T>>> prioritized =
                    new ArrayList<>(pendingSections.size());
            for (Map.Entry<SectionKey, PendingSectionRefresh<T>> entry : pendingSections.entrySet()) {
                if (!selected.contains(entry.getKey())) {
                    prioritized.add(entry);
                }
            }
            prioritized.sort(sectionCameraPriorityComparator(effectiveFrameState));
            for (Map.Entry<SectionKey, PendingSectionRefresh<T>> entry : prioritized) {
                if (selected.size() >= selectedCount) {
                    break;
                }
                selected.add(entry.getKey());
            }
            return new ArrayList<>(selected);
        }

        private List<SectionKey> oldestPendingSectionKeys(int count) {
            LinkedHashSet<SectionKey> selected = new LinkedHashSet<>(count);
            addOldestPendingSectionKeys(selected, count);
            return new ArrayList<>(selected);
        }

        private void addOldestPendingSectionKeys(Set<SectionKey> selected, int count) {
            if (count <= 0) {
                return;
            }
            for (SectionKey key : pendingSections.keySet()) {
                if (selected.size() >= count || selected.size() >= pendingSections.size()) {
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
                renumberPendingSections();
            }
            return nextPendingSequence++;
        }

        private void renumberPendingSections() {
            long sequence = 1L;
            for (Map.Entry<SectionKey, PendingSectionRefresh<T>> entry : pendingSections.entrySet()) {
                PendingSectionRefresh<T> pending = entry.getValue();
                entry.setValue(new PendingSectionRefresh<>(
                        pending.key(),
                        pending.value(),
                        pending.sectionY(),
                        sequence++
                ));
            }
            nextPendingSequence = sequence;
        }
    }

    record PendingSectionRefresh<T>(SectionKey key, T value, int sectionY, long sequence) {
        PendingSectionRefresh {
            if (key == null || value == null) {
                throw new IllegalArgumentException("pending section refresh requires key and value");
            }
            if (sectionY != key.y()) {
                throw new IllegalArgumentException("pending section refresh sectionY must match key");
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

    private static <T> Comparator<Map.Entry<SectionKey, PendingSectionRefresh<T>>> sectionCameraPriorityComparator(
            RendererFrameState frameState
    ) {
        CameraChunk cameraChunk = CameraChunk.from(frameState);
        int cameraSectionY = blockToSectionCoord(frameState.cameraY());
        return Comparator
                .comparingLong((Map.Entry<SectionKey, PendingSectionRefresh<T>> entry) ->
                        sectionManhattanDistance(entry.getKey(), cameraChunk, cameraSectionY))
                .thenComparingLong(entry -> entry.getValue().sequence())
                .thenComparingInt(entry -> entry.getKey().x())
                .thenComparingInt(entry -> entry.getKey().y())
                .thenComparingInt(entry -> entry.getKey().z());
    }

    private static long sectionManhattanDistance(SectionKey key, CameraChunk cameraChunk, int cameraSectionY) {
        return absDifference(key.x(), cameraChunk.x())
                + absDifference(key.y(), cameraSectionY)
                + absDifference(key.z(), cameraChunk.z());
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

    private static int blockToSectionCoord(double blockCoord) {
        double sectionCoord = Math.floor(blockCoord / SectionVoxelSnapshot.SECTION_SIZE);
        if (sectionCoord <= Integer.MIN_VALUE) {
            return Integer.MIN_VALUE;
        }
        if (sectionCoord >= Integer.MAX_VALUE) {
            return Integer.MAX_VALUE;
        }
        return (int) sectionCoord;
    }
}
