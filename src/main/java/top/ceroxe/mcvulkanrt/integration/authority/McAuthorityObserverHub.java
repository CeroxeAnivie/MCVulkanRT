package top.ceroxe.mcvulkanrt.integration.authority;

import org.joml.Matrix3fc;
import org.joml.Matrix4fc;
import org.joml.Quaternionfc;
import top.ceroxe.mcvulkanrt.integration.transientstate.RtMovingBlockQuadScratch;
import top.ceroxe.mcvulkanrt.integration.transientstate.RtMovingBlockOwnerKind;
import top.ceroxe.mcvulkanrt.integration.transientstate.RtOutlineRenderStyle;

import top.ceroxe.mcvulkanrt.integration.actor.RtActorGateSnapshot;
import top.ceroxe.mcvulkanrt.integration.actor.RtActorModelAssetDefinition;
import top.ceroxe.mcvulkanrt.integration.actor.RtActorModelOwnerKind;
import top.ceroxe.mcvulkanrt.integration.actor.RtActorRenderTypeDefinition;
import top.ceroxe.mcvulkanrt.integration.actor.RtActorSpriteDefinition;
import top.ceroxe.mcvulkanrt.integration.actor.RtActorDirectionalLightingProfile;
import top.ceroxe.mcvulkanrt.integration.actor.RtActorSceneDelta;
import top.ceroxe.mcvulkanrt.integration.asset.RtAssetResourceCatalog;
import top.ceroxe.mcvulkanrt.integration.snapshot.MinecraftSnapshotSource;
import top.ceroxe.mcvulkanrt.integration.snapshot.RtSnapshotFactory;
import top.ceroxe.mcvulkanrt.integration.snapshot.RtSnapshotFactorySnapshot;
import top.ceroxe.mcvulkanrt.integration.snapshot.RtSnapshotSource;
import top.ceroxe.mcvulkanrt.integration.scene.RtSceneApplyGateway;
import top.ceroxe.mcvulkanrt.integration.environment.RtFrameEnvironmentCapture;
import top.ceroxe.mcvulkanrt.integration.environment.RtFrameEnvironmentGateSnapshot;
import top.ceroxe.mcvulkanrt.integration.environment.RtFrameEnvironmentSnapshot;
import top.ceroxe.mcvulkanrt.integration.environment.RtFrameEnvironmentOwner;
import top.ceroxe.mcvulkanrt.integration.environment.RtFrameEnvironmentReporter;
import top.ceroxe.mcvulkanrt.integration.release.RtReplacementReadinessEvidence;
import top.ceroxe.mcvulkanrt.integration.release.RtReplacementReadinessGate;
import top.ceroxe.mcvulkanrt.integration.release.RtReplacementReadinessSnapshot;
import top.ceroxe.mcvulkanrt.integration.transientstate.RtTransientGateSnapshot;
import top.ceroxe.mcvulkanrt.integration.transientstate.RtTransientKind;
import top.ceroxe.mcvulkanrt.integration.transientstate.RtFramePrimitivePublication;
import top.ceroxe.mcvulkanrt.integration.transientstate.RtDebugGizmoPrimitiveKind;
import top.ceroxe.mcvulkanrt.integration.transientstate.RtTransientSceneDelta;

/** Owns the bounded G2 transport and its audit consumer. */
public final class McAuthorityObserverHub {
    static final int MAX_DRAIN_PER_TICK = 1 << 12;
    static final int MAX_DRAIN_PER_FRAME = 1 << 9;
    private static final int MAX_AUTHORITY_WORK_PER_FRAME = 1 << 9;
    static final int MAX_RETIREMENT_MAINTENANCE_PER_FRAME = 1 << 9;
    private static final long MAX_AUTHORITY_NANOS_PER_FRAME = 100_000L;
    private static final long MAX_ASSET_NANOS_PER_FRAME = 500_000L;
    private static final int MAX_SHUTDOWN_DRAIN_PASSES = 64;

    private final McAuthorityEventQueue queue;
    private final McAuthorityObserverAudit audit;
    private final RtAuthorityRegistry registry;
    private final RtSnapshotFactory snapshotFactory;
    private final RtSnapshotCaptureAuditor snapshotCaptureAudit;
    private final RtAssetCompilationPipeline assetPipeline;
    private final RtFrameEnvironmentOwner frameEnvironment;
    private final RtActorAuthorityBridge actorBridge;
    private final RtTransientAuthorityBridge transientBridge;
    private final RtReplacementReadinessGate replacementReadiness;
    private final Topology topology;
    private final McAuthorityEventConsumer consumer = this::accept;

    public McAuthorityObserverHub(RtSceneApplyGateway sceneGateway) {
        this(
                McAuthorityEventQueue.DEFAULT_CAPACITY,
                new RtAuthorityRegistry(new MinecraftAuthorityWorldView()),
                Topology.FULL,
                true,
                sceneGateway
        );
    }

    public McAuthorityObserverHub(int capacity) {
        this(capacity, null, Topology.OBSERVER_ONLY, false, null);
    }

    McAuthorityObserverHub(int capacity, RtAuthorityRegistry registry) {
        this(capacity, registry, Topology.FULL, false, null);
    }

    static McAuthorityObserverHub registryOnly(int capacity) {
        return new McAuthorityObserverHub(
                capacity,
                RtAuthorityRegistry.membershipOnly(new MinecraftAuthorityWorldView()),
                Topology.REGISTRY_ONLY,
                false,
                null
        );
    }

    static McAuthorityObserverHub contentDependencyOnly(int capacity) {
        return new McAuthorityObserverHub(
                capacity,
                new RtAuthorityRegistry(new MinecraftAuthorityWorldView()),
                Topology.CONTENT_DEPENDENCY_ONLY,
                false,
                null
        );
    }

    static McAuthorityObserverHub snapshotOnly(int capacity) {
        return snapshotOnly(capacity, new MinecraftSnapshotSource());
    }

    static McAuthorityObserverHub snapshotOnly(int capacity, RtSnapshotSource snapshotSource) {
        return new McAuthorityObserverHub(
                capacity,
                new RtAuthorityRegistry(new MinecraftAuthorityWorldView()),
                Topology.SNAPSHOT_ONLY,
                false,
                null,
                java.util.Objects.requireNonNull(snapshotSource, "snapshotSource")
        );
    }

    static McAuthorityObserverHub captureFirstDynamic(int capacity) {
        return captureFirstDynamic(capacity, new MinecraftSnapshotSource());
    }

    static McAuthorityObserverHub captureFirstDynamic(
            int capacity,
            RtSnapshotSource snapshotSource
    ) {
        return new McAuthorityObserverHub(
                capacity,
                new RtAuthorityRegistry(new MinecraftAuthorityWorldView()),
                Topology.CAPTURE_FIRST_DYNAMIC,
                false,
                null,
                java.util.Objects.requireNonNull(snapshotSource, "snapshotSource")
        );
    }

    private McAuthorityObserverHub(
            int capacity,
            RtAuthorityRegistry registry,
            Topology topology,
            boolean installProductionSnapshots,
            RtSceneApplyGateway sceneGateway
    ) {
        this(capacity, registry, topology, installProductionSnapshots, sceneGateway, null);
    }

    private McAuthorityObserverHub(
            int capacity,
            RtAuthorityRegistry registry,
            Topology topology,
            boolean installProductionSnapshots,
            RtSceneApplyGateway sceneGateway,
            RtSnapshotSource isolatedSnapshotSource
    ) {
        this.queue = new McAuthorityEventQueue(capacity);
        this.audit = new McAuthorityObserverAudit();
        this.registry = registry;
        this.topology = java.util.Objects.requireNonNull(topology, "topology");
        // Replacement readiness belongs to the full snapshot/frame pipeline, not to raw
        // authority membership. Binding it to registry presence leaks a G12 owner into isolated
        // G2-G7 profiles and makes their retained-owner evidence structurally false.
        this.replacementReadiness = installProductionSnapshots
                ? new RtReplacementReadinessGate()
                : null;
        boolean installEnvironmentOwner = topology == Topology.FULL
                || topology == Topology.CAPTURE_FIRST_DYNAMIC;
        boolean installDynamicOwners = topology == Topology.FULL;
        this.frameEnvironment = installEnvironmentOwner ? new RtFrameEnvironmentOwner() : null;
        this.actorBridge = installDynamicOwners ? new RtActorAuthorityBridge(registry) : null;
        this.transientBridge = installDynamicOwners ? new RtTransientAuthorityBridge() : null;
        if (installDynamicOwners) {
            registry.installActorStateLifecycle(actorBridge::generationSuperseded);
        }
        if (installProductionSnapshots) {
            snapshotFactory = new RtSnapshotFactory(registry, new MinecraftSnapshotSource());
            snapshotCaptureAudit = null;
            RtSectionResidencyPolicy residency = RtSectionResidencyPolicy.enabled(registry);
            assetPipeline = new RtAssetCompilationPipeline(
                    registry, snapshotFactory, RtAssetResourceCatalog::current, null,
                    sceneGateway, residency,
                    frameEnvironment::latestSnapshot
            );
            actorBridge.installSceneAssembler(assetPipeline.sceneAssembler());
            transientBridge.installSceneAssembler(assetPipeline.sceneAssembler());
        } else if (topology == Topology.SNAPSHOT_ONLY
                || topology == Topology.CAPTURE_FIRST_DYNAMIC) {
            snapshotFactory = new RtSnapshotFactory(
                    registry,
                    java.util.Objects.requireNonNull(isolatedSnapshotSource, "isolatedSnapshotSource")
            );
            snapshotCaptureAudit = new RtSnapshotCaptureAuditor(registry, snapshotFactory);
            assetPipeline = null;
        } else {
            snapshotFactory = null;
            snapshotCaptureAudit = null;
            assetPipeline = null;
        }
    }

    public boolean observe(
            McAuthorityEventType type,
            int flags,
            long subject,
            long secondary,
            long payload0,
            long payload1,
            long payload2,
            long payload3,
            long payload4,
            long payload5
    ) {
        return queue.offer(
                type, flags, subject, secondary,
                payload0, payload1, payload2, payload3, payload4, payload5
        );
    }

    boolean observeLevelChanged(int flags, long transitionToken) {
        if (replacementReadiness != null) replacementReadiness.levelTransitionObserved();
        if (frameEnvironment != null) frameEnvironment.observeLevelTransition(transitionToken);
        if (actorBridge != null) actorBridge.observeLevelTransition(transitionToken);
        if (transientBridge != null) transientBridge.observeLevelTransition(transitionToken);
        return queue.offer(
                McAuthorityEventType.LEVEL_CHANGED, flags, 0L, transitionToken,
                McAuthorityObservers.UNUSED, McAuthorityObservers.UNUSED,
                McAuthorityObservers.UNUSED, McAuthorityObservers.UNUSED,
                McAuthorityObservers.UNUSED, McAuthorityObservers.UNUSED
        );
    }

    public int drain(int limit) {
        if (!audit.enterDrain(Thread.currentThread().threadId())) return 0;
        long depthBefore = queue.depth();
        long started = System.nanoTime();
        int drained = 0;
        try {
            drained = queue.drainTo(consumer, limit);
            return drained;
        } finally {
            audit.recordDrain(depthBefore, drained, System.nanoTime() - started);
        }
    }

    int drainAvailableBounded() {
        // Keep one client tick below the measured G2 latency budget. The much larger queue is
        // an overflow absorption reserve, not permission to consume an entire frame at once.
        int drained = maintain(
                MAX_DRAIN_PER_TICK,
                RtAuthorityRegistry.MAX_RECONCILIATION_WORK_PER_TICK,
                RtAuthorityRegistry.MAX_RECONCILIATION_NANOS_PER_TICK,
                RtAuthorityRegistry.MAX_CONTENT_WORK_PER_TICK,
                RtAuthorityRegistry.MAX_CONTENT_NANOS_PER_TICK,
                RtAuthorityRegistry.MAX_RETIREMENT_MAINTENANCE_PER_TICK,
                RtAssetCompilationPipeline.MAX_ADMISSION_NANOS_PER_TICK
        );
        // G5's isolated evidence consumer runs only at the client-tick owner boundary. Limiting
        // it to one full capture avoids doubling live 20^3 reads at render-frame maintenance.
        if (snapshotCaptureAudit != null) snapshotCaptureAudit.maintain();
        return drained;
    }

    int maintainAtRenderFrame() {
        return maintain(
                MAX_DRAIN_PER_FRAME,
                MAX_AUTHORITY_WORK_PER_FRAME,
                MAX_AUTHORITY_NANOS_PER_FRAME,
                MAX_AUTHORITY_WORK_PER_FRAME,
                MAX_AUTHORITY_NANOS_PER_FRAME,
                MAX_RETIREMENT_MAINTENANCE_PER_FRAME,
                MAX_ASSET_NANOS_PER_FRAME
        );
    }

    private int maintain(
            int drainLimit,
            int reconciliationWork,
            long reconciliationNanos,
            int contentWork,
            long contentNanos,
            int retirementWork,
            long assetNanos
    ) {
        int drained = drain(Math.min(queue.capacity(), drainLimit));
        if (registry != null) {
            registry.reconcilePending(reconciliationWork, reconciliationNanos);
            if (topology == Topology.CONTENT_DEPENDENCY_ONLY
                    || topology == Topology.SNAPSHOT_ONLY
                    || topology == Topology.CAPTURE_FIRST_DYNAMIC
                    || topology == Topology.FULL) {
                registry.processPendingContentEvents(contentWork, contentNanos);
            }
            registry.confirmPendingRetirements(retirementWork);
            registry.reclaimAcknowledgedRetirements(retirementWork);
            if (assetPipeline != null) assetPipeline.tick(assetNanos);
        }
        return drained;
    }

    public void markExternalFailure() {
        markExternalFailures(1L);
    }

    public void markExternalFailures(long count) {
        audit.markExternalFailures(count);
    }

    public McAuthorityObserverSnapshot snapshot() {
        return audit.snapshot(queue);
    }

    long queueDepth() {
        return queue.depth();
    }

    long observedTypeMask() {
        return audit.observedTypeMask();
    }

    boolean gateFailed() {
        return audit.gateFailed(queue);
    }

    boolean downstreamOwnersInstalled() {
        return topology == Topology.FULL;
    }

    boolean assetCompilationInstalled() {
        return assetPipeline != null;
    }

    boolean contentDependencyInstalled() {
        return topology == Topology.CONTENT_DEPENDENCY_ONLY
                || topology == Topology.SNAPSHOT_ONLY
                || topology == Topology.CAPTURE_FIRST_DYNAMIC
                || topology == Topology.FULL;
    }

    boolean snapshotFactoryInstalled() {
        return snapshotFactory != null;
    }

    boolean snapshotCaptureAuditInstalled() {
        return snapshotCaptureAudit != null;
    }

    boolean registryInstalled() {
        return registry != null;
    }

    private enum Topology {
        OBSERVER_ONLY,
        REGISTRY_ONLY,
        CONTENT_DEPENDENCY_ONLY,
        SNAPSHOT_ONLY,
        CAPTURE_FIRST_DYNAMIC,
        FULL
    }

    RtAuthorityRegistry registry() {
        return registry;
    }

    RtAuthorityRegistrySnapshot registrySnapshot() {
        return registry == null ? null : registry.snapshot();
    }

    RtContentTrackerSnapshot contentSnapshot() {
        return registry == null ? null : registry.contentSnapshot();
    }

    RtSnapshotFactory snapshotFactory() {
        return snapshotFactory;
    }

    RtSnapshotFactorySnapshot snapshotFactorySnapshot() {
        return snapshotFactory == null ? null : snapshotFactory.snapshot();
    }

    RtSnapshotCaptureAuditSnapshot snapshotCaptureAuditSnapshot() {
        return snapshotCaptureAudit == null ? null : snapshotCaptureAudit.snapshot();
    }

    RtAssetCompilationPipelineSnapshot assetPipelineSnapshot() {
        return assetPipeline == null ? null : assetPipeline.snapshot();
    }

    void observeReplacementReadiness(RtAssetCompilationPipelineSnapshot pipeline) {
        if (replacementReadiness == null) return;
        RtReplacementReadinessEvidence evidence = RtReplacementReadinessEvidence.from(
                registrySnapshot(), pipeline, frameSemanticBlocked(), frameGateFailed());
        replacementReadiness.observe(evidence);
        if (assetPipeline != null) {
            RtReplacementReadinessSnapshot readiness = replacementReadiness.snapshot();
            boolean converge = evidence != null
                    && evidence.cameraRegionReady()
                    && !readiness.ready()
                    && !readiness.gateFailed()
                    && switch (readiness.blockReason()) {
                        case STATIC_PIPELINE_DEBT, RESIDENCY_DEBT, QUIESCENCE_CONFIRMATION -> true;
                        default -> false;
                    };
            assetPipeline.requestCutoverConvergence(converge);
        }
    }

    RtReplacementReadinessSnapshot replacementReadinessSnapshot() {
        return replacementReadiness == null ? null : replacementReadiness.snapshot();
    }

    RtFrameEnvironmentCapture beginFrameEnvironmentCapture() {
        return frameEnvironment == null ? null : frameEnvironment.beginCapture();
    }

    RtFrameEnvironmentGateSnapshot frameEnvironmentSnapshot() {
        return frameEnvironment == null ? null : frameEnvironment.gateSnapshot();
    }

    RtFrameEnvironmentSnapshot latestFrameEnvironmentSnapshot() {
        return frameEnvironment == null ? null : frameEnvironment.latestSnapshot();
    }

    void reportFrameEnvironmentAfterCapture() {
        if (frameEnvironment != null) RtFrameEnvironmentReporter.reportAfterCapture(frameEnvironment);
    }

    void markFrameEnvironmentFailure(Throwable failure) {
        if (frameEnvironment != null) frameEnvironment.markExternalFailure(failure);
    }

    boolean beginActorFrame() {
        return actorBridge != null && actorBridge.beginFrame();
    }

    boolean beginActorFrame(RtActorDirectionalLightingProfile directionalLightingProfile) {
        return actorBridge != null && actorBridge.beginFrame(directionalLightingProfile);
    }

    void endActorFrame() {
        if (actorBridge != null) actorBridge.endFrame();
    }

    void abortActorFrame() {
        if (actorBridge != null) actorBridge.abortFrame();
    }

    boolean bindActorFrameResourceGeneration(long resourceGeneration) {
        return actorBridge != null && actorBridge.bindFrameResourceGeneration(resourceGeneration);
    }

    boolean bindDynamicFrameEnvironment(
            long environmentRevision,
            long levelEpoch,
            double cameraX,
            double cameraY,
            double cameraZ
    ) {
        if (actorBridge == null || transientBridge == null) return false;
        boolean actorBound = actorBridge.bindFrameEnvironment(
                environmentRevision, levelEpoch, cameraX, cameraY, cameraZ
        );
        boolean transientBound = transientBridge.bindFrameEnvironment(
                environmentRevision, levelEpoch, cameraX, cameraY, cameraZ
        );
        return actorBound && transientBound;
    }

    RtActorGateSnapshot actorStateSnapshot() {
        return actorBridge == null ? null : actorBridge.snapshot();
    }

    RtActorSceneDelta actorCurrentDelta() {
        return actorBridge == null ? null : actorBridge.currentDelta();
    }

    RtActorSceneDelta actorPreparedDelta() {
        return actorBridge == null ? null : actorBridge.preparedDelta();
    }

    boolean acceptActorPrepared(long environmentRevision) {
        return actorBridge != null && actorBridge.acceptPrepared(environmentRevision);
    }

    boolean canAcceptActorPrepared(long environmentRevision) {
        return actorBridge != null && actorBridge.canAcceptPrepared(environmentRevision);
    }

    void captureEntityCommon(
            int entityId,
            int typeId,
            long uuidMost,
            long uuidLeast,
            long sectionKey,
            double x,
            double y,
            double z,
            float yaw,
            float pitch,
            double minX,
            double minY,
            double minZ,
            double maxX,
            double maxY,
            double maxZ,
            int packedLight
    ) {
        if (actorBridge != null) actorBridge.captureEntityCommon(
                entityId, typeId, uuidMost, uuidLeast, sectionKey,
                x, y, z, yaw, pitch, minX, minY, minZ, maxX, maxY, maxZ, packedLight
        );
    }

    void captureVisibleEntity(
            int entityId,
            int typeId,
            long uuidMost,
            long uuidLeast,
            long sectionKey,
            double x,
            double y,
            double z,
            float yaw,
            float pitch,
            double minX,
            double minY,
            double minZ,
            double maxX,
            double maxY,
            double maxZ,
            float ageInTicks,
            float width,
            float height,
            float eyeHeight,
            double distanceToCameraSq,
            int packedLight,
            int outlineColor,
            int renderFlags,
            int leashCount,
            int shadowPieceCount,
            int renderStateClassId
    ) {
        if (actorBridge != null) actorBridge.captureVisibleEntity(
                entityId, typeId, uuidMost, uuidLeast, sectionKey,
                x, y, z, yaw, pitch, minX, minY, minZ, maxX, maxY, maxZ,
                ageInTicks, width, height, eyeHeight, distanceToCameraSq,
                packedLight, outlineColor, renderFlags, leashCount,
                shadowPieceCount, renderStateClassId
        );
    }

    void captureVisibleBlockEntity(
            long blockPos,
            int typeId,
            int blockStateId,
            int packedLight,
            int breakingProgress,
            int renderStateClassId,
            boolean globallyRendered
    ) {
        if (actorBridge != null) actorBridge.captureVisibleBlockEntity(
                blockPos, typeId, blockStateId, packedLight, breakingProgress,
                renderStateClassId, globallyRendered
        );
    }

    boolean registerActorModelAsset(RtActorModelAssetDefinition definition) {
        return actorBridge != null && actorBridge.registerModelAsset(definition);
    }

    boolean registerActorRenderType(RtActorRenderTypeDefinition definition) {
        return actorBridge != null && actorBridge.registerRenderType(definition);
    }

    boolean registerActorSprite(RtActorSpriteDefinition definition) {
        return actorBridge != null && actorBridge.registerSprite(definition);
    }

    int beginActorModelSubmission(
            RtActorModelOwnerKind kind,
            long ownerKey,
            long resourceGeneration,
            int modelId,
            int renderTypeId,
            int spriteId,
            int occurrence,
            int packedLight,
            int overlay,
            int tint,
            int outlineColor,
            int flags,
            Matrix4fc rootTransform,
            Matrix4fc textureTransform,
            Matrix4fc decalTransform
    ) {
        return actorBridge == null ? -1 : actorBridge.beginModelSubmission(
                kind, ownerKey, resourceGeneration, modelId, renderTypeId, spriteId,
                occurrence, packedLight, overlay, tint, outlineColor, flags,
                rootTransform, textureTransform, decalTransform
        );
    }

    void captureActorModelPart(
            int submissionIndex,
            long resourceGeneration,
            int assetId,
            Matrix4fc transform
    ) {
        if (actorBridge != null) {
            actorBridge.captureModelPart(
                    submissionIndex, resourceGeneration, assetId, transform
            );
        }
    }

    void markActorStateFailure(Throwable failure) {
        if (actorBridge != null) actorBridge.markFailure(failure);
    }

    boolean beginTransientFrame() {
        return transientBridge != null && transientBridge.beginFrame();
    }

    void beginTransientFramePayload(double cameraX, double cameraY, double cameraZ) {
        if (transientBridge != null) transientBridge.beginFramePayload(cameraX, cameraY, cameraZ);
    }

    boolean bindTransientFrameResourceGeneration(long resourceGeneration) {
        return transientBridge != null
                && transientBridge.bindFrameResourceGeneration(resourceGeneration);
    }

    void recordTransient(RtTransientKind kind, int amount) {
        if (transientBridge != null) transientBridge.record(kind, amount);
    }

    void recordTransientParticle(
            boolean translucent, int spriteId,
            float x, float y, float z,
            float rotationX, float rotationY, float rotationZ, float rotationW,
            float scale, float u0, float u1, float v0, float v1,
            int argb, int packedLight
    ) {
        if (transientBridge != null) transientBridge.recordParticle(
                translucent, spriteId, x, y, z,
                rotationX, rotationY, rotationZ, rotationW,
                scale, u0, u1, v0, v1, argb, packedLight
        );
    }

    void recordTransientWeatherColumn(
            boolean snow, int x, int z, int bottomY, int topY,
            float uOffset, float vOffset, int packedLight, float intensity, int radius
    ) {
        if (transientBridge != null) transientBridge.recordWeatherColumn(
                snow, x, z, bottomY, topY, uOffset, vOffset, packedLight, intensity, radius
        );
    }

    void recordTransientWorldBorder(
            double minX, double maxX, double minZ, double maxZ,
            int tint, double alpha, double renderDistance, float depthFar, float textureOffset
    ) {
        if (transientBridge != null) {
            transientBridge.recordWorldBorder(
                    minX, maxX, minZ, maxZ, tint, alpha,
                    renderDistance, depthFar, textureOffset
            );
        }
    }

    void recordTransientFire(
            Matrix4fc transform, Matrix3fc normalTransform, Quaternionfc rotation,
            float width, float height, int packedLight
    ) {
        if (transientBridge != null) {
            transientBridge.recordFire(
                    transform, normalTransform, rotation, width, height, packedLight
            );
        }
    }

    void recordTransientLeash(
            Matrix4fc transform,
            double offsetX, double offsetY, double offsetZ,
            double startX, double startY, double startZ,
            double endX, double endY, double endZ,
            int startBlockLight, int endBlockLight, int startSkyLight, int endSkyLight,
            boolean slack
    ) {
        if (transientBridge != null) transientBridge.recordLeash(
                transform, offsetX, offsetY, offsetZ, startX, startY, startZ,
                endX, endY, endZ, startBlockLight, endBlockLight,
                startSkyLight, endSkyLight, slack
        );
    }

    void recordTransientShadowPiece(
            Matrix4fc transform, float radius,
            float relativeX, float relativeY, float relativeZ,
            double minX, double minY, double minZ,
            double maxX, double maxY, double maxZ, float alpha
    ) {
        if (transientBridge != null) transientBridge.recordShadowPiece(
                transform, radius, relativeX, relativeY, relativeZ,
                minX, minY, minZ, maxX, maxY, maxZ, alpha
        );
    }

    boolean beginTransientMovingBlock(
            RtMovingBlockOwnerKind ownerKind,
            long ownerKey,
            long blockPos,
            long seedPos,
            int blockStateId,
            Matrix4fc transform
    ) {
        return transientBridge != null && transientBridge.beginMovingBlock(
                ownerKind, ownerKey, blockPos, seedPos, blockStateId, transform
        );
    }

    boolean recordTransientMovingBlockQuad(RtMovingBlockQuadScratch quad) {
        return transientBridge != null && transientBridge.recordMovingBlockQuad(quad);
    }

    void endTransientMovingBlock(boolean commit) {
        if (transientBridge != null) transientBridge.endMovingBlock(commit);
    }

    void recordTransientBlockBreaking(
            long blockPos, long modelSeed, int blockStateId, int progress,
            float offsetX, float offsetY, float offsetZ
    ) {
        if (transientBridge != null) {
            transientBridge.recordBlockBreaking(
                    blockPos, modelSeed, blockStateId, progress, offsetX, offsetY, offsetZ
            );
        }
    }

    void recordTransientBlockOutlineEdge(
            Matrix4fc transform,
            double x0, double y0, double z0,
            double x1, double y1, double z1,
            int color, float width, RtOutlineRenderStyle style, boolean afterTerrain
    ) {
        if (transientBridge != null) transientBridge.recordBlockOutlineEdge(
                transform, x0, y0, z0, x1, y1, z1, color, width, style, afterTerrain
        );
    }

    void recordTransientEntityOutline(int entityId, int color) {
        if (transientBridge != null) transientBridge.recordEntityOutline(entityId, color);
    }

    boolean beginTransientNameTag(
            Matrix4fc transform, Quaternionfc cameraOrientation,
            int entityId, double attachmentX, double attachmentY, double attachmentZ,
            int offset, boolean seeThrough, int packedLight, int backgroundColor
    ) {
        return transientBridge != null && transientBridge.beginNameTag(
                transform, cameraOrientation, entityId,
                attachmentX, attachmentY, attachmentZ,
                offset, seeThrough, packedLight, backgroundColor
        );
    }

    boolean recordTransientNameTagGlyph(
            int codepoint, int textColor, int shadowColor, int fontHash, int styleFlags
    ) {
        return transientBridge != null && transientBridge.recordNameTagGlyph(
                codepoint, textColor, shadowColor, fontHash, styleFlags
        );
    }

    void endTransientNameTag(boolean commit) {
        if (transientBridge != null) transientBridge.endNameTag(commit);
    }

    boolean beginTransientDebugGizmo(
            RtDebugGizmoPrimitiveKind kind,
            boolean opaque,
            boolean onTop,
            int color,
            float scalar,
            boolean leftAdjustmentPresent,
            double leftAdjustment,
            int vertexCount,
            int glyphCount
    ) {
        return transientBridge != null && transientBridge.beginDebugGizmo(
                kind, opaque, onTop, color, scalar,
                leftAdjustmentPresent, leftAdjustment, vertexCount, glyphCount
        );
    }

    boolean recordTransientDebugGizmoVertex(double x, double y, double z) {
        return transientBridge != null && transientBridge.recordDebugGizmoVertex(x, y, z);
    }

    boolean recordTransientDebugGizmoCodepoint(int codepoint) {
        return transientBridge != null && transientBridge.recordDebugGizmoCodepoint(codepoint);
    }

    void endTransientDebugGizmo(boolean commit) {
        if (transientBridge != null) transientBridge.endDebugGizmo(commit);
    }

    void endTransientFrame() {
        if (transientBridge != null) transientBridge.endFrame();
    }

    void abortTransientFrame() {
        if (transientBridge != null) transientBridge.abortFrame();
    }

    RtTransientGateSnapshot transientStateSnapshot() {
        return transientBridge == null ? null : transientBridge.snapshot();
    }

    RtTransientSceneDelta transientCurrentDelta() {
        return transientBridge == null ? null : transientBridge.currentDelta();
    }

    RtTransientSceneDelta transientPreparedDelta() {
        return transientBridge == null ? null : transientBridge.preparedDelta();
    }

    boolean acceptTransientPrepared(long environmentRevision) {
        return transientBridge != null && transientBridge.acceptPrepared(environmentRevision);
    }

    boolean canAcceptTransientPrepared(long environmentRevision) {
        return transientBridge != null && transientBridge.canAcceptPrepared(environmentRevision);
    }

    boolean canAcceptTransientPreparedAndPinFramePrimitivePublication(long environmentRevision) {
        return transientBridge != null
                && transientBridge.canAcceptPreparedAndPinFramePrimitivePublication(
                environmentRevision);
    }

    boolean acceptTransientPreparedAndPinFramePrimitivePublication(long environmentRevision) {
        return transientBridge != null
                && transientBridge.acceptPreparedAndPinFramePrimitivePublication(
                environmentRevision);
    }

    boolean pinAcceptedFramePrimitivePublication(long environmentRevision) {
        return transientBridge != null
                && transientBridge.pinAcceptedFramePrimitivePublication(environmentRevision);
    }

    RtFramePrimitivePublication framePrimitivePublication(long environmentRevision) {
        return transientBridge == null ? null
                : transientBridge.framePrimitivePublication(environmentRevision);
    }

    void framePrimitiveSubmitted(long publicationId) {
        if (transientBridge != null) transientBridge.framePrimitiveSubmitted(publicationId);
    }

    void framePrimitiveDiscarded(long publicationId) {
        if (transientBridge != null) transientBridge.framePrimitiveDiscarded(publicationId);
    }

    void markTransientStateFailure() {
        if (transientBridge != null) transientBridge.markFailure();
    }

    long acceptedSceneRevision() {
        return assetPipeline == null ? -1L : assetPipeline.acceptedSceneRevision();
    }

    long acceptedDynamicEnvironmentRevision() {
        return assetPipeline == null ? 0L : assetPipeline.acceptedDynamicEnvironmentRevision();
    }

    long acceptedDynamicEnvironmentLevelEpoch() {
        return assetPipeline == null ? 0L
                : assetPipeline.acceptedDynamicEnvironmentLevelEpoch();
    }

    long acceptedSceneResetCount() {
        return assetPipeline == null ? 0L : assetPipeline.acceptedSceneResetCount();
    }

    boolean frameSemanticBlocked() {
        return assetPipeline == null || assetPipeline.frameSemanticBlocked();
    }

    boolean frameGateFailed() {
        return gateFailed() || assetPipeline == null || assetPipeline.frameGateFailed();
    }

    void drainAndResetForShutdown() {
        int passes = 0;
        while (queue.depth() != 0L && passes < MAX_SHUTDOWN_DRAIN_PASSES) {
            int drained = drain(queue.capacity());
            if (drained == 0) break;
            passes++;
        }
        if (queue.depth() != 0L) markExternalFailure();
        if (assetPipeline != null) assetPipeline.close();
        if (snapshotFactory != null) snapshotFactory.close();
        if (registry != null) registry.shutdown();
        if (frameEnvironment != null) frameEnvironment.close();
        if (actorBridge != null) actorBridge.close();
        if (transientBridge != null) transientBridge.close();
    }

    /**
     * JVM shutdown-hook cleanup after Minecraft has stopped producing callbacks. The hook does
     * not drain the G2 queue or mutate owner-thread state; it only invokes explicit restricted
     * cleanup methods and leaves any queued event debt visible in the final report.
     */
    void drainAndResetForShutdownFromHook() {
        if (assetPipeline != null) assetPipeline.closeFromShutdownHook();
        if (snapshotFactory != null) snapshotFactory.closeFromShutdownHook();
        if (registry != null) registry.shutdownFromShutdownHook();
        if (frameEnvironment != null) frameEnvironment.close();
        if (actorBridge != null) actorBridge.close();
        if (transientBridge != null) transientBridge.closeFromShutdownHook();
    }

    private void accept(
            long sequence,
            long monotonicNanos,
            long producerThreadId,
            int eventType,
            int flags,
            long subject,
            long secondary,
            long payload0,
            long payload1,
            long payload2,
            long payload3,
            long payload4,
            long payload5
    ) {
        audit.accept(
                sequence, monotonicNanos, producerThreadId, eventType, flags, subject, secondary,
                payload0, payload1, payload2, payload3, payload4, payload5
        );
        if (registry != null) {
            long transitionsBefore = registry.worldTransitions();
            registry.accept(
                    sequence, monotonicNanos, producerThreadId, eventType, flags, subject, secondary,
                    payload0, payload1, payload2, payload3, payload4, payload5
            );
            if (eventType == McAuthorityEventType.MODEL_RESOURCES_RELOADED.id()
                    && secondary > 0L
                    && !RtAssetResourceCatalog.activatePrepared(secondary, payload0)) {
                markExternalFailure();
            }
            if (eventType == McAuthorityEventType.LEVEL_CHANGED.id()
                    && secondary > 0L && frameEnvironment != null) {
                if (registry.worldTransitions() == transitionsBefore + 1L) {
                    frameEnvironment.applyLevelTransition(
                            secondary, registry.levelEpoch(), registry.levelActive()
                    );
                    if (actorBridge != null) {
                        actorBridge.applyLevelTransition(
                                secondary, registry.levelEpoch(), registry.levelActive()
                        );
                    }
                    if (transientBridge != null) {
                        transientBridge.applyLevelTransition(
                                secondary, registry.levelEpoch(), registry.levelActive()
                        );
                    }
                } else {
                    frameEnvironment.markExternalFailure(null);
                    if (actorBridge != null) actorBridge.markFailure(null);
                    if (transientBridge != null) transientBridge.markFailure();
                }
            }
        }
    }

}
