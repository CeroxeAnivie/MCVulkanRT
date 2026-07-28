package top.ceroxe.mcvulkanrt.integration.authority;

import org.joml.Matrix4fc;
import org.joml.Quaternionfc;

import top.ceroxe.mcvulkanrt.integration.actor.RtActorGateSnapshot;
import top.ceroxe.mcvulkanrt.integration.actor.RtActorModelAssetDefinition;
import top.ceroxe.mcvulkanrt.integration.actor.RtActorModelOwnerKind;
import top.ceroxe.mcvulkanrt.integration.actor.RtActorRenderTypeDefinition;
import top.ceroxe.mcvulkanrt.integration.actor.RtActorSpriteDefinition;
import top.ceroxe.mcvulkanrt.integration.asset.RtAssetResourceCatalog;
import top.ceroxe.mcvulkanrt.integration.snapshot.MinecraftSnapshotSource;
import top.ceroxe.mcvulkanrt.integration.snapshot.RtSnapshotFactory;
import top.ceroxe.mcvulkanrt.integration.snapshot.RtSnapshotFactorySnapshot;
import top.ceroxe.mcvulkanrt.integration.scene.RtSceneApplyGateway;
import top.ceroxe.mcvulkanrt.integration.environment.RtFrameEnvironmentCapture;
import top.ceroxe.mcvulkanrt.integration.environment.RtFrameEnvironmentGateSnapshot;
import top.ceroxe.mcvulkanrt.integration.environment.RtFrameEnvironmentSnapshot;
import top.ceroxe.mcvulkanrt.integration.environment.RtFrameEnvironmentOwner;
import top.ceroxe.mcvulkanrt.integration.environment.RtFrameEnvironmentReporter;
import top.ceroxe.mcvulkanrt.integration.transientstate.RtTransientGateSnapshot;
import top.ceroxe.mcvulkanrt.integration.transientstate.RtTransientKind;
import top.ceroxe.mcvulkanrt.integration.transientstate.RtDebugGizmoPrimitiveKind;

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
    private final RtAssetCompilationPipeline assetPipeline;
    private final RtFrameEnvironmentOwner frameEnvironment;
    private final RtActorAuthorityBridge actorBridge;
    private final RtTransientAuthorityBridge transientBridge;
    private final McAuthorityEventConsumer consumer = this::accept;

    public McAuthorityObserverHub(RtSceneApplyGateway sceneGateway) {
        this(
                McAuthorityEventQueue.DEFAULT_CAPACITY,
                new RtAuthorityRegistry(new MinecraftAuthorityWorldView()),
                true,
                sceneGateway
        );
    }

    public McAuthorityObserverHub(int capacity) {
        this(capacity, null, false, null);
    }

    McAuthorityObserverHub(int capacity, RtAuthorityRegistry registry) {
        this(capacity, registry, false, null);
    }

    private McAuthorityObserverHub(
            int capacity,
            RtAuthorityRegistry registry,
            boolean installProductionSnapshots,
            RtSceneApplyGateway sceneGateway
    ) {
        this.queue = new McAuthorityEventQueue(capacity);
        this.audit = new McAuthorityObserverAudit();
        this.registry = registry;
        this.frameEnvironment = registry == null ? null : new RtFrameEnvironmentOwner();
        this.actorBridge = registry == null ? null : new RtActorAuthorityBridge(registry);
        this.transientBridge = registry == null ? null : new RtTransientAuthorityBridge();
        if (registry != null) {
            registry.installActorStateLifecycle(actorBridge::generationSuperseded);
        }
        if (installProductionSnapshots) {
            snapshotFactory = new RtSnapshotFactory(registry, new MinecraftSnapshotSource());
            RtSectionResidencyPolicy residency = RtSectionResidencyPolicy.enabled(registry);
            assetPipeline = new RtAssetCompilationPipeline(
                    registry, snapshotFactory, RtAssetResourceCatalog::current, null,
                    java.util.Objects.requireNonNull(sceneGateway, "sceneGateway"),
                    residency, frameEnvironment::latestSnapshot
            );
            actorBridge.installSceneAssembler(assetPipeline.sceneAssembler());
            transientBridge.installSceneAssembler(assetPipeline.sceneAssembler());
        } else {
            snapshotFactory = null;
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
        return maintain(
                MAX_DRAIN_PER_TICK,
                RtAuthorityRegistry.MAX_RECONCILIATION_WORK_PER_TICK,
                RtAuthorityRegistry.MAX_RECONCILIATION_NANOS_PER_TICK,
                RtAuthorityRegistry.MAX_CONTENT_WORK_PER_TICK,
                RtAuthorityRegistry.MAX_CONTENT_NANOS_PER_TICK,
                RtAuthorityRegistry.MAX_RETIREMENT_MAINTENANCE_PER_TICK,
                RtAssetCompilationPipeline.MAX_ADMISSION_NANOS_PER_TICK
        );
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
            registry.processPendingContentEvents(contentWork, contentNanos);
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

    RtAssetCompilationPipelineSnapshot assetPipelineSnapshot() {
        return assetPipeline == null ? null : assetPipeline.snapshot();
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

    void endActorFrame() {
        if (actorBridge != null) actorBridge.endFrame();
    }

    void abortActorFrame() {
        if (actorBridge != null) actorBridge.abortFrame();
    }

    boolean bindActorFrameResourceGeneration(long resourceGeneration) {
        return actorBridge != null && actorBridge.bindFrameResourceGeneration(resourceGeneration);
    }

    void bindDynamicFrameEnvironment(
            long environmentRevision,
            long levelEpoch,
            double cameraX,
            double cameraY,
            double cameraZ
    ) {
        if (actorBridge != null) {
            actorBridge.bindFrameEnvironment(
                    environmentRevision, levelEpoch, cameraX, cameraY, cameraZ
            );
        }
        if (transientBridge != null) {
            transientBridge.bindFrameEnvironment(
                    environmentRevision, levelEpoch, cameraX, cameraY, cameraZ
            );
        }
    }

    RtActorGateSnapshot actorStateSnapshot() {
        return actorBridge == null ? null : actorBridge.snapshot();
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
            int flags,
            Matrix4fc rootTransform,
            Matrix4fc decalTransform
    ) {
        return actorBridge == null ? -1 : actorBridge.beginModelSubmission(
                kind, ownerKey, resourceGeneration, modelId, renderTypeId, spriteId,
                occurrence, packedLight, overlay, tint, flags, rootTransform, decalTransform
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

    void recordTransient(RtTransientKind kind, int amount) {
        if (transientBridge != null) transientBridge.record(kind, amount);
    }

    void recordTransientParticle(
            boolean translucent, int atlasLocationHash,
            float x, float y, float z,
            float rotationX, float rotationY, float rotationZ, float rotationW,
            float scale, float u0, float u1, float v0, float v1,
            int argb, int packedLight
    ) {
        if (transientBridge != null) transientBridge.recordParticle(
                translucent, atlasLocationHash, x, y, z,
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
            double minX, double maxX, double minZ, double maxZ, int tint, double alpha
    ) {
        if (transientBridge != null) {
            transientBridge.recordWorldBorder(minX, maxX, minZ, maxZ, tint, alpha);
        }
    }

    void recordTransientFire(
            Matrix4fc transform, Quaternionfc rotation, float width, float height, int packedLight
    ) {
        if (transientBridge != null) {
            transientBridge.recordFire(transform, rotation, width, height, packedLight);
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

    void recordTransientMovingBlock(
            Matrix4fc transform, long blockPos, long seedPos, int blockStateId,
            int packedLight, int outlineColor,
            int grassTint, int foliageTint, int dryFoliageTint, int waterTint,
            float down, float up, float north, float south, float west, float east
    ) {
        if (transientBridge != null) transientBridge.recordMovingBlock(
                transform, blockPos, seedPos, blockStateId, packedLight, outlineColor,
                grassTint, foliageTint, dryFoliageTint, waterTint,
                down, up, north, south, west, east
        );
    }

    void recordTransientBlockBreaking(long blockPos, int blockStateId, int progress) {
        if (transientBridge != null) {
            transientBridge.recordBlockBreaking(blockPos, blockStateId, progress);
        }
    }

    void recordTransientBlockOutlineEdge(
            Matrix4fc transform,
            double x0, double y0, double z0,
            double x1, double y1, double z1,
            int color, float width, boolean afterTerrain
    ) {
        if (transientBridge != null) transientBridge.recordBlockOutlineEdge(
                transform, x0, y0, z0, x1, y1, z1, color, width, afterTerrain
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

    void markTransientStateFailure() {
        if (transientBridge != null) transientBridge.markFailure();
    }

    long acceptedSceneRevision() {
        return assetPipeline == null ? -1L : assetPipeline.acceptedSceneRevision();
    }

    long acceptedDynamicEnvironmentRevision() {
        return assetPipeline == null ? 0L : assetPipeline.acceptedDynamicEnvironmentRevision();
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
                    actorBridge.applyLevelTransition(
                            secondary, registry.levelEpoch(), registry.levelActive()
                    );
                    transientBridge.applyLevelTransition(
                            secondary, registry.levelEpoch(), registry.levelActive()
                    );
                } else {
                    frameEnvironment.markExternalFailure(null);
                    actorBridge.markFailure(null);
                    transientBridge.markFailure();
                }
            }
        }
    }

}
