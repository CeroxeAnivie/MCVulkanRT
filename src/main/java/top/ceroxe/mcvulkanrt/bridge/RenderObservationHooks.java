package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.FramerateLimitTracker;
import net.minecraft.client.CloudStatus;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.LevelLoadingScreen;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.WeatherEffectRenderer;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.client.renderer.chunk.CompiledSectionMesh;
import net.minecraft.client.renderer.chunk.SectionMesh;
import net.minecraft.client.renderer.fog.FogData;
import net.minecraft.client.renderer.state.LightmapRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.SkyRenderState;
import net.minecraft.client.renderer.state.level.WeatherRenderState;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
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
import org.joml.Vector4fc;
import top.ceroxe.mcvulkanrt.MCVulkanRT;
import top.ceroxe.mcvulkanrt.diagnostics.SmokeCameraRaycastProbe;
import top.ceroxe.mcvulkanrt.renderer.CameraRayMath;
import top.ceroxe.mcvulkanrt.renderer.CameraFluidMedium;
import top.ceroxe.mcvulkanrt.renderer.DynamicRenderScene;
import top.ceroxe.mcvulkanrt.renderer.FastInverseSqrt;
import top.ceroxe.mcvulkanrt.renderer.MinecraftEnvironmentSceneAdapter;
import top.ceroxe.mcvulkanrt.renderer.MinecraftRenderFrameTiming;
import top.ceroxe.mcvulkanrt.renderer.MinecraftRenderDistancePolicy;
import top.ceroxe.mcvulkanrt.renderer.MinecraftFramePacingPolicy;
import top.ceroxe.mcvulkanrt.renderer.MinecraftSkySceneAdapter;
import top.ceroxe.mcvulkanrt.renderer.RendererTelemetry;
import top.ceroxe.mcvulkanrt.renderer.RendererCore;
import top.ceroxe.mcvulkanrt.renderer.RendererFrameState;
import top.ceroxe.mcvulkanrt.renderer.RendererUpdateLoop;
import top.ceroxe.mcvulkanrt.renderer.RtForegroundAdmissionFlightRecorder;
import top.ceroxe.mcvulkanrt.renderer.RtFirstFrontCausalityRecorder;
import top.ceroxe.mcvulkanrt.renderer.RtTakeoverBridgeTelemetry;
import top.ceroxe.mcvulkanrt.renderer.RtTakeoverTimeline;
import top.ceroxe.mcvulkanrt.renderer.VanillaLightmapState;
import top.ceroxe.mcvulkanrt.renderer.scene.ChunkSnapshot;
import top.ceroxe.mcvulkanrt.renderer.scene.ChunkKey;
import top.ceroxe.mcvulkanrt.renderer.scene.RtTextureCatalog;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionMesher;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SceneUpdateBatch;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionVoxelSnapshot;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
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
    private static final int DEFAULT_LOADING_MAX_CHUNK_SNAPSHOTS_PER_FRAME = 16;
    private static final int DEFAULT_MAX_DIRTY_SECTION_REFRESHES_PER_FRAME = 8;
    private static final long DEFAULT_MAX_CHUNK_FLUSH_MICROS_PER_FRAME = 250L;
    private static final long DEFAULT_LOADING_MAX_CHUNK_FLUSH_MICROS_PER_FRAME = 4_000L;
    private static final long DEFAULT_MAX_DIRTY_SECTION_FLUSH_MICROS_PER_FRAME = 250L;
    private static final int MAX_SECTION_REFRESH_ENQUEUES_PER_EVENT = 4096;
    private static final int CHUNK_PRIORITY_FAIR_DRAIN_INTERVAL = 8;
    private static final int CHUNK_PRIORITY_FAIR_QUOTA_DIVISOR = 8;
    private static final int DEFAULT_CAMERA_PROBE_INTERVAL = 120;
    private static final String MAX_CHUNK_SNAPSHOTS_PER_FRAME_PROPERTY =
            "mcvulkanrt.bridge.maxChunkSnapshotsPerFrame";
    private static final String MAX_DIRTY_SECTION_REFRESHES_PER_FRAME_PROPERTY =
            "mcvulkanrt.bridge.maxDirtySectionRefreshesPerFrame";
    private static final String MAX_CHUNK_FLUSH_MICROS_PER_FRAME_PROPERTY =
            "mcvulkanrt.bridge.maxChunkFlushMicrosPerFrame";
    private static final String MAX_DIRTY_SECTION_FLUSH_MICROS_PER_FRAME_PROPERTY =
            "mcvulkanrt.bridge.maxDirtySectionFlushMicrosPerFrame";
    private static final String CAMERA_PROBE_ENABLED_PROPERTY =
            "mcvulkanrt.bridge.cameraProbe.enabled";
    private static final String CAMERA_PROBE_INTERVAL_PROPERTY =
            "mcvulkanrt.bridge.cameraProbe.interval";
    private static final AtomicLong hookErrors = new AtomicLong();
    private static final AtomicLong levelFrameStates = new AtomicLong();
    private static final AtomicLong lightmapStates = new AtomicLong();
    private static final AtomicLong backgroundPacketInvalidations = new AtomicLong();
    private static final AtomicLong backgroundDeferredInvalidations = new AtomicLong();
    private static final AtomicLong foregroundFirstAdmissions = new AtomicLong();
    private static final AtomicLong foregroundContentAdmissions = new AtomicLong();
    private static final AtomicLong foregroundReextractAfterEviction = new AtomicLong();
    private static final AtomicLong foregroundSourceReuses = new AtomicLong();
    private static final AtomicLong bootstrapPinClears = new AtomicLong();
    private static final AtomicLong lightRefreshesCoveredByPendingChunkSnapshots = new AtomicLong();
    private static final AtomicReference<ResidentWindowSnapshot> RESIDENT_WINDOW_SNAPSHOT =
            new AtomicReference<>(ResidentWindowSnapshot.empty());
    private static final AtomicReference<RendererFrameState> LATEST_FRAME_STATE =
            new AtomicReference<>(RendererFrameState.unavailable());
    private static final AtomicReference<Set<SectionKey>> VISIBLE_SECTION_KEYS =
            new AtomicReference<>(Set.of());
    private static final AtomicReference<Set<ChunkKey>> VISIBLE_CHUNK_KEYS =
            new AtomicReference<>(Set.of());
    private static final AtomicReference<Set<ChunkKey>> RESIDENT_CHUNK_KEYS =
            new AtomicReference<>(Set.of());
    private static final AtomicReference<Set<ChunkKey>> SNAPSHOTTED_CHUNK_KEYS =
            new AtomicReference<>(Set.of());
    private static final AtomicReference<Set<ChunkKey>> BACKGROUND_CHUNK_INVALIDATION_KEYS =
            new AtomicReference<>(Set.of());
    private static final AtomicReference<ChunkKey> RESIDENT_WINDOW_CAMERA_CHUNK =
            new AtomicReference<>();
    private static final AtomicReference<ClientLevel> ACTIVE_LEVEL = new AtomicReference<>();
    private static final ChunkSectionExtractor CHUNK_SECTION_EXTRACTOR = new ChunkSectionExtractor();
    private static final PendingChunkReplacements<LevelChunk> PENDING_CHUNK_REPLACEMENTS =
            new PendingChunkReplacements<>();
    private static final PendingChunkReplacements<LevelChunk> PENDING_RESIDENT_CHUNK_REPLACEMENTS =
            new PendingChunkReplacements<>();
    private static final PendingChunkReplacements<LevelChunk> PENDING_UNCLASSIFIED_CHUNK_REPLACEMENTS =
            new PendingChunkReplacements<>();
    private static final PendingSectionRefreshes<LevelChunk> PENDING_SECTION_REFRESHES =
            new PendingSectionRefreshes<>();
    private static final RtTakeoverBridgeTelemetry TAKEOVER_BRIDGE_TELEMETRY =
            new RtTakeoverBridgeTelemetry();
    private static final AtomicReference<RtTakeoverBridgeTelemetry.Snapshot> COMPLETED_TAKEOVER_BRIDGE_FRAME =
            new AtomicReference<>(TAKEOVER_BRIDGE_TELEMETRY.snapshot());
    private static final Vector3f MC_FORWARD = new Vector3f(0.0F, 0.0F, -1.0F);
    private static final Vector3f MC_LEFT = new Vector3f(-1.0F, 0.0F, 0.0F);
    private static final Vector3f MC_UP = new Vector3f(0.0F, 1.0F, 0.0F);

    private RenderObservationHooks() {
    }

    public static void frameStart(boolean tick) {
        COMPLETED_TAKEOVER_BRIDGE_FRAME.set(
                TAKEOVER_BRIDGE_TELEMETRY.beginFrame(MinecraftRenderFrameTiming.currentFrameSequence())
        );
        MinecraftRenderDistancePolicy.applyDefault(Minecraft.getInstance());
        SectionMesher.enableMinecraftFluidOcclusionShapes();
        VanillaSubmitCaptureContext.frameStart();
        boolean loadingScreenActive = levelLoadingScreenActive();
        prewarmLoadingTerrain(loadingScreenActive);
        invokeCore("frameStart", renderer -> {
            renderer.onObservedLoadingScreenState(loadingScreenActive);
            renderer.onObservedFrameStart(tick);
        });
    }

    /** Called after vanilla LevelLoadingScreen has actually released its screen. */
    public static void levelLoadingScreenHidden() {
        RtFirstFrontCausalityRecorder.recordLifecycle("mcLoadingHidden", visibleSectionClassification());
        invokeCore("levelLoadingScreenHidden", RendererCore::onObservedLoadingScreenHidden);
    }

    /**
     * Records vanilla's level-ready edge. RT work is intentionally not advanced
     * here: this callback shares Minecraft's render thread and used to duplicate
     * the upload-boundary pump in the same frame.
     */
    public static void levelLoadingScreenReady() {
        takeoverLifecycleEdge("loadingReadyObserved");
    }

    public static void takeoverLifecycleEdge(String edge) {
        RtTakeoverTimeline.logEdge(edge, visibleSectionClassification());
    }

    public static void worldChanged(ClientLevel level) {
        ClientLevel previous = ACTIVE_LEVEL.getAndSet(level);
        if (previous == level) {
            return;
        }
        LATEST_FRAME_STATE.set(RendererFrameState.unavailable());
        VISIBLE_SECTION_KEYS.set(Set.of());
        VISIBLE_CHUNK_KEYS.set(Set.of());
        RESIDENT_CHUNK_KEYS.set(Set.of());
        SNAPSHOTTED_CHUNK_KEYS.set(Set.of());
        BACKGROUND_CHUNK_INVALIDATION_KEYS.set(Set.of());
        RESIDENT_WINDOW_CAMERA_CHUNK.set(null);
        PENDING_CHUNK_REPLACEMENTS.clear();
        PENDING_RESIDENT_CHUNK_REPLACEMENTS.clear();
        PENDING_UNCLASSIFIED_CHUNK_REPLACEMENTS.clear();
        RESIDENT_WINDOW_SNAPSHOT.set(ResidentWindowSnapshot.empty());
        PENDING_SECTION_REFRESHES.clear();
        lightRefreshesCoveredByPendingChunkSnapshots.set(0L);
        TAKEOVER_BRIDGE_TELEMETRY.reset();
        RtForegroundAdmissionFlightRecorder.reset();
        RtFirstFrontCausalityRecorder.reset();
        COMPLETED_TAKEOVER_BRIDGE_FRAME.set(TAKEOVER_BRIDGE_TELEMETRY.snapshot());
        VanillaSubmitCaptureContext.frameStart();
        invokeCore("worldChanged", top.ceroxe.mcvulkanrt.renderer.RendererCore::onObservedWorldChanged);
    }

    public static void textureAnimationsTick() {
        try {
            RtTextureCatalog.advanceAnimations();
        } catch (RuntimeException | LinkageError throwable) {
            long count = hookErrors.incrementAndGet();
            if (count <= 4 || count % ERROR_LOG_INTERVAL == 0) {
                MCVulkanRT.LOGGER.warn(
                        "observation hook failed: hook=textureAnimationsTick, failures={}",
                        count,
                        throwable
                );
            }
        }
    }

    public static void frameThrottleState(Minecraft minecraft) {
        invoke("frameThrottleState", telemetry -> telemetry.onFrameThrottleState(frameThrottleSummary(minecraft)));
    }

    public static void frameEnd() {
        MinecraftRenderFrameTiming.beginStage(MinecraftRenderFrameTiming.Stage.FRAME_END_FLUSH);
        try {
            boolean bootstrapPending = renderReplacementBootstrapPending();
            flushPendingChunkReplacements(bootstrapPending);
            if (!bootstrapPending) {
                flushPendingResidentChunkReplacements(false);
            }
            flushPendingSectionRefreshes();
        } finally {
            MinecraftRenderFrameTiming.endStage(MinecraftRenderFrameTiming.Stage.FRAME_END_FLUSH);
        }
        MinecraftRenderFrameTiming.beginStage(MinecraftRenderFrameTiming.Stage.FRAME_END_RT_CORE);
        try {
            invokeCore("frameEnd", renderer -> renderer.onObservedFrameEnd());
        } finally {
            MinecraftRenderFrameTiming.endStage(MinecraftRenderFrameTiming.Stage.FRAME_END_RT_CORE);
        }
    }

    public static void prepareRtTerrainFrame(int renderDistanceSections) {
        long start = System.nanoTime();
        boolean loadingScreenActive = levelLoadingScreenActive();
        /*
         * LevelLoadingScreen belongs to Minecraft's player-section lifecycle. It can
         * remain visible after the first complete RT front is committed, so using it
         * as an ingestion permit turns background resident convergence into an
         * unbounded render-thread transaction during RT ACTIVE. Bootstrap capacity
         * exists solely to create that first complete front; steady-state frameEnd()
         * owns all later bounded streaming.
         */
        boolean bootstrapIngestionActive = bootstrapIngestionActive(!renderReplacementBootstrapPending());
        if (bootstrapIngestionActive) {
            flushPendingChunkReplacements(true);
            flushPendingSectionRefreshes();
        }
        int checkedRenderDistance = Math.max(1, renderDistanceSections);
        invokeCore(
                "rtTerrainFramePreparation",
                renderer -> renderer.onObservedTerrainFramePreparation(
                        checkedRenderDistance,
                        loadingScreenActive,
                        pendingBridgeChunkKeys(
                                PENDING_CHUNK_REPLACEMENTS.snapshotKeys(),
                                PENDING_RESIDENT_CHUNK_REPLACEMENTS.snapshotKeys()
                        ),
                        PENDING_SECTION_REFRESHES.snapshotKeys()
                )
        );
        TAKEOVER_BRIDGE_TELEMETRY.recordTerrainPrepare(System.nanoTime() - start);
    }

    /**
     * Advances already-submitted bootstrap work at natural boundaries inside
     * LevelRenderer.render(). This never waits for workers or the GPU; each call
     * only merges completed CPU results and polls existing Vulkan submissions.
     */
    public static void pumpRtBootstrap() {
        if (!renderReplacementBootstrapPending()) {
            return;
        }
        long start = System.nanoTime();
        try {
            invokeCore("rtBootstrapPump", RendererCore::onObservedRtBootstrapPump);
        } finally {
            TAKEOVER_BRIDGE_TELEMETRY.recordBootstrapPump(System.nanoTime() - start);
        }
    }

    static Set<ChunkKey> pendingBridgeChunkKeys(
            Set<ChunkKey> foregroundChunkKeys,
            Set<ChunkKey> residentChunkKeys
    ) {
        if (foregroundChunkKeys.isEmpty()) {
            return Set.copyOf(residentChunkKeys);
        }
        if (residentChunkKeys.isEmpty()) {
            return Set.copyOf(foregroundChunkKeys);
        }
        LinkedHashSet<ChunkKey> pendingChunkKeys = new LinkedHashSet<>(foregroundChunkKeys);
        pendingChunkKeys.addAll(residentChunkKeys);
        return Set.copyOf(pendingChunkKeys);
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
        refreshResidentChunkWindow(frameState);
        logCameraProbe(frameState, cameraRenderState, levelModelViewMatrix);
        SmokeCameraRaycastProbe.afterFrameState(frameState);
        invokeCore("levelRendererFrameState", renderer -> renderer.onObservedLevelFrameState(frameState));
    }

    public static void visibleSections(Iterable<SectionRenderDispatcher.RenderSection> visibleSections) {
        if (visibleSections == null) {
            return;
        }
        LinkedHashSet<SectionKey> keys = new LinkedHashSet<>();
        LinkedHashSet<SectionKey> drawableKeys = new LinkedHashSet<>();
        for (SectionRenderDispatcher.RenderSection section : visibleSections) {
            if (section == null) {
                continue;
            }
            long node = section.getSectionNode();
            SectionKey key = new SectionKey(SectionPos.x(node), SectionPos.y(node), SectionPos.z(node));
            keys.add(key);
            SectionMesh mesh = section.getSectionMesh();
            if (mesh != CompiledSectionMesh.UNCOMPILED
                    && mesh != CompiledSectionMesh.EMPTY
                    && mesh.hasRenderableLayers()) {
                drawableKeys.add(key);
            }
        }
        List<SectionKey> immutableKeys = List.copyOf(keys);
        List<SectionKey> immutableDrawableKeys = List.copyOf(drawableKeys);
        Set<SectionKey> nextVisibleKeys = Set.copyOf(immutableKeys);
        RtForegroundAdmissionFlightRecorder.observeVisibleAuthority(nextVisibleKeys);
        RtFirstFrontCausalityRecorder.recordLifecycle(
                "mcAuthoritativeFrustum",
                "visibleSections=" + nextVisibleKeys.size() + ", drawableSections=" + drawableKeys.size()
        );
        for (SectionKey key : nextVisibleKeys) {
            RtFirstFrontCausalityRecorder.recordSectionKey(
                    "mcVisibleAuthority",
                    key,
                    "visibleSections=" + nextVisibleKeys.size() + ", drawable=" + drawableKeys.contains(key)
            );
        }
        Set<SectionKey> previousVisibleSectionKeys = VISIBLE_SECTION_KEYS.getAndSet(nextVisibleKeys);
        Set<ChunkKey> nextVisibleChunkKeys = ChunkColumnAdmission.visibleColumns(nextVisibleKeys);
        VISIBLE_CHUNK_KEYS.set(nextVisibleChunkKeys);
        invoke("visibleSectionPins", telemetry -> telemetry.onVisibleSectionKeys(nextVisibleKeys));
        invokeCore(
                "visibleSections",
                renderer -> renderer.onObservedVisibleSections(immutableKeys, immutableDrawableKeys)
        );
        if (!nextVisibleChunkKeys.isEmpty()) {
            clearBootstrapResidentChunkPins();
        }
        Set<ChunkKey> enteredVisibleChunkColumns = newlyVisibleChunkColumns(
                previousVisibleSectionKeys, nextVisibleKeys
        );
        if (!enteredVisibleChunkColumns.isEmpty()) {
            enqueueNewlyVisibleChunkColumns(enteredVisibleChunkColumns);
        }
        /*
         * LevelExtractor has just published Minecraft's authoritative frustum.
         * Queue and extract its newly visible chunk sources before pumping RT so
         * the priority view installed above can select these sections in this
         * same loading-covered frame. The old order pumped first and left the
         * new foreground waiting for a later outer frame, which is exactly the
         * post-loading 38 -> 49 -> 55 expansion observed by the flight recorder.
         */
    }

    public static void frustumVisibleSectionsPublished(
            Iterable<SectionRenderDispatcher.RenderSection> visibleSections
    ) {
        visibleSections(visibleSections);
        RtTakeoverTimeline.logEdge("frustumPublished", visibleSectionClassification());
    }

    private static String visibleSectionClassification() {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null || minecraft.levelRenderer == null) {
            return "visible=0, uncompiled=0, empty=0, drawable=0";
        }
        int visible = 0;
        int uncompiled = 0;
        int empty = 0;
        int drawable = 0;
        List<SectionKey> uncompiledKeys = new java.util.ArrayList<>();
        List<SectionKey> drawableKeys = new java.util.ArrayList<>();
        for (SectionRenderDispatcher.RenderSection section : minecraft.levelRenderer.visibleSections()) {
            if (section == null) {
                continue;
            }
            visible++;
            SectionMesh mesh = section.getSectionMesh();
            long sectionNode = section.getSectionNode();
            SectionKey key = new SectionKey(
                    SectionPos.x(sectionNode),
                    SectionPos.y(sectionNode),
                    SectionPos.z(sectionNode)
            );
            if (mesh == CompiledSectionMesh.UNCOMPILED) {
                uncompiled++;
                uncompiledKeys.add(key);
            } else if (mesh == CompiledSectionMesh.EMPTY) {
                empty++;
            } else if (mesh.hasRenderableLayers()) {
                drawable++;
                drawableKeys.add(key);
            } else {
                empty++;
            }
        }
        return "visible=" + visible
                + ", uncompiled=" + uncompiled
                + ", empty=" + empty
                + ", drawable=" + drawable
                + ", uncompiledKeys=" + diagnosticKeys(uncompiledKeys)
                + ", drawableKeys=" + diagnosticKeys(drawableKeys);
    }

    private static String diagnosticKeys(List<SectionKey> keys) {
        if (keys.size() <= 32) {
            return keys.toString();
        }
        return keys.subList(0, 32) + "...(" + keys.size() + " total)";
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

    public static void levelRendererTelemetryEnd() {
        invoke("levelRendererTelemetryEnd", RendererTelemetry::onLevelRendererEnd);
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

    public static void environmentRenderState(
            CameraRenderState cameraState,
            WeatherRenderState weatherState,
            int cloudColor,
            float cloudHeight,
            long gameTime,
            CloudStatus cloudStatus,
            int cloudRange,
            float partialTicks,
            Vector4fc fallbackFogColor,
            boolean skyVisible
    ) {
        if (cameraState == null) {
            return;
        }

        FogData fogData = cameraState.fogData;
        Vector4fc fogColor = fogData != null && fogData.color != null ? fogData.color : fallbackFogColor;
        if (fogColor != null) {
            DynamicRenderScene.EnvironmentState environmentState =
                    MinecraftEnvironmentSceneAdapter.environmentState(
                            fogColor.x(),
                            fogColor.y(),
                            fogColor.z(),
                            fogColor.w(),
                            fogData == null ? 0.0F : fogData.environmentalStart,
                            fogData == null ? 0.0F : fogData.environmentalEnd,
                            fogData == null ? 0.0F : fogData.renderDistanceStart,
                            fogData == null ? 0.0F : fogData.renderDistanceEnd,
                            fogData == null ? 0.0F : fogData.skyEnd,
                            fogData == null ? 0.0F : fogData.cloudEnd,
                            cloudColor,
                            cloudHeight,
                            cloudRange,
                            cloudStatus == null ? 0 : cloudStatus.ordinal(),
                            gameTime,
                            partialTicks,
                            skyVisible
                    );
            dynamicEnvironmentState(environmentState);
        }

        if (weatherState == null || weatherState.intensity <= 0.0F || weatherState.radius <= 0
                || cameraState.pos == null) {
            return;
        }
        submitWeatherColumns(
                DynamicRenderScene.WeatherKind.RAIN,
                weatherState.rainColumns,
                weatherState.intensity,
                weatherState.radius,
                cameraState.pos.x,
                cameraState.pos.z
        );
        submitWeatherColumns(
                DynamicRenderScene.WeatherKind.SNOW,
                weatherState.snowColumns,
                weatherState.intensity,
                weatherState.radius,
                cameraState.pos.x,
                cameraState.pos.z
        );
    }

    private static void submitWeatherColumns(
            DynamicRenderScene.WeatherKind kind,
            List<WeatherEffectRenderer.ColumnInstance> columns,
            float intensity,
            int radius,
            double cameraX,
            double cameraZ
    ) {
        if (columns == null || columns.isEmpty()) {
            return;
        }
        for (WeatherEffectRenderer.ColumnInstance column : columns) {
            if (column == null) {
                continue;
            }
            DynamicRenderScene.WeatherColumn fact = MinecraftEnvironmentSceneAdapter.weatherColumn(
                    kind,
                    column.x(),
                    column.z(),
                    column.bottomY(),
                    column.topY(),
                    column.uOffset(),
                    column.vOffset(),
                    column.lightCoords(),
                    intensity,
                    radius,
                    cameraX,
                    cameraZ
            );
            if (fact.alpha() > 1.0F / 255.0F) {
                dynamicWeatherColumn(fact);
            }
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

    public static void dynamicWeatherColumn(DynamicRenderScene.WeatherColumn column) {
        if (column == null) {
            return;
        }
        invokeCore("dynamicWeatherColumn", renderer -> renderer.onObservedDynamicWeatherColumn(column));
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

    public static void dynamicEnvironmentState(DynamicRenderScene.EnvironmentState state) {
        if (state == null) {
            return;
        }
        invokeCore("dynamicEnvironmentState", renderer -> renderer.onObservedDynamicEnvironmentState(state));
    }

    public static void clearDynamicScene() {
        invokeCore("clearDynamicScene", top.ceroxe.mcvulkanrt.renderer.RendererCore::onObservedDynamicSceneClear);
    }

    public static boolean tryReplaceLevelRender(RenderTarget mainRenderTarget) {
        long start = System.nanoTime();
        try {
            return MCVulkanRT.renderer().tryReplaceLevelRender(mainRenderTarget);
        } catch (RuntimeException | LinkageError throwable) {
            long count = hookErrors.incrementAndGet();
            if (count <= 4 || count % ERROR_LOG_INTERVAL == 0) {
                MCVulkanRT.LOGGER.warn("observation hook failed: hook=levelRendererReplacement, failures={}", count, throwable);
            }
            return false;
        } finally {
            TAKEOVER_BRIDGE_TELEMETRY.recordReplacement(System.nanoTime() - start);
        }
    }

    /** Snapshot of the bridge work associated with the current Minecraft outer frame. */
    public static RtTakeoverBridgeTelemetry.Snapshot takeoverBridgeTelemetrySnapshot() {
        return TAKEOVER_BRIDGE_TELEMETRY.snapshot();
    }

    /** Completed bridge work for the outer Minecraft frame that just ended. */
    public static RtTakeoverBridgeTelemetry.Snapshot completedTakeoverBridgeTelemetrySnapshot() {
        return COMPLETED_TAKEOVER_BRIDGE_FRAME.get();
    }

    public static boolean renderReplacementOwnsWorldTail() {
        try {
            return MCVulkanRT.renderer().renderReplacementOwnsWorldTail();
        } catch (RuntimeException | LinkageError throwable) {
            long count = hookErrors.incrementAndGet();
            if (count <= 4 || count % ERROR_LOG_INTERVAL == 0) {
                MCVulkanRT.LOGGER.warn("observation hook failed: hook=worldTailOwnership, failures={}", count, throwable);
            }
            return false;
        }
    }

    public static void sectionDirtyWithNeighbors(int sectionX, int sectionY, int sectionZ) {
        invoke("sectionDirtyWithNeighbors", telemetry -> telemetry.onSectionDirtyWithNeighbors(sectionX, sectionY, sectionZ));
    }

    public static void sectionDirty(ClientLevel level, int sectionX, int sectionY, int sectionZ) {
        ChunkKey chunkKey = new ChunkKey(sectionX, sectionZ);
        if (shouldEnqueueLightSectionRefresh(hasPendingChunkSnapshot(chunkKey))) {
            enqueueSectionRefresh(
                    level,
                    sectionX,
                    sectionY,
                    sectionZ,
                    SceneUpdateBatch.sourceFlagsForRenderDirty()
            );
            return;
        }
        lightRefreshesCoveredByPendingChunkSnapshots.incrementAndGet();
    }

    /**
     * A pending complete chunk snapshot is extracted after Minecraft has applied
     * queued light data, so it already captures the section's final sky/block
     * light values. Once that snapshot has drained, later light notifications
     * must remain independent refreshes.
     */
    static boolean shouldEnqueueLightSectionRefresh(boolean completeChunkSnapshotPending) {
        return !completeChunkSnapshotPending;
    }

    private static boolean hasPendingChunkSnapshot(ChunkKey chunkKey) {
        return PENDING_CHUNK_REPLACEMENTS.contains(chunkKey)
                || PENDING_RESIDENT_CHUNK_REPLACEMENTS.contains(chunkKey)
                || PENDING_UNCLASSIFIED_CHUNK_REPLACEMENTS.contains(chunkKey);
    }

    public static void sectionDirtyWithNeighbors(ClientLevel level, int sectionX, int sectionY, int sectionZ) {
        sectionDirtyWithNeighbors(sectionX, sectionY, sectionZ);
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
        if (!(chunk.getLevel() instanceof ClientLevel clientLevel)) {
            return;
        }
        if (!changed) {
            blockStateChanged(pos, false);
            return;
        }

        /*
         * LevelChunk.setBlockState also materializes packet/world data and can
         * fire tens of thousands of times before one frame boundary. Vanilla
         * records section dirtiness and compiles once later; mirror that here.
         * PendingSectionRefreshes coalesces writes by SectionKey and preserves
         * the stronger mutation source for RT scheduling.
         */
        enqueueBlockDirtyRefreshes(clientLevel, pos);
    }

    public static void chunkPacketReplaced(ChunkPos pos) {
        if (pos == null) {
            return;
        }
        invoke("chunkPacketReplaced", telemetry -> telemetry.onChunkPacketReplacement(pos.x(), pos.z()));
    }

    public static void chunkPacketReplaced(LevelChunk chunk) {
        if (!isClientRenderSceneChunk(chunk)) {
            return;
        }

        ChunkPos pos = chunk.getPos();
        ChunkKey chunkKey = new ChunkKey(pos.x(), pos.z());
        RendererFrameState frameState = LATEST_FRAME_STATE.get();
        if (frameState == null || !frameState.valid()) {
            PENDING_UNCLASSIFIED_CHUNK_REPLACEMENTS.enqueue(chunkKey, chunk);
            return;
        }
        if (ChunkColumnAdmission.admitsPacket(chunkKey, VISIBLE_CHUNK_KEYS.get(), frameState)) {
            enqueueForegroundChunkReplacement(chunkKey, chunk, true);
            return;
        }
        markBackgroundChunkInvalidation(chunkKey, false);
    }

    static boolean isClientRenderSceneChunk(LevelChunk chunk) {
        return chunk != null && ownsClientRenderScene(chunk.getLevel());
    }

    static boolean ownsClientRenderScene(Object level) {
        return level instanceof ClientLevel;
    }

    public static void chunkDropped(ChunkPos pos) {
        if (pos == null) {
            return;
        }
        ChunkKey chunkKey = new ChunkKey(pos.x(), pos.z());
        PENDING_CHUNK_REPLACEMENTS.discard(chunkKey);
        PENDING_RESIDENT_CHUNK_REPLACEMENTS.discard(chunkKey);
        PENDING_UNCLASSIFIED_CHUNK_REPLACEMENTS.discard(chunkKey);
        removeBackgroundChunkInvalidation(chunkKey);
        removeResidentChunkKey(chunkKey);
        removeSnapshottedChunkKey(chunkKey);
        invoke("chunkDropped", telemetry -> telemetry.onChunkUnload(pos.x(), pos.z()));
    }

    private static void flushPendingChunkReplacements(boolean bootstrapIngestionActive) {
        long start = System.nanoTime();
        int before = PENDING_CHUNK_REPLACEMENTS.pendingChunks();
        if (!PENDING_CHUNK_REPLACEMENTS.hasPending()) {
            TAKEOVER_BRIDGE_TELEMETRY.recordForegroundChunkFlush(0L, before, before);
            return;
        }
        Set<SectionKey> extractionTargetKeys = bootstrapIngestionActive
                ? bootstrapForegroundSectionKeys()
                : VISIBLE_SECTION_KEYS.get();
        if (extractionTargetKeys.isEmpty()) {
            extractionTargetKeys = VISIBLE_SECTION_KEYS.get();
        }
        int maxChunks = foregroundChunkSnapshotBudget(
                chunkSnapshotBudgetThisFrame(rendererBacklogSnapshot(), bootstrapIngestionActive),
                bootstrapIngestionActive,
                extractionTargetKeys
        );
        for (ChunkKey key : PENDING_CHUNK_REPLACEMENTS.snapshotKeys()) {
            RtForegroundAdmissionFlightRecorder.recordChunk(
                    key,
                    "chunkFlushCandidate",
                    "bootstrap=" + bootstrapIngestionActive + ", pending=" + before + ", maxChunks=" + maxChunks
            );
        }
        long deadlineNanos = flushDeadlineNanos(
                bootstrapIngestionActive
                        ? DEFAULT_LOADING_MAX_CHUNK_FLUSH_MICROS_PER_FRAME
                        : maxChunkFlushMicrosPerFrame()
        );
        RendererFrameState frameState = LATEST_FRAME_STATE.get();
        int processedChunks = 0;
        boolean deadlineReached = false;
        boolean drainReturnedNoCandidate = false;
        List<PendingChunk<LevelChunk>> drainedChunks = new ArrayList<>();
        while (processedChunks < maxChunks) {
            PendingChunk<LevelChunk> chunk = PENDING_CHUNK_REPLACEMENTS.drainOne(frameState);
            if (chunk == null) {
                drainReturnedNoCandidate = true;
                break;
            }
            drainedChunks.add(chunk);
            processedChunks++;
            if (processedChunks > 0 && System.nanoTime() >= deadlineNanos) {
                deadlineReached = true;
                break;
            }
        }
        flushPendingChunkReplacementBatch(drainedChunks, extractionTargetKeys);
        String deferredReason = deadlineReached
                ? "timeBudget"
                : (processedChunks >= maxChunks ? "chunkCountBudget" : "drainReturnedNoCandidate");
        for (ChunkKey key : PENDING_CHUNK_REPLACEMENTS.snapshotKeys()) {
            RtForegroundAdmissionFlightRecorder.recordChunk(
                    key,
                    "chunkFlushDeferred",
                    "reason=" + deferredReason + ", processed=" + processedChunks
                            + ", maxChunks=" + maxChunks + ", drainReturnedNoCandidate=" + drainReturnedNoCandidate
            );
        }
        TAKEOVER_BRIDGE_TELEMETRY.recordForegroundChunkFlush(
                System.nanoTime() - start,
                before,
                PENDING_CHUNK_REPLACEMENTS.pendingChunks()
        );
    }

    private static void flushPendingChunkReplacement(PendingChunk<LevelChunk> pending) {
        chunkPacketReplaced(pending.value().getPos());
        invoke("streamingChunkSnapshot", telemetry ->
                telemetry.onStreamingChunkSnapshotReplacement(CHUNK_SECTION_EXTRACTOR.extract(pending.value()))
        );
        addSnapshottedChunkKey(pending.key());
    }

    private static void flushPendingChunkReplacementBatch(
            List<PendingChunk<LevelChunk>> pendingChunks,
            Set<SectionKey> extractionTargetKeys
    ) {
        if (pendingChunks.isEmpty()) {
            return;
        }
        flushPendingForegroundSectionReplacementBatch(pendingChunks, extractionTargetKeys);
    }

    private static void flushPendingForegroundSectionReplacementBatch(
            List<PendingChunk<LevelChunk>> pendingChunks,
            Set<SectionKey> extractionTargetKeys
    ) {
        Objects.requireNonNull(extractionTargetKeys, "extractionTargetKeys");
        List<ChunkSnapshot> snapshots = new ArrayList<>(pendingChunks.size());
        Set<SectionKey> requestedSectionKeys = new LinkedHashSet<>();
        for (PendingChunk<LevelChunk> pending : pendingChunks) {
            Set<SectionKey> requestedForChunk = new LinkedHashSet<>();
            for (SectionKey key : extractionTargetKeys) {
                if (key.chunkKey().equals(pending.key())) {
                    requestedForChunk.add(key);
                }
            }
            if (!requestedForChunk.isEmpty()) {
                long extractionStartNanos = System.nanoTime();
                for (SectionKey key : requestedForChunk) {
                    RtFirstFrontCausalityRecorder.recordSectionKey(
                            "bridgeExtractionStarted",
                            key,
                            "chunk=" + pending.key() + ", requestedSections=" + requestedForChunk.size()
                    );
                }
                RtForegroundAdmissionFlightRecorder.recordChunk(
                        pending.key(),
                        "foregroundSectionExtractionStart",
                        "requestedSections=" + requestedForChunk.size()
                );
                ChunkSnapshot snapshot = CHUNK_SECTION_EXTRACTOR.extractSections(
                        pending.value(), requestedForChunk
                );
                snapshots.add(snapshot);
                requestedSectionKeys.addAll(requestedForChunk);
                long extractionMicros = (System.nanoTime() - extractionStartNanos) / 1_000L;
                for (SectionKey key : requestedForChunk) {
                    RtFirstFrontCausalityRecorder.recordSectionKey(
                            "bridgeExtractionCompleted",
                            key,
                            "chunk=" + pending.key() + ", extractionMicros=" + extractionMicros
                    );
                }
                RtForegroundAdmissionFlightRecorder.recordChunkSnapshot(
                    snapshot,
                    "foregroundSectionExtractionComplete",
                    "requestedSections=" + requestedForChunk.size()
                                + ", extractionMicros=" + extractionMicros
                );
            } else {
                markBackgroundChunkInvalidation(pending.key(), true);
            }
        }
        if (!requestedSectionKeys.isEmpty()) {
            invoke("foregroundSectionSnapshotBatch", telemetry ->
                    telemetry.onForegroundSectionSnapshotReplacements(snapshots, requestedSectionKeys)
            );
            for (SectionKey key : requestedSectionKeys) {
                RtFirstFrontCausalityRecorder.recordSectionKey(
                        "bridgeSceneDatabasePublished",
                        key,
                        "batchChunks=" + snapshots.size()
                );
            }
        }
    }

    private static void flushPendingResidentChunkReplacements(boolean bootstrapIngestionActive) {
        long start = System.nanoTime();
        int before = PENDING_RESIDENT_CHUNK_REPLACEMENTS.pendingChunks();
        if (!PENDING_RESIDENT_CHUNK_REPLACEMENTS.hasPending()) {
            TAKEOVER_BRIDGE_TELEMETRY.recordResidentChunkFlush(0L, before, before);
            return;
        }
        RendererUpdateLoop.BacklogSnapshot backlog = rendererBacklogSnapshot();
        int maxChunks = chunkSnapshotBudgetThisFrame(backlog, bootstrapIngestionActive);
        long deadlineNanos = flushDeadlineNanos(
                bootstrapIngestionActive
                        ? DEFAULT_LOADING_MAX_CHUNK_FLUSH_MICROS_PER_FRAME
                        : maxChunkFlushMicrosPerFrame()
        );
        RendererFrameState frameState = LATEST_FRAME_STATE.get();
        int processedChunks = 0;
        List<PendingChunk<LevelChunk>> drainedChunks = new ArrayList<>();
        while (processedChunks < maxChunks) {
            PendingChunk<LevelChunk> pending = PENDING_RESIDENT_CHUNK_REPLACEMENTS.drainOne(frameState);
            if (pending == null) {
                break;
            }
            drainedChunks.add(pending);
            processedChunks++;
            if (System.nanoTime() >= deadlineNanos) {
                break;
            }
        }
        flushPendingChunkReplacementBatch(drainedChunks, VISIBLE_SECTION_KEYS.get());
        TAKEOVER_BRIDGE_TELEMETRY.recordResidentChunkFlush(
                System.nanoTime() - start,
                before,
                PENDING_RESIDENT_CHUNK_REPLACEMENTS.pendingChunks()
        );
    }

    private static void enqueueSectionRefresh(
            ClientLevel level,
            int sectionX,
            int sectionY,
            int sectionZ,
            int sourceFlags
    ) {
        if (level == null || !level.hasChunk(sectionX, sectionZ)) {
            return;
        }
        SectionKey key = new SectionKey(sectionX, sectionY, sectionZ);
        if (!VISIBLE_SECTION_KEYS.get().contains(key)) {
            return;
        }
        try {
            LevelChunk chunk = level.getChunk(sectionX, sectionZ);
            if (chunk != null) {
                PENDING_SECTION_REFRESHES.enqueue(key, chunk, sectionY, sourceFlags);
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
        long start = System.nanoTime();
        int before = PENDING_SECTION_REFRESHES.pendingSections();
        if (!PENDING_SECTION_REFRESHES.hasPending()) {
            TAKEOVER_BRIDGE_TELEMETRY.recordSectionRefreshFlush(0L, before, before);
            return;
        }
        int maxSections = dirtySectionRefreshBudgetThisFrame(rendererBacklogSnapshot());
        long deadlineNanos = flushDeadlineNanos(maxDirtySectionFlushMicrosPerFrame());
        RendererFrameState frameState = LATEST_FRAME_STATE.get();
        int processedSections = 0;
        while (processedSections < maxSections) {
            PendingSectionRefresh<LevelChunk> refresh = PENDING_SECTION_REFRESHES.drainOne(frameState);
            if (refresh == null) {
                TAKEOVER_BRIDGE_TELEMETRY.recordSectionRefreshFlush(
                        System.nanoTime() - start,
                        before,
                        PENDING_SECTION_REFRESHES.pendingSections()
                );
                return;
            }
            flushPendingSectionRefresh(refresh);
            processedSections++;
            if (processedSections > 0 && System.nanoTime() >= deadlineNanos) {
                TAKEOVER_BRIDGE_TELEMETRY.recordSectionRefreshFlush(
                        System.nanoTime() - start,
                        before,
                        PENDING_SECTION_REFRESHES.pendingSections()
                );
                return;
            }
        }
        TAKEOVER_BRIDGE_TELEMETRY.recordSectionRefreshFlush(
                System.nanoTime() - start,
                before,
                PENDING_SECTION_REFRESHES.pendingSections()
        );
    }

    private static void flushPendingSectionRefresh(PendingSectionRefresh<LevelChunk> refresh) {
        invoke("renderDirtySectionRefresh", telemetry -> {
            var snapshot = CHUNK_SECTION_EXTRACTOR.extractSection(refresh.value(), refresh.sectionY());
            boolean blockMutation = (refresh.sourceFlags() & SceneUpdateBatch.SOURCE_BLOCK_MUTATION) != 0;
            if (snapshot.isPresent() && blockMutation) {
                telemetry.onBlockMutationSectionSnapshot(snapshot.get());
            } else if (snapshot.isPresent()) {
                telemetry.onRenderDirtySectionSnapshot(snapshot.get());
            } else if (blockMutation) {
                telemetry.onBlockMutationSectionRemoved(refresh.key());
            } else {
                telemetry.onRenderDirtySectionRemoved(refresh.key());
            }
        });
    }

    private static void enqueueNewlyVisibleChunkColumns(Set<ChunkKey> chunkKeys) {
        if (chunkKeys.isEmpty()) {
            return;
        }
        Minecraft minecraft = Minecraft.getInstance();
        ClientLevel level = minecraft == null ? null : minecraft.level;
        if (level == null) {
            for (ChunkKey chunkKey : chunkKeys) {
                RtForegroundAdmissionFlightRecorder.recordChunk(chunkKey, "visibleChunkRejected", "reason=noClientLevel");
            }
            return;
        }
        for (ChunkKey chunkKey : chunkKeys) {
            if (!level.hasChunk(chunkKey.x(), chunkKey.z())) {
                RtForegroundAdmissionFlightRecorder.recordChunk(chunkKey, "visibleChunkRejected", "reason=notResident");
                continue;
            }
            try {
                LevelChunk chunk = level.getChunk(chunkKey.x(), chunkKey.z());
                if (chunk != null) {
                    RtForegroundAdmissionFlightRecorder.recordChunk(chunkKey, "visibleChunkSource", "result=resident");
                    enqueueForegroundChunkReplacement(chunkKey, chunk, false);
                } else {
                    RtForegroundAdmissionFlightRecorder.recordChunk(chunkKey, "visibleChunkRejected", "reason=nullChunk");
                }
            } catch (RuntimeException | LinkageError throwable) {
                long count = hookErrors.incrementAndGet();
                if (count <= 4 || count % ERROR_LOG_INTERVAL == 0) {
                    MCVulkanRT.LOGGER.warn(
                            "observation hook failed: hook=enqueueNewlyVisibleChunkColumns, chunk=({}, {}), failures={}",
                            chunkKey.x(),
                            chunkKey.z(),
                            count,
                            throwable
                    );
                }
            }
        }
    }

    static Set<ChunkKey> newlyVisibleChunkColumns(
            Set<SectionKey> previousVisibleSectionKeys,
            Set<SectionKey> nextVisibleSectionKeys
    ) {
        Objects.requireNonNull(previousVisibleSectionKeys, "previousVisibleSectionKeys");
        Objects.requireNonNull(nextVisibleSectionKeys, "nextVisibleSectionKeys");
        Set<SectionKey> enteredVisibleSectionKeys = new HashSet<>(nextVisibleSectionKeys);
        enteredVisibleSectionKeys.removeAll(previousVisibleSectionKeys);
        return ChunkColumnAdmission.visibleColumns(enteredVisibleSectionKeys);
    }

    private static void enqueueForegroundChunkReplacement(
            ChunkKey chunkKey,
            LevelChunk chunk,
            boolean contentChanged
    ) {
        boolean alreadySnapshotted = SNAPSHOTTED_CHUNK_KEYS.get().contains(chunkKey);
        boolean sourceStillResident = hasResidentChunkSource(chunkKey);
        boolean residentPending = PENDING_RESIDENT_CHUNK_REPLACEMENTS.contains(chunkKey);
        boolean backgroundInvalidated = consumeBackgroundChunkInvalidation(chunkKey);
        boolean effectiveContentChanged = contentChanged || backgroundInvalidated;
        if (shouldPromoteResidentSnapshotToForeground(alreadySnapshotted, residentPending)) {
            PENDING_RESIDENT_CHUNK_REPLACEMENTS.discard(chunkKey);
            PENDING_CHUNK_REPLACEMENTS.enqueue(chunkKey, chunk);
            RtForegroundAdmissionFlightRecorder.recordChunk(
                    chunkKey, "foregroundChunkAdmission", "action=promoteResidentPending"
            );
            return;
        }
        if (!shouldEnqueueChunkSnapshot(
                alreadySnapshotted,
                sourceStillResident,
                PENDING_CHUNK_REPLACEMENTS.contains(chunkKey),
                residentPending,
                effectiveContentChanged
        )) {
            if (alreadySnapshotted && sourceStillResident) {
                foregroundSourceReuses.incrementAndGet();
            }
            RtForegroundAdmissionFlightRecorder.recordChunk(
                    chunkKey,
                    "foregroundChunkAdmission",
                    "action=reuseOrAlreadyPending, alreadySnapshotted=" + alreadySnapshotted
                            + ", sourceStillResident=" + sourceStillResident
                            + ", foregroundPending=" + PENDING_CHUNK_REPLACEMENTS.contains(chunkKey)
                            + ", residentPending=" + residentPending
                            + ", contentChanged=" + effectiveContentChanged
            );
            return;
        }
        PENDING_RESIDENT_CHUNK_REPLACEMENTS.discard(chunkKey);
        PENDING_CHUNK_REPLACEMENTS.enqueue(chunkKey, chunk);
        RtForegroundAdmissionFlightRecorder.recordChunk(
                chunkKey,
                "foregroundChunkAdmission",
                "action=enqueue, alreadySnapshotted=" + alreadySnapshotted
                        + ", sourceStillResident=" + sourceStillResident
                        + ", residentPending=" + residentPending
                        + ", contentChanged=" + effectiveContentChanged
        );
        if (effectiveContentChanged) {
            foregroundContentAdmissions.incrementAndGet();
        } else if (alreadySnapshotted) {
            foregroundReextractAfterEviction.incrementAndGet();
        } else {
            foregroundFirstAdmissions.incrementAndGet();
        }
    }

    static boolean shouldEnqueueChunkSnapshot(
            boolean alreadySnapshotted,
            boolean sourceStillResident,
            boolean foregroundPending,
            boolean residentPending,
            boolean contentChanged
    ) {
        return contentChanged || ((!alreadySnapshotted || !sourceStillResident)
                && !foregroundPending && !residentPending);
    }

    static boolean shouldEnqueueChunkSnapshot(
            boolean alreadySnapshotted,
            boolean foregroundPending,
            boolean residentPending,
            boolean contentChanged
    ) {
        return shouldEnqueueChunkSnapshot(
                alreadySnapshotted,
                true,
                foregroundPending,
                residentPending,
                contentChanged
        );
    }

    static boolean shouldPromoteResidentSnapshotToForeground(
            boolean alreadySnapshotted,
            boolean residentPending
    ) {
        return !alreadySnapshotted && residentPending;
    }

    private static void refreshResidentChunkWindow(RendererFrameState frameState) {
        if (frameState == null || !frameState.valid()) {
            return;
        }
        classifyDeferredChunkPackets(frameState);
        ChunkKey cameraChunk = new ChunkKey(
                blockToChunkCoord(frameState.cameraX()),
                blockToChunkCoord(frameState.cameraZ())
        );
        if (cameraChunk.equals(RESIDENT_WINDOW_CAMERA_CHUNK.get())) {
            return;
        }
        Minecraft minecraft = Minecraft.getInstance();
        ClientLevel level = minecraft == null ? null : minecraft.level;
        if (level == null) {
            return;
        }

        Set<ChunkKey> previousResidentChunkKeys = RESIDENT_CHUNK_KEYS.get();
        Set<ChunkKey> visibleChunkKeys = VISIBLE_CHUNK_KEYS.get();
        LinkedHashSet<ChunkKey> residentChunkKeys = new LinkedHashSet<>();
        int scannedLoadedChunks = 0;
        int residentOnlyChunks = 0;
        int newlyQueuedResidentChunks = 0;
        if (visibleChunkKeys.isEmpty()) {
            int radius = ChunkColumnAdmission.cameraBootstrapRadiusChunks();
            for (int chunkZ = cameraChunk.z() - radius; chunkZ <= cameraChunk.z() + radius; chunkZ++) {
                for (int chunkX = cameraChunk.x() - radius; chunkX <= cameraChunk.x() + radius; chunkX++) {
                if (!level.hasChunk(chunkX, chunkZ)) {
                    continue;
                }
                try {
                    ChunkKey chunkKey = new ChunkKey(chunkX, chunkZ);
                    residentChunkKeys.add(chunkKey);
                    scannedLoadedChunks++;
                    if (!visibleChunkKeys.contains(chunkKey)) {
                        residentOnlyChunks++;
                    }
                } catch (RuntimeException | LinkageError throwable) {
                    long count = hookErrors.incrementAndGet();
                    if (count <= 4 || count % ERROR_LOG_INTERVAL == 0) {
                        MCVulkanRT.LOGGER.warn(
                                "observation hook failed: hook=refreshResidentChunkWindow, chunk=({}, {}), failures={}",
                                chunkX,
                                chunkZ,
                                count,
                                throwable
                        );
                    }
                }
            }
            }
        }
        Set<ChunkKey> immutableResidentChunkKeys = Set.copyOf(residentChunkKeys);
        int enteredChunks = differenceSize(immutableResidentChunkKeys, previousResidentChunkKeys);
        int leftChunks = differenceSize(previousResidentChunkKeys, immutableResidentChunkKeys);
        RESIDENT_CHUNK_KEYS.set(immutableResidentChunkKeys);
        RESIDENT_WINDOW_CAMERA_CHUNK.set(cameraChunk);
        RESIDENT_WINDOW_SNAPSHOT.set(new ResidentWindowSnapshot(
                scannedLoadedChunks,
                visibleChunkKeys.size(),
                residentOnlyChunks,
                enteredChunks,
                leftChunks,
                newlyQueuedResidentChunks
        ));
        invoke("residentChunkPins", telemetry -> telemetry.onResidentChunkKeys(immutableResidentChunkKeys));
    }

    public static BridgeOwnershipSnapshot bridgeOwnershipSnapshot() {
        return new BridgeOwnershipSnapshot(
                VISIBLE_CHUNK_KEYS.get(),
                RESIDENT_CHUNK_KEYS.get(),
                SNAPSHOTTED_CHUNK_KEYS.get(),
                BACKGROUND_CHUNK_INVALIDATION_KEYS.get(),
                PENDING_CHUNK_REPLACEMENTS.snapshotKeys(),
                PENDING_RESIDENT_CHUNK_REPLACEMENTS.snapshotKeys(),
                PENDING_UNCLASSIFIED_CHUNK_REPLACEMENTS.snapshotKeys(),
                PENDING_SECTION_REFRESHES.snapshotKeys(),
                RESIDENT_WINDOW_SNAPSHOT.get(),
                backgroundPacketInvalidations.get(),
                backgroundDeferredInvalidations.get(),
                foregroundFirstAdmissions.get(),
                foregroundContentAdmissions.get(),
                foregroundReextractAfterEviction.get(),
                foregroundSourceReuses.get(),
                bootstrapPinClears.get(),
                lightRefreshesCoveredByPendingChunkSnapshots.get()
        );
    }

    private static int differenceSize(Set<ChunkKey> left, Set<ChunkKey> right) {
        int count = 0;
        for (ChunkKey key : left) {
            if (!right.contains(key)) {
                count++;
            }
        }
        return count;
    }

    private static void classifyDeferredChunkPackets(RendererFrameState frameState) {
        Set<ChunkKey> admittedKeys = ChunkColumnAdmission.foregroundColumnsAfterCameraAvailable(
                PENDING_UNCLASSIFIED_CHUNK_REPLACEMENTS.snapshotKeys(),
                VISIBLE_CHUNK_KEYS.get(),
                frameState
        );
        classifyDeferredChunkPackets(admittedKeys, admittedKeys, frameState);
    }

    private static void classifyDeferredChunkPackets(Set<ChunkKey> admittedKeys, RendererFrameState frameState) {
        classifyDeferredChunkPackets(admittedKeys, Set.of(), frameState);
    }

    private static void classifyDeferredChunkPackets(
            Set<ChunkKey> admittedKeys,
            Set<ChunkKey> bootstrapForegroundKeys,
            RendererFrameState frameState
    ) {
        while (PENDING_UNCLASSIFIED_CHUNK_REPLACEMENTS.hasPending()) {
            PendingChunk<LevelChunk> pending = PENDING_UNCLASSIFIED_CHUNK_REPLACEMENTS.drainOne(frameState);
            if (pending == null) {
                break;
            }
            if (admittedKeys.contains(pending.key()) && bootstrapForegroundKeys.contains(pending.key())) {
                enqueueForegroundChunkReplacement(pending.key(), pending.value(), true);
            } else {
                markBackgroundChunkInvalidation(pending.key(), true);
            }
        }
    }

    private static void prewarmLoadingTerrain(boolean loadingScreenActive) {
        if (!loadingScreenActive || !renderReplacementBootstrapPending()) {
            return;
        }
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null || minecraft.player == null || minecraft.level == null) {
            return;
        }
        ChunkKey playerChunk = new ChunkKey(
                blockToChunkCoord(minecraft.player.getX()),
                blockToChunkCoord(minecraft.player.getZ())
        );
        Set<ChunkKey> bootstrapForegroundKeys = ChunkColumnAdmission.bootstrapForegroundColumnsAround(
                PENDING_UNCLASSIFIED_CHUNK_REPLACEMENTS.snapshotKeys(),
                playerChunk
        );
        classifyDeferredChunkPackets(
                bootstrapForegroundKeys,
                bootstrapForegroundKeys,
                RendererFrameState.unavailable()
        );
        flushPendingChunkReplacements(true);
        flushPendingSectionRefreshes();
    }

    private static void removeResidentChunkKey(ChunkKey chunkKey) {
        while (true) {
            Set<ChunkKey> previous = RESIDENT_CHUNK_KEYS.get();
            if (!previous.contains(chunkKey)) {
                return;
            }
            LinkedHashSet<ChunkKey> next = new LinkedHashSet<>(previous);
            next.remove(chunkKey);
            Set<ChunkKey> immutableNext = Set.copyOf(next);
            if (RESIDENT_CHUNK_KEYS.compareAndSet(previous, immutableNext)) {
                invoke("residentChunkPins", telemetry -> telemetry.onResidentChunkKeys(immutableNext));
                return;
            }
        }
    }

    private static void addSnapshottedChunkKey(ChunkKey chunkKey) {
        updateChunkKeySet(SNAPSHOTTED_CHUNK_KEYS, chunkKey, true);
    }

    private static void removeSnapshottedChunkKey(ChunkKey chunkKey) {
        updateChunkKeySet(SNAPSHOTTED_CHUNK_KEYS, chunkKey, false);
    }

    private static void markBackgroundChunkInvalidation(ChunkKey chunkKey, boolean deferred) {
        Objects.requireNonNull(chunkKey, "chunkKey");
        updateChunkKeySet(BACKGROUND_CHUNK_INVALIDATION_KEYS, chunkKey, true);
        if (deferred) {
            backgroundDeferredInvalidations.incrementAndGet();
        } else {
            backgroundPacketInvalidations.incrementAndGet();
        }
    }

    private static boolean consumeBackgroundChunkInvalidation(ChunkKey chunkKey) {
        Objects.requireNonNull(chunkKey, "chunkKey");
        while (true) {
            Set<ChunkKey> previous = BACKGROUND_CHUNK_INVALIDATION_KEYS.get();
            if (!previous.contains(chunkKey)) {
                return false;
            }
            LinkedHashSet<ChunkKey> next = new LinkedHashSet<>(previous);
            next.remove(chunkKey);
            if (BACKGROUND_CHUNK_INVALIDATION_KEYS.compareAndSet(previous, Set.copyOf(next))) {
                return true;
            }
        }
    }

    private static void removeBackgroundChunkInvalidation(ChunkKey chunkKey) {
        updateChunkKeySet(BACKGROUND_CHUNK_INVALIDATION_KEYS, chunkKey, false);
    }

    private static boolean hasResidentChunkSource(ChunkKey chunkKey) {
        try {
            return MCVulkanRT.renderer().telemetry().hasResidentChunkSource(chunkKey);
        } catch (RuntimeException | LinkageError throwable) {
            long count = hookErrors.incrementAndGet();
            if (count <= 4 || count % ERROR_LOG_INTERVAL == 0) {
                MCVulkanRT.LOGGER.warn(
                        "observation hook failed: hook=hasResidentChunkSource, chunk=({}, {}), failures={}",
                        chunkKey.x(),
                        chunkKey.z(),
                        count,
                        throwable
                );
            }
            return false;
        }
    }

    private static void clearBootstrapResidentChunkPins() {
        Set<ChunkKey> previous = RESIDENT_CHUNK_KEYS.getAndSet(Set.of());
        if (!previous.isEmpty()) {
            bootstrapPinClears.incrementAndGet();
            invoke("residentChunkPins", telemetry -> telemetry.onResidentChunkKeys(Set.of()));
        }
    }

    private static void updateChunkKeySet(
            AtomicReference<Set<ChunkKey>> target,
            ChunkKey chunkKey,
            boolean present
    ) {
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(chunkKey, "chunkKey");
        while (true) {
            Set<ChunkKey> previous = target.get();
            if (previous.contains(chunkKey) == present) {
                return;
            }
            LinkedHashSet<ChunkKey> next = new LinkedHashSet<>(previous);
            if (present) {
                next.add(chunkKey);
            } else {
                next.remove(chunkKey);
            }
            if (target.compareAndSet(previous, Set.copyOf(next))) {
                return;
            }
        }
    }

    private static int maxChunkSnapshotsPerFrame() {
        return positiveIntProperty(MAX_CHUNK_SNAPSHOTS_PER_FRAME_PROPERTY, DEFAULT_MAX_CHUNK_SNAPSHOTS_PER_FRAME);
    }

    private static long maxChunkFlushMicrosPerFrame() {
        return positiveLongProperty(
                MAX_CHUNK_FLUSH_MICROS_PER_FRAME_PROPERTY,
                DEFAULT_MAX_CHUNK_FLUSH_MICROS_PER_FRAME
        );
    }

    private static long maxDirtySectionFlushMicrosPerFrame() {
        return positiveLongProperty(
                MAX_DIRTY_SECTION_FLUSH_MICROS_PER_FRAME_PROPERTY,
                DEFAULT_MAX_DIRTY_SECTION_FLUSH_MICROS_PER_FRAME
        );
    }

    private static long flushDeadlineNanos(long budgetMicros) {
        long now = System.nanoTime();
        long budgetNanos = Math.multiplyExact(Math.min(budgetMicros, Long.MAX_VALUE / 1_000L), 1_000L);
        long deadline = now + budgetNanos;
        return deadline < now ? Long.MAX_VALUE : deadline;
    }

    static int chunkSnapshotBudgetThisFrame(RendererUpdateLoop.BacklogSnapshot backlog) {
        return chunkSnapshotBudgetThisFrame(backlog, false);
    }

    static int chunkSnapshotBudgetThisFrame(
            RendererUpdateLoop.BacklogSnapshot backlog,
            boolean loadingScreenActive
    ) {
        RendererUpdateLoop.BacklogSnapshot effectiveBacklog =
                backlog == null ? RendererUpdateLoop.BacklogSnapshot.empty() : backlog;
        int maxChunks = loadingScreenActive
                ? Math.max(DEFAULT_LOADING_MAX_CHUNK_SNAPSHOTS_PER_FRAME, maxChunkSnapshotsPerFrame())
                : maxChunkSnapshotsPerFrame();
        if (loadingScreenActive) {
            return maxChunks;
        }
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

    private static boolean levelLoadingScreenActive() {
        Minecraft minecraft = Minecraft.getInstance();
        return minecraft != null && minecraft.gui.screen() instanceof LevelLoadingScreen;
    }

    private static boolean renderReplacementBootstrapPending() {
        try {
            return !MCVulkanRT.renderer().hasCommittedRenderReplacementFrame();
        } catch (RuntimeException | LinkageError throwable) {
            long count = hookErrors.incrementAndGet();
            if (count <= 4 || count % ERROR_LOG_INTERVAL == 0) {
                MCVulkanRT.LOGGER.warn(
                        "observation hook failed: hook=renderReplacementBootstrapPending, failures={}",
                        count,
                        throwable
                );
            }
            return false;
        }
    }

    private static Set<SectionKey> bootstrapForegroundSectionKeys() {
        try {
            return MCVulkanRT.renderer().bootstrapForegroundSectionKeys();
        } catch (RuntimeException | LinkageError throwable) {
            long count = hookErrors.incrementAndGet();
            if (count <= 4 || count % ERROR_LOG_INTERVAL == 0) {
                MCVulkanRT.LOGGER.warn(
                        "observation hook failed: hook=bootstrapForegroundSectionKeys, failures={}",
                        count,
                        throwable
                );
            }
            return Set.of();
        }
    }

    static int foregroundChunkSnapshotBudget(
            int boundedFrameBudget,
            boolean bootstrapIngestionActive,
            Set<SectionKey> frozenForegroundSectionKeys
    ) {
        if (boundedFrameBudget <= 0) {
            throw new IllegalArgumentException("boundedFrameBudget must be positive");
        }
        Objects.requireNonNull(frozenForegroundSectionKeys, "frozenForegroundSectionKeys");
        if (!bootstrapIngestionActive || frozenForegroundSectionKeys.isEmpty()) {
            return boundedFrameBudget;
        }
        /*
         * A frozen first front is one finite transaction. Splitting adjacent
         * columns at the generic streaming quota publishes an incomplete
         * neighborhood, then immediately supersedes the first CPU generation
         * when the remainder arrives. Admit every owning column together; later
         * visible growth is excluded because it is not part of the frozen set.
         */
        return Math.max(
                boundedFrameBudget,
                ChunkColumnAdmission.visibleColumns(frozenForegroundSectionKeys).size()
        );
    }

    /**
     * High-throughput terrain extraction is permitted only before a complete RT
     * front has committed. Vanilla may keep LevelLoadingScreen visible after that
     * point, but it must not reactivate bootstrap work on Minecraft's render thread.
     */
    static boolean bootstrapIngestionActive(boolean completeRtFrontCommitted) {
        return !completeRtFrontCommitted;
    }

    static boolean shouldPumpLoadingBootstrap(boolean loadingScreenActive, boolean bootstrapPending) {
        return loadingScreenActive && bootstrapPending;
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
                    enqueueSectionRefresh(
                            level,
                            sectionX + dx,
                            sectionY + dy,
                            sectionZ + dz,
                            SceneUpdateBatch.sourceFlagsForRenderDirty()
                    );
                }
            }
        }
    }

    private static void enqueueBlockDirtyRefreshes(ClientLevel level, BlockPos pos) {
        if (level == null || pos == null) {
            return;
        }
        for (SectionKey key : dirtySectionKeysForBlockMutation(pos)) {
            enqueueSectionRefresh(
                    level,
                    key.x(),
                    key.y(),
                    key.z(),
                    SceneUpdateBatch.sourceFlagsForBlockMutation()
            );
        }
    }

    static List<SectionKey> dirtySectionKeysForBlockMutation(BlockPos pos) {
        Objects.requireNonNull(pos, "pos");
        LinkedHashSet<SectionKey> keys = new LinkedHashSet<>(8);
        /*
         * Match LevelExtractor.setBlockDirty: vanilla dirties the block-space
         * 3x3x3 neighborhood and converts each coordinate to a section. Most
         * edits therefore refresh one section; only edits on section boundaries
         * fan out to the physically affected adjacent sections. The previous RT
         * 3x3x3-section flood made a single dig enqueue 27 refreshes, delaying the
         * very light/material updates it was trying to preserve.
         */
        for (long z = (long) pos.getZ() - 1L; z <= (long) pos.getZ() + 1L; z++) {
            for (long x = (long) pos.getX() - 1L; x <= (long) pos.getX() + 1L; x++) {
                for (long y = (long) pos.getY() - 1L; y <= (long) pos.getY() + 1L; y++) {
                    keys.add(new SectionKey(
                            blockToSectionCoord(x),
                            blockToSectionCoord(y),
                            blockToSectionCoord(z)
                    ));
                }
            }
        }
        return List.copyOf(keys);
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

    private static long positiveLongProperty(String name, long defaultValue) {
        String value = System.getProperty(name);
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

    public record ResidentWindowSnapshot(
            int scannedLoadedChunks,
            int visibleChunks,
            int residentOnlyChunks,
            int enteredChunks,
            int leftChunks,
            int newlyQueuedResidentChunks
    ) {
        public ResidentWindowSnapshot {
            if (scannedLoadedChunks < 0 || visibleChunks < 0 || residentOnlyChunks < 0
                    || enteredChunks < 0 || leftChunks < 0 || newlyQueuedResidentChunks < 0) {
                throw new IllegalArgumentException("resident window counts must not be negative");
            }
        }

        static ResidentWindowSnapshot empty() {
            return new ResidentWindowSnapshot(0, 0, 0, 0, 0, 0);
        }
    }

    public record BridgeOwnershipSnapshot(
            Set<ChunkKey> visibleChunkKeys,
            Set<ChunkKey> residentChunkKeys,
            Set<ChunkKey> snapshottedChunkKeys,
            Set<ChunkKey> backgroundInvalidationKeys,
            Set<ChunkKey> pendingForegroundChunkKeys,
            Set<ChunkKey> pendingResidentChunkKeys,
            Set<ChunkKey> pendingUnclassifiedChunkKeys,
            Set<SectionKey> pendingSectionRefreshKeys,
            ResidentWindowSnapshot residentWindow,
            long backgroundPacketInvalidations,
            long backgroundDeferredInvalidations,
            long foregroundFirstAdmissions,
            long foregroundContentAdmissions,
            long foregroundReextractAfterEviction,
            long foregroundSourceReuses,
            long bootstrapPinClears,
            long lightRefreshesCoveredByPendingChunkSnapshots
    ) {
        public BridgeOwnershipSnapshot {
            visibleChunkKeys = Set.copyOf(visibleChunkKeys);
            residentChunkKeys = Set.copyOf(residentChunkKeys);
            snapshottedChunkKeys = Set.copyOf(snapshottedChunkKeys);
            backgroundInvalidationKeys = Set.copyOf(backgroundInvalidationKeys);
            pendingForegroundChunkKeys = Set.copyOf(pendingForegroundChunkKeys);
            pendingResidentChunkKeys = Set.copyOf(pendingResidentChunkKeys);
            pendingUnclassifiedChunkKeys = Set.copyOf(pendingUnclassifiedChunkKeys);
            pendingSectionRefreshKeys = Set.copyOf(pendingSectionRefreshKeys);
            residentWindow = Objects.requireNonNull(residentWindow, "residentWindow");
            if (backgroundPacketInvalidations < 0L || backgroundDeferredInvalidations < 0L
                    || foregroundFirstAdmissions < 0L || foregroundContentAdmissions < 0L
                    || foregroundReextractAfterEviction < 0L || foregroundSourceReuses < 0L
                    || bootstrapPinClears < 0L || lightRefreshesCoveredByPendingChunkSnapshots < 0L) {
                throw new IllegalArgumentException("bridge ownership counters must not be negative");
            }
        }

        public String asLogFragment() {
            return "bridgeOwnership{visibleChunks=" + visibleChunkKeys.size()
                    + ", residentChunks=" + residentChunkKeys.size()
                    + ", residentOnlyChunks=" + differenceSize(residentChunkKeys, visibleChunkKeys)
                    + ", snapshottedChunks=" + snapshottedChunkKeys.size()
                    + ", backgroundInvalidationKeys=" + backgroundInvalidationKeys.size()
                    + ", pendingForegroundChunks=" + pendingForegroundChunkKeys.size()
                    + ", pendingResidentChunks=" + pendingResidentChunkKeys.size()
                    + ", pendingUnclassifiedChunks=" + pendingUnclassifiedChunkKeys.size()
                    + ", pendingSectionRefreshes=" + pendingSectionRefreshKeys.size()
                    + ", lastScan=loaded:" + residentWindow.scannedLoadedChunks()
                    + ",visible:" + residentWindow.visibleChunks()
                    + ",residentOnly:" + residentWindow.residentOnlyChunks()
                    + ",entered:" + residentWindow.enteredChunks()
                    + ",left:" + residentWindow.leftChunks()
                    + ",queuedResident:" + residentWindow.newlyQueuedResidentChunks()
                    + ", admissions=backgroundPacket:" + backgroundPacketInvalidations
                    + ",backgroundDeferred:" + backgroundDeferredInvalidations
                    + ",foregroundFirst:" + foregroundFirstAdmissions
                    + ",foregroundContent:" + foregroundContentAdmissions
                    + ",foregroundAfterEviction:" + foregroundReextractAfterEviction
                    + ",foregroundReuse:" + foregroundSourceReuses
                    + ",bootstrapPinClears:" + bootstrapPinClears
                    + ",lightRefreshesCoveredByChunk:" + lightRefreshesCoveredByPendingChunkSnapshots
                    + "}";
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

        synchronized PendingChunk<T> drainOne(RendererFrameState frameState) {
            List<PendingChunk<T>> selected = drain(1, frameState);
            return selected.isEmpty() ? null : selected.get(0);
        }

        synchronized int pendingChunks() {
            return pendingChunks.size();
        }

        synchronized Set<ChunkKey> snapshotKeys() {
            return Set.copyOf(pendingChunks.keySet());
        }

        synchronized boolean hasPending() {
            return !pendingChunks.isEmpty();
        }

        synchronized boolean contains(ChunkKey key) {
            return key != null && pendingChunks.containsKey(key);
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

        synchronized void enqueue(SectionKey key, T value, int sectionY, int sourceFlags) {
            if (key == null || value == null) {
                throw new IllegalArgumentException("pending section refresh requires key and value");
            }
            if ((sourceFlags & (SceneUpdateBatch.SOURCE_RENDER_DIRTY | SceneUpdateBatch.SOURCE_BLOCK_MUTATION)) == 0) {
                throw new IllegalArgumentException("pending section refresh requires a supported dirty source");
            }
            PendingSectionRefresh<T> previous = pendingSections.get(key);
            long sequence = previous == null ? nextPendingSequence() : previous.sequence();
            int mergedSourceFlags = sourceFlags | (previous == null ? 0 : previous.sourceFlags());
            pendingSections.put(
                    key,
                    new PendingSectionRefresh<>(key, value, sectionY, mergedSourceFlags, sequence)
            );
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

        synchronized PendingSectionRefresh<T> drainOne(RendererFrameState frameState) {
            List<PendingSectionRefresh<T>> selected = drain(1, frameState);
            return selected.isEmpty() ? null : selected.get(0);
        }

        synchronized int pendingSections() {
            return pendingSections.size();
        }

        synchronized Set<SectionKey> snapshotKeys() {
            return Set.copyOf(pendingSections.keySet());
        }

        synchronized boolean hasPending() {
            return !pendingSections.isEmpty();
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
                        pending.sourceFlags(),
                        sequence++
                ));
            }
            nextPendingSequence = sequence;
        }
    }

    record PendingSectionRefresh<T>(SectionKey key, T value, int sectionY, int sourceFlags, long sequence) {
        PendingSectionRefresh {
            if (key == null || value == null) {
                throw new IllegalArgumentException("pending section refresh requires key and value");
            }
            if (sectionY != key.y()) {
                throw new IllegalArgumentException("pending section refresh sectionY must match key");
            }
            if ((sourceFlags & (SceneUpdateBatch.SOURCE_RENDER_DIRTY | SceneUpdateBatch.SOURCE_BLOCK_MUTATION)) == 0) {
                throw new IllegalArgumentException("pending section refresh requires a supported dirty source");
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

    private static int blockToSectionCoord(long blockCoord) {
        long sectionCoord = Math.floorDiv(blockCoord, (long) SectionVoxelSnapshot.SECTION_SIZE);
        if (sectionCoord <= Integer.MIN_VALUE) {
            return Integer.MIN_VALUE;
        }
        if (sectionCoord >= Integer.MAX_VALUE) {
            return Integer.MAX_VALUE;
        }
        return (int) sectionCoord;
    }
}
