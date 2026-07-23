package top.ceroxe.mcvulkanrt.renderer;

import top.ceroxe.mcvulkanrt.MCVulkanRT;
import top.ceroxe.mcvulkanrt.diagnostics.VulkanRtCapabilityProbe;
import top.ceroxe.mcvulkanrt.renderer.scene.SceneDatabase;
import top.ceroxe.mcvulkanrt.renderer.scene.ChunkKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionGeometryCache;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
import top.ceroxe.mcvulkanrt.renderer.scene.PackedSectionMembership;
import top.ceroxe.mcvulkanrt.renderer.scene.RendererWorldPublication;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionMaterialCache;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionMeshCache;
import top.ceroxe.mcvulkanrt.renderer.rt.runtime.GuardedRtCore;
import top.ceroxe.mcvulkanrt.renderer.rt.runtime.RtCore;
import top.ceroxe.mcvulkanrt.renderer.rt.RtSceneReadiness;
import top.ceroxe.mcvulkanrt.renderer.presentation.RtPresentationBridge;
import top.ceroxe.mcvulkanrt.renderer.presentation.RtScenePresentationGate;
import top.ceroxe.mcvulkanrt.renderer.presentation.RtVisualOutputGate;
import top.ceroxe.mcvulkanrt.renderer.diagnostics.ProductionRtDiagnostics;
import top.ceroxe.mcvulkanrt.renderer.orchestration.takeover.RtForegroundSectionEpoch;
import top.ceroxe.mcvulkanrt.renderer.orchestration.takeover.RtSuccessorWorkLedger;
import top.ceroxe.mcvulkanrt.renderer.orchestration.takeover.RtTakeoverFlightRecorder;
import top.ceroxe.mcvulkanrt.renderer.orchestration.takeover.RtTakeoverTelemetry;
import top.ceroxe.mcvulkanrt.renderer.orchestration.telemetry.RtFrameEndTelemetry;
import top.ceroxe.mcvulkanrt.renderer.orchestration.takeover.RtTakeoverControlState;
import top.ceroxe.mcvulkanrt.renderer.orchestration.takeover.RtTakeoverBridgeTelemetry;
import top.ceroxe.mcvulkanrt.renderer.orchestration.takeover.RtVisualStabilityTracker;
import top.ceroxe.mcvulkanrt.renderer.orchestration.transaction.RendererFrameTransactionExecutor;
import top.ceroxe.mcvulkanrt.renderer.orchestration.transaction.RendererFrameEndCoordinator;
import top.ceroxe.mcvulkanrt.renderer.orchestration.transaction.RendererBootstrapCoordinator;
import com.mojang.blaze3d.pipeline.RenderTarget;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 管理 renderer 生命周期，但当前阶段不触碰 Minecraft render state。
 *
 * <p>未来 Vulkan RT backend 会持有 native handle、command queue、acceleration
 * structure 和 frame resource。这些资源从第一天起就必须有明确所有权，所以骨架阶段
 * 也使用显式状态机，而不是靠一堆 boolean 标记拼凑生命周期。</p>
 */
public final class RendererCore implements AutoCloseable, RendererDiagnosticsPort {
    public static final String RENDER_REPLACEMENT_ENABLED_PROPERTY = "mcvulkanrt.renderReplacement.enabled";
    public static final String RENDER_REPLACEMENT_FAIL_CLOSED_PROPERTY =
            "mcvulkanrt.renderReplacement.failClosed.enabled";

    private final AtomicReference<RendererState> state = new AtomicReference<>(RendererState.NEW);
    private final SceneDatabase sceneDatabase = new SceneDatabase();
    private final RendererSceneIngress sceneIngress = new RendererSceneIngress(sceneDatabase);
    private final RendererTelemetry telemetry = new RendererTelemetry(sceneDatabase);
    private final SectionMaterialCache sectionMaterialCache = new SectionMaterialCache();
    private final SectionGeometryCache sectionGeometryCache = SectionGeometryCache.transientProductionStaging();
    private final SectionMeshCache sectionMeshCache = new SectionMeshCache();
    private final RendererRtDiagnostics rtDiagnostics = ProductionRtDiagnostics.create();
    private final RtCore rtCore = GuardedRtCore.production(rtDiagnostics);
    private final RendererCapabilityLifecycle capabilityLifecycle =
            new RendererCapabilityLifecycle(state, rtCore);
    private final RtPresentationBridge presentationBridge = new RtPresentationBridge();
    private final RtTakeoverControlState takeoverControl = RendererPresentationPolicy.createTakeoverControlState();
    /* Facade references preserve lifecycle readability; takeover owns mutable handoff state. */
    private final RtTakeoverTelemetry takeoverTelemetry = takeoverControl.telemetry();
    private final RtTakeoverFlightRecorder takeoverFlightRecorder = takeoverControl.flightRecorder();
    private final RtFrameEndTelemetry frameEndTelemetry = RendererRuntimeDiagnostics.createFrameEndTelemetry();
    private final RtForegroundSectionEpoch foregroundSectionEpoch = takeoverControl.foregroundEpoch();
    private final RendererPublicationState publicationState = new RendererPublicationState();
    private final RendererSceneAuthority sceneAuthority = new RendererSceneAuthority(sceneDatabase);
    /*
     * A raster visibility observation is one transaction. Publishing its two
     * sets independently lets a resident-window replay combine different MC
     * frames, which violates the drawable-is-visible ownership contract.
     */
    private final RtVisualStabilityTracker presentationStability = takeoverControl.postVanillaStability();
    private final RtVisualStabilityTracker renderReplacementStability = takeoverControl.replacementStability();
    private final RendererPresentationOwnership presentationOwnership = new RendererPresentationOwnership();
    private final RendererUpdateLoop updateLoop = new RendererUpdateLoop(
            sceneDatabase,
            sectionMaterialCache,
            sectionGeometryCache,
            sectionMeshCache
    );
    private final RendererFrameTransactionExecutor frameTransactionExecutor =
            new RendererFrameTransactionExecutor(rtCore, takeoverTelemetry, this::captureRendererChainIdentity);
    private final RendererForegroundCoordinator foregroundCoordinator = new RendererForegroundCoordinator(
            sceneDatabase,
            sceneIngress,
            publicationState,
            sceneAuthority,
            updateLoop,
            sectionMeshCache,
            rtCore,
            foregroundSectionEpoch,
            takeoverTelemetry,
            frameTransactionExecutor,
            presentationOwnership::hasCommittedFrame
    );
    private final RendererPresentationController presentationController = new RendererPresentationController(
            rtCore,
            presentationOwnership,
            presentationBridge,
            updateLoop,
            foregroundCoordinator,
            takeoverTelemetry,
            takeoverFlightRecorder,
            presentationStability,
            renderReplacementStability
    );
    private final RendererRuntimeDiagnostics runtimeDiagnostics = new RendererRuntimeDiagnostics(
            state,
            sceneDatabase,
            telemetry,
            sectionGeometryCache,
            sectionMeshCache,
            updateLoop,
            rtCore,
            presentationBridge,
            presentationController,
            foregroundCoordinator,
            takeoverTelemetry,
            frameEndTelemetry,
            frameTransactionExecutor,
            capabilityLifecycle
    );
    private final RendererFrameEndPolicy frameEndPolicy = new RendererFrameEndPolicy(
            capabilityLifecycle,
            updateLoop,
            presentationOwnership,
            foregroundCoordinator,
            runtimeDiagnostics,
            rtCore
    );
    private final RendererBootstrapPolicy bootstrapPolicy = new RendererBootstrapPolicy(
            updateLoop,
            presentationOwnership,
            foregroundCoordinator,
            takeoverTelemetry,
            rtCore
    );
    private final RendererFrameEndCoordinator frameEndCoordinator = new RendererFrameEndCoordinator(
            telemetry,
            frameEndTelemetry,
            frameTransactionExecutor,
            rtCore,
            frameEndPolicy
    );
    private final RendererBootstrapCoordinator bootstrapCoordinator = new RendererBootstrapCoordinator(
            updateLoop,
            sectionMeshCache,
            frameTransactionExecutor,
            bootstrapPolicy
    );
    private final RendererObservationController observationController = new RendererObservationController(
            sceneDatabase,
            updateLoop,
            foregroundCoordinator,
            presentationController,
            runtimeDiagnostics,
            takeoverControl,
            takeoverTelemetry,
            rtCore,
            frameEndCoordinator,
            bootstrapCoordinator
    );
    private final RendererWorldPublicationIngress worldPublicationIngress =
            new RendererWorldPublicationIngress(sceneIngress, observationController);

    public RendererCore() {
    }

    /**
     * Captures only cross-owner scalar identities at the unique native admission boundary. Scene
     * payloads and section-level revisions remain in RendererFrameUpdate/SectionRevisionSnapshot.
     */
    private RendererChainIdentity captureRendererChainIdentity(
            long traceId,
            RendererFrameSubmission.Source source,
            long frameSequence
    ) {
        RendererViewState authority = foregroundCoordinator.latestRendererView();
        RtCore.ScenePublicationState publication = rtCore.scenePublicationState();
        return new RendererChainIdentity(
                traceId,
                source,
                frameSequence,
                authority.revision(),
                rtCore.nativeTerrainOwnershipGeneration(),
                foregroundCoordinator.successorGeneration(),
                publication.publicationGeneration(),
                publication.descriptorGeneration(),
                publication.worldTlasRevision(),
                publication.materialRevision()
        );
    }

    /**
     * Resolves whether a foreground ticket can safely reuse renderer-owned
     * state without another Minecraft voxel extraction.  Source snapshots are
     * transient CPU staging data; a complete published mesh set is a separate
     * persistent renderer-output lane.  The lanes are deliberately not
     * merged per section: mixing two partial generations would allow a stale
     * section to masquerade as a complete foreground ticket.
     */
    public ForegroundReuseCoverage foregroundReuseCoverage(Set<SectionKey> requestedSectionKeys) {
        return switch (foregroundCoordinator.foregroundReuseCoverage(requestedSectionKeys)) {
            case NONE -> ForegroundReuseCoverage.NONE;
            case RESIDENT_SOURCE -> ForegroundReuseCoverage.RESIDENT_SOURCE;
            case RETAINED_RENDERER_OUTPUT -> ForegroundReuseCoverage.RETAINED_RENDERER_OUTPUT;
        };
    }

    /**
     * Returns only sections missing both immutable CPU source and a completed
     * renderer topology fact. Resolved empty/air sections count as completed:
     * they intentionally have no renderable mesh but must not be re-extracted.
     */
    public Set<SectionKey> missingReusableForegroundSections(Set<SectionKey> requestedSectionKeys) {
        return foregroundCoordinator.missingReusableForegroundSections(requestedSectionKeys);
    }

    /** Exposes one coherent successor ledger without exposing the mutable epoch owner. */
    public RtSuccessorWorkLedger successorWorkLedger() {
        return foregroundCoordinator.successorWorkLedger();
    }

    static Set<SectionKey> missingAfterResolvedOutput(
            Set<SectionKey> missingSources,
            Set<SectionKey> resolvedOutput
    ) {
        Objects.requireNonNull(missingSources, "missingSources");
        Objects.requireNonNull(resolvedOutput, "resolvedOutput");
        HashSet<SectionKey> missingBoth = null;
        for (SectionKey key : missingSources) {
            if (resolvedOutput.contains(key)) {
                continue;
            }
            if (missingBoth == null) {
                missingBoth = new HashSet<>();
            }
            missingBoth.add(key);
        }
        return missingBoth == null ? Set.of() : Set.copyOf(missingBoth);
    }

    public enum ForegroundReuseCoverage {
        NONE,
        RESIDENT_SOURCE,
        RETAINED_RENDERER_OUTPUT;

        public boolean reusable() {
            return this != NONE;
        }
    }
    public void bootstrap() {
        if (!state.compareAndSet(RendererState.NEW, RendererState.DISCOVERY)) {
            throw new IllegalStateException("Renderer bootstrap called in state " + state.get());
        }
    }

    public void markClientEntrypointReady() {
        state.compareAndSet(RendererState.DISCOVERY, RendererState.READY_FOR_AUDIT);
        /*
         * Minecraft invokes Fabric's client entrypoint before VulkanBackend has
         * created RenderSystem.DEVICE. Starting the probe here used to open a
         * second RT device or permanently fail the borrowed-device path before
         * its owner existed. The first frame-end is the earliest lifecycle
         * point where MC's device, VMA and graphics queue are all live.
         */
        MCVulkanRT.LOGGER.info("Vulkan RT capability probe deferred until Minecraft device ownership is live");
    }

    public RendererState state() {
        return state.get();
    }

    public RendererTelemetry telemetry() {
        return telemetry;
    }

    public RendererUpdateLoop updateLoop() {
        return updateLoop;
    }

    public RendererUpdateLoop.BacklogSnapshot rendererBacklogSnapshot() {
        return updateLoop.backlogSnapshot();
    }

    /**
     * Read-only source ownership queries for host scheduling. Mutable terrain
     * ingress is intentionally not exposed: host facts must cross the single
     * {@link RendererWorldPublication} boundary instead.
     */
    public boolean hasResidentChunkSource(ChunkKey chunkKey) {
        return sceneIngress.hasResidentChunkSource(chunkKey);
    }

    public boolean hasResidentSectionSources(Set<SectionKey> sectionKeys) {
        return sceneIngress.hasResidentSectionSources(sectionKeys);
    }

    public Set<SectionKey> missingResidentSectionSources(Set<SectionKey> sectionKeys) {
        return sceneIngress.missingResidentSectionSources(sectionKeys);
    }

    /**
     * Captures cross-owner diagnostic facts without exposing the mutable owner
     * objects themselves. This method intentionally does not refresh, poll or
     * submit anything; callers can use it safely from diagnostic-only paths.
     */
    @Override
    public RendererDiagnosticSnapshot diagnosticsSnapshot() {
        return runtimeDiagnostics.diagnosticsSnapshot();
    }

    /**
     * Returns the render-boundary camera sequence used by the RT frame itself.
     * Smoke capture must not compare a native shared frame against the legacy
     * OpenGL bridge's sequence because Vulkan direct presentation bypasses that
     * bridge entirely.
     */
    public RendererFrameState latestFrameState() {
        return updateLoop.latestFrameState();
    }

    @Override
    public top.ceroxe.mcvulkanrt.renderer.rt.pipeline.RtFrameSnapshot latestRtFrameSnapshot() {
        return runtimeDiagnostics.latestRtFrameSnapshot();
    }

    @Override
    public RtCore.SectionGenerationState sectionDebugState(SectionKey key) {
        return runtimeDiagnostics.sectionDebugState(key);
    }

    @Override
    public RtCore.DynamicEntityGenerationState entityDebugState(long entityId) {
        return runtimeDiagnostics.entityDebugState(entityId);
    }

    @Override
    public RtCore.ScenePublicationState publicationDebugState() {
        return runtimeDiagnostics.publicationDebugState();
    }

    @Override
    public RendererCausalityTrace causalityTrace(long traceId) {
        return runtimeDiagnostics.causalityTrace(traceId);
    }

    public SectionMaterialCache sectionMaterialCache() {
        return sectionMaterialCache;
    }

    public SectionGeometryCache sectionGeometryCache() {
        return sectionGeometryCache;
    }

    public SectionMeshCache sectionMeshCache() {
        return sectionMeshCache;
    }

    public RtCore rtCore() {
        return rtCore;
    }

    public RtPresentationBridge presentationBridge() {
        return presentationBridge;
    }

    public top.ceroxe.mcvulkanrt.renderer.orchestration.telemetry.FrameEndTimingSnapshot frameEndTimingSnapshot() {
        return frameEndTelemetry.timing().snapshot();
    }

    public RtTakeoverTelemetry.Snapshot takeoverTelemetrySnapshot() {
        return takeoverTelemetry.snapshot();
    }

    /** Immutable authoritative section transaction currently required for the first RT front. */
    public Set<SectionKey> bootstrapForegroundSectionKeys() {
        return foregroundCoordinator.bootstrapForegroundSectionKeys();
    }

    RendererViewState latestRendererViewForTest() {
        return foregroundCoordinator.latestRendererView();
    }

    /**
     * Renderer-owned source ticket for the current native generation plus its
     * bounded preparation lookahead. Presentation ownership remains confined
     * to the immutable successor returned by the epoch's native-build path.
     */
    public Set<SectionKey> rtSourcePreparationSectionKeys() {
        return foregroundCoordinator.sourcePreparationSectionKeys();
    }

    public long renderReplacementFrames() {
        return presentationController.acceptedFrames();
    }

    public long failClosedRenderReplacementFrames() {
        return presentationController.failClosedFrames();
    }

    public long heldRenderReplacementFrames() {
        return presentationController.heldFrames();
    }

    public long vanillaFallbackRenderReplacementFrames() {
        return presentationController.vanillaFallbackFrames();
    }

    public long renderReplacementSceneSkips() {
        return presentationController.sceneSkips();
    }

    public boolean hasCommittedRenderReplacementFrame() {
        return presentationController.hasCommittedFrame();
    }

    public void onObservedWorldChanged() {
        worldPublicationIngress.reset();
        observationController.onWorldChanged();
    }

    /** Applies one complete, versioned host-world publication. */
    public void onWorldPublication(RendererWorldPublication publication) {
        worldPublicationIngress.accept(publication);
    }

    public void onObservedFrameStart(boolean tick) {
        observationController.onFrameStart(tick);
    }

    /**
     * Receives bridge-owned evidence at a render boundary. The bridge retains
     * its mutable queues and counters; this core only retains immutable facts
     * for correlated telemetry and post-mortem diagnostics.
     */
    public void onObservedBridgeFrame(RtTakeoverBridgeTelemetry.Publication bridgePublication) {
        observationController.onBridgeFrame(bridgePublication);
    }

    public void onObservedLoadingScreenState(boolean loadingScreenActive) {
        observationController.onLoadingScreenState(loadingScreenActive);
    }

    public void onObservedLoadingScreenHidden() {
        observationController.onLoadingScreenHidden();
    }

    public void onObservedLevelFrameState(RendererFrameState frameState) {
        observationController.onLevelFrameState(frameState);
    }

    public void onObservedDynamicScene(DynamicRenderScene dynamicScene) {
        observationController.onDynamicScene(dynamicScene);
    }

    public void onObservedDynamicFrameCollectionStart() {
        observationController.onDynamicFrameCollectionStart();
    }

    public void onObservedDynamicFrameCollectionEnd() {
        observationController.onDynamicFrameCollectionEnd();
    }

    public void onObservedDynamicPrimitive(DynamicRenderScene.DynamicPrimitive primitive) {
        observationController.onDynamicPrimitive(primitive);
    }

    public void onObservedDynamicModelObservation(DynamicRenderScene.DynamicModelObservation observation) {
        observationController.onDynamicModelObservation(observation);
    }

    public void onObservedDynamicParticle(DynamicRenderScene.BillboardParticle particle) {
        observationController.onDynamicParticle(particle);
    }

    public void onObservedDynamicBeam(DynamicRenderScene.Beam beam) {
        observationController.onDynamicBeam(beam);
    }

    public void onObservedDynamicBlockDecal(DynamicRenderScene.BlockDecal decal) {
        observationController.onDynamicBlockDecal(decal);
    }

    public void onObservedDynamicWeatherColumn(DynamicRenderScene.WeatherColumn column) {
        observationController.onDynamicWeatherColumn(column);
    }

    public void onObservedDynamicCelestialBody(DynamicRenderScene.CelestialBody body) {
        observationController.onDynamicCelestialBody(body);
    }

    public void onObservedDynamicLight(DynamicRenderScene.SceneLight light) {
        observationController.onDynamicLight(light);
    }

    public void onObservedDynamicEnvironmentState(DynamicRenderScene.EnvironmentState state) {
        observationController.onDynamicEnvironmentState(state);
    }

    public void onObservedDynamicSceneClear() {
        observationController.onDynamicSceneClear();
    }

    public void onObservedLightmapPayload(LightmapPayload lightmapPayload) {
        observationController.onLightmapPayload(lightmapPayload);
    }

    public void onObservedLevelRendererEnd(
            RenderTarget mainRenderTarget,
            boolean vanillaWorldFrameGraphExecuted
    ) {
        observationController.onLevelRendererEnd(mainRenderTarget, vanillaWorldFrameGraphExecuted);
    }

    public static boolean shouldObservePostVanillaPresentation(
            boolean presentationEnabled,
            boolean vanillaWorldFrameGraphExecuted
    ) {
        return presentationEnabled && vanillaWorldFrameGraphExecuted;
    }

    public boolean tryReplaceLevelRender(RenderTarget mainRenderTarget) {
        return presentationController.tryReplaceLevelRender(mainRenderTarget);
    }

    public boolean tryReplaceLevelRender(RenderTarget mainRenderTarget, Runnable onPresented) {
        return presentationController.tryReplaceLevelRender(mainRenderTarget, onPresented);
    }

    /**
     * Executes the retained RT-to-main-target copy only after Minecraft's
     * deferred acquire has returned a concrete Vulkan image.  Calling this at
     * the surface-blit boundary avoids recording copies for VK_NOT_READY frames.
     */
    public boolean presentDeferredMinecraftVulkanFrame(RenderTarget mainRenderTarget) {
        return presentationController.presentDeferredMinecraftVulkanFrame(mainRenderTarget);
    }

    /**
     * A mixin-boundary failure must not hand an RT-owned world back to vanilla.
     * Keep the last committed RT target visible while the next frame recovers.
     */
    public boolean retainRtOwnershipAfterBridgeFailure(RenderTarget mainRenderTarget, String reason) {
        return presentationController.retainRtOwnershipAfterBridgeFailure(mainRenderTarget, reason);
    }

    public boolean renderReplacementOwnsWorldTail() {
        return presentationController.renderReplacementOwnsWorldTail();
    }

    /**
     * Dynamic scene observation is a producer lifetime, not a presentation-tail decision.
     * Minecraft extracts entity facts before this frame can decide whether RT may cancel the
     * vanilla world tail, so coupling capture to that later decision drops the entire world-model
     * generation whenever terrain publication is temporarily advancing.
     */
    public boolean capturesDynamicWorldFacts() {
        return presentationController.capturesDynamicWorldFacts();
    }

    /** Returns the immutable chunk-column coverage of the currently presented RT foreground. */
    public boolean hasCommittedTerrainChunk(int chunkX, int chunkZ) {
        return foregroundCoordinator.hasCommittedTerrainChunk(chunkX, chunkZ);
    }

    public static boolean renderReplacementHasCommittedFrame(
            long acceptedReplacementFrames,
            boolean presentationBridgeHasPresentedFrame
    ) {
        if (acceptedReplacementFrames < 0L) {
            throw new IllegalArgumentException("acceptedReplacementFrames must not be negative");
        }
        return acceptedReplacementFrames > 0L || presentationBridgeHasPresentedFrame;
    }

    public static boolean renderReplacementOwnsWorldTail(
            boolean renderReplacementEnabled,
            long acceptedReplacementFrames,
            boolean presentationBridgeHasPresentedFrame
    ) {
        return renderReplacementEnabled
                && renderReplacementHasCommittedFrame(acceptedReplacementFrames, presentationBridgeHasPresentedFrame);
    }

    public void onObservedFrameEnd() {
        observationController.onFrameEnd();
    }

    public void onObservedTerrainFramePreparation(
            int renderDistanceSections,
            boolean loadingScreenActive,
            Set<ChunkKey> pendingBridgeChunkKeys,
            Set<SectionKey> pendingBridgeSectionKeys
    ) {
        observationController.onTerrainFramePreparation(
                renderDistanceSections, loadingScreenActive, pendingBridgeChunkKeys, pendingBridgeSectionKeys
        );
    }

    /**
     * Performs one bounded, non-waiting bootstrap advancement. Calls are placed
     * around existing vanilla render work so CPU meshing, Vulkan AS builds and
     * frame dispatch overlap useful work instead of being deferred by one whole
     * Minecraft frame at every asynchronous boundary.
     */
    public void onObservedRtBootstrapPump() {
        observationController.onRtBootstrapPump();
    }

    public void onObservedVisibleSections(
            List<SectionKey> visibleSectionKeys,
            List<SectionKey> drawableSectionKeys
    ) {
        observationController.onVisibleSections(visibleSectionKeys, drawableSectionKeys);
    }

    public void onObservedVisibleSections(
            PackedSectionMembership visibleSections,
            PackedSectionMembership drawableSections
    ) {
        observationController.onVisibleSections(visibleSections, drawableSections);
    }

    static int overlapCount(PackedSectionMembership requiredSections, Set<SectionKey> available) {
        return RendererForegroundCoordinator.overlapCount(requiredSections, available);
    }

    public static RendererViewState nativeBuildView(
            RendererViewState minecraftView,
            RendererFrameState frameState,
            Set<SectionKey> buildSectionKeys
    ) {
        Objects.requireNonNull(minecraftView, "minecraftView");
        Objects.requireNonNull(frameState, "frameState");
        Objects.requireNonNull(buildSectionKeys, "buildSectionKeys");
        return buildSectionKeys.isEmpty()
                ? minecraftView
                : RendererViewState.host(minecraftView.revision(), frameState, List.copyOf(buildSectionKeys));
    }

    /**
     * Bootstrap preparation may create the first complete front only. Once that
     * front exists, terrain convergence is steady-state streaming and must stay
     * on the frame-end budget even if Minecraft still displays its loading UI.
     */
    static boolean bootstrapTerrainPreparationRequired(boolean committedReplacementFrame) {
        return !committedReplacementFrame;
    }

    public static boolean shouldSubmitRtMeshBackfill(
            RendererUpdateLoop.BacklogSnapshot backlog,
            RtSceneReadiness readiness
    ) {
        return RendererForegroundCoordinator.shouldSubmitRtMeshBackfill(backlog, readiness);
    }

    /**
     * Tests coverage against the active RT authority rather than the whole CPU
     * renderable cache.  The old overload remains for diagnostics/tests whose
     * only available authority is the backlog snapshot.
     */
    public static boolean shouldSubmitRtMeshBackfill(
            int requestedRtSections,
            RendererUpdateLoop.BacklogSnapshot backlog,
            RtSceneReadiness readiness
    ) {
        return RendererForegroundCoordinator.shouldSubmitRtMeshBackfill(
                requestedRtSections, backlog, readiness
        );
    }

    static Set<SectionKey> missingNativeTerrainSections(
            Set<SectionKey> requestedSections,
            Set<SectionKey> nativeOwnedSections
    ) {
        return RendererForegroundCoordinator.missingNativeTerrainSections(
                requestedSections, nativeOwnedSections
        );
    }

    static Set<SectionKey> missingNativeTerrainSections(
            Set<SectionKey> requestedSections,
            Set<SectionKey> nativeOwnedSections,
            Set<SectionKey> pendingRendererSections,
            Set<SectionKey> submittedSections
    ) {
        return RendererForegroundCoordinator.missingNativeTerrainSections(
                requestedSections, nativeOwnedSections, pendingRendererSections, submittedSections
        );
    }

    static Set<SectionKey> missingNativeTerrainSections(
            Set<SectionKey> requestedSections,
            Predicate<SectionKey> nativeOwnsSection,
            Set<SectionKey> pendingRendererSections,
            Set<SectionKey> submittedSections
    ) {
        return RendererForegroundCoordinator.missingNativeTerrainSections(
                requestedSections, nativeOwnsSection, pendingRendererSections, submittedSections
        );
    }

    static Set<SectionKey> accountedTerrainSections(
            Set<SectionKey> nativeOwnedSections,
            Set<SectionKey> pendingRendererSections,
            Set<SectionKey> submittedSections
    ) {
        return RendererForegroundCoordinator.accountedTerrainSections(
                nativeOwnedSections, pendingRendererSections, submittedSections
        );
    }

    public VulkanRtCapabilityProbe.Result vulkanRtCapability() {
        return capabilityLifecycle.publishedCapability();
    }

    public static RtVisualOutputGate.Decision visualDecisionWithStability(
            RtVisualOutputGate.Decision visualDecision,
            RtScenePresentationGate.Decision strictSceneDecision,
            RtVisualStabilityTracker.Decision stabilityDecision
    ) {
        return RendererPresentationPolicy.visualDecisionWithStability(
                visualDecision, strictSceneDecision, stabilityDecision
        );
    }

    public static float sharedSectionCoverage(
            RtSceneReadiness sceneReadiness,
            RendererUpdateLoop.BacklogSnapshot rendererBacklog
    ) {
        return RendererPresentationController.sharedSectionCoverage(sceneReadiness, rendererBacklog);
    }

    public static RtVisualOutputGate.Decision postVanillaPresentationDecision(RtVisualOutputGate.Decision visualDecision) {
        return RendererPresentationPolicy.postVanillaPresentationDecision(visualDecision);
    }

    public static boolean renderReplacementDecisionAllowsPresentation(RtVisualOutputGate.Decision visualDecision) {
        return RendererPresentationPolicy.renderReplacementDecisionAllowsPresentation(visualDecision);
    }

    public static boolean renderReplacementAllowsFreshSharedRefresh(
            RtVisualOutputGate.Decision visualDecision,
            long sharedFrameSequence,
            long expectedFrameStateSequence,
            boolean committedReplacementFrame
    ) {
        return RendererPresentationPolicy.renderReplacementAllowsFreshSharedRefresh(
                visualDecision, sharedFrameSequence, expectedFrameStateSequence, committedReplacementFrame
        );
    }

    public static boolean renderReplacementAllowsFreshSharedRefresh(
            RtVisualOutputGate.Decision visualDecision,
            long sharedFrameSequence,
            long expectedFrameStateSequence,
            boolean committedReplacementFrame,
            boolean completedForegroundCompatible
    ) {
        return RendererPresentationPolicy.renderReplacementAllowsFreshSharedRefresh(
                visualDecision,
                sharedFrameSequence,
                expectedFrameStateSequence,
                committedReplacementFrame,
                completedForegroundCompatible
        );
    }

    public static boolean renderReplacementEnabled() {
        return RendererPresentationPolicy.renderReplacementEnabled();
    }

    public static boolean renderReplacementFailClosedEnabled() {
        return RendererPresentationPolicy.renderReplacementFailClosedEnabled();
    }

    @Override
    public void close() {
        state.set(RendererState.CLOSED);
        try {
            capabilityLifecycle.close();
        } finally {
            try {
                updateLoop.close();
            } finally {
                try {
                    presentationBridge.close();
                } finally {
                    try {
                        rtCore.close();
                    } finally {
                        sceneDatabase.clear();
                    }
                }
            }
        }
    }
}
