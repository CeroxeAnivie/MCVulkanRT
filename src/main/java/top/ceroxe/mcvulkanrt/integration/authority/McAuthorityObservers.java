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
import top.ceroxe.mcvulkanrt.integration.snapshot.RtSnapshotFactory;
import top.ceroxe.mcvulkanrt.integration.snapshot.RtSnapshotFactorySnapshot;
import top.ceroxe.mcvulkanrt.integration.snapshot.RtSnapshotReporter;
import top.ceroxe.mcvulkanrt.integration.scene.RtSceneApplyGateway;
import top.ceroxe.mcvulkanrt.integration.environment.RtFrameEnvironmentCapture;
import top.ceroxe.mcvulkanrt.integration.environment.RtFrameEnvironmentGateSnapshot;
import top.ceroxe.mcvulkanrt.integration.environment.RtFrameEnvironmentSnapshot;
import top.ceroxe.mcvulkanrt.integration.scene.RtSceneGateSnapshot;
import top.ceroxe.mcvulkanrt.integration.scene.RtSceneReporter;
import top.ceroxe.mcvulkanrt.integration.release.RtReplacementReadinessSnapshot;
import top.ceroxe.mcvulkanrt.integration.transientstate.RtTransientGateSnapshot;
import top.ceroxe.mcvulkanrt.integration.transientstate.RtTransientKind;
import top.ceroxe.mcvulkanrt.integration.transientstate.RtDebugGizmoPrimitiveKind;
import top.ceroxe.mcvulkanrt.integration.transientstate.RtFramePrimitivePublication;
import top.ceroxe.mcvulkanrt.integration.transientstate.RtTransientSceneDelta;

import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Process-wide primitive facade used by Fabric callbacks and narrow Mixins.
 *
 * <p>Mixin classes never receive the hub and therefore cannot retain Minecraft objects. If an
 * event arrives before Fabric initialization, it is counted and makes the gate fail after the
 * hub is installed instead of crashing the client or silently pretending that the event existed.</p>
 */
public final class McAuthorityObservers {
    public static final long UNUSED = Long.MIN_VALUE;

    private static final AtomicReference<McAuthorityObserverHub> ACTIVE = new AtomicReference<>();
    private static final AtomicLong EARLY_EVENTS = new AtomicLong();
    private static final AtomicLong LEVEL_TRANSITION_CLOCK = new AtomicLong();

    private McAuthorityObservers() {
    }

    public static McAuthorityObserverHub activateProduction(RtSceneApplyGateway sceneGateway) {
        McAuthorityObserverHub hub = new McAuthorityObserverHub(sceneGateway);
        return activate(hub);
    }

    public static McAuthorityObserverHub activateObserverOnly() {
        return activate(new McAuthorityObserverHub(McAuthorityEventQueue.DEFAULT_CAPACITY));
    }

    public static McAuthorityObserverHub activateRegistryOnly() {
        return activate(McAuthorityObserverHub.registryOnly(McAuthorityEventQueue.DEFAULT_CAPACITY));
    }

    public static McAuthorityObserverHub activateContentDependencyOnly() {
        return activate(McAuthorityObserverHub.contentDependencyOnly(
                McAuthorityEventQueue.DEFAULT_CAPACITY));
    }

    public static McAuthorityObserverHub activateSnapshotOnly() {
        return activate(McAuthorityObserverHub.snapshotOnly(
                McAuthorityEventQueue.DEFAULT_CAPACITY));
    }

    /** Installs G6 resource and frame-environment owners without legacy actor/transient state. */
    public static McAuthorityObserverHub activateCaptureFirstDynamic() {
        return activate(McAuthorityObserverHub.captureFirstDynamic(
                McAuthorityEventQueue.DEFAULT_CAPACITY));
    }

    private static McAuthorityObserverHub activate(McAuthorityObserverHub hub) {
        if (!ACTIVE.compareAndSet(null, hub)) {
            throw new IllegalStateException("Minecraft authority observers were initialized twice");
        }
        long earlyEvents = EARLY_EVENTS.getAndSet(0L);
        if (earlyEvents != 0L) hub.markExternalFailures(earlyEvents);
        return hub;
    }

    public static int drainAtClientTick() {
        McAuthorityObserverHub hub = ACTIVE.getAcquire();
        if (hub == null) return 0;
        int drained = hub.drainAvailableBounded();
        if (drained > 0) {
            McAuthorityObserverReporter.reportAfterDrain(hub);
        }
        if (hub.registryInstalled()) {
            RtAuthorityRegistryReporter.reportAfterDrain(hub.registry());
        }
        if (hub.contentDependencyInstalled()) {
            RtContentDependencyReporter.reportAfterDrain(hub.registry());
        }
        if (hub.snapshotFactoryInstalled()) {
            RtSnapshotFactorySnapshot factory = hub.snapshotFactorySnapshot();
            RtSnapshotCaptureAuditSnapshot captureAudit = hub.snapshotCaptureAuditSnapshot();
            RtSnapshotReporter.reportAfterTick(
                    factory, captureAudit != null && captureAudit.targetReached()
            );
            RtSnapshotCaptureAuditReporter.reportAfterTick(
                    captureAudit, factory
            );
        }
        if (!hub.assetCompilationInstalled()) return drained;
        RtAssetCompilationPipelineSnapshot pipeline = hub.assetPipelineSnapshot();
        hub.observeReplacementReadiness(pipeline);
        RtAssetCompilerReporter.reportAfterTick(pipeline);
        // The G7 and G8 reporters observe the same immutable point in this client tick. Reusing
        // it avoids constructing a second full pipeline/compiler/scene snapshot on every frame.
        if (hub.downstreamOwnersInstalled()) {
            RtSceneReporter.reportAfterTick(pipeline == null ? null : pipeline.scene());
        }
        return drained;
    }

    /** Reporter-free bounded maintenance at the render extraction owner boundary. */
    public static void maintainAtRenderFrame() {
        McAuthorityObserverHub hub = ACTIVE.getAcquire();
        if (hub != null) hub.maintainAtRenderFrame();
    }

    public static McAuthorityObserverSnapshot snapshot() {
        McAuthorityObserverHub hub = ACTIVE.getAcquire();
        return hub == null ? null : hub.snapshot();
    }

    public static RtAuthorityRegistrySnapshot registrySnapshot() {
        McAuthorityObserverHub hub = ACTIVE.getAcquire();
        return hub == null ? null : hub.registrySnapshot();
    }

    public static RtContentTrackerSnapshot contentSnapshot() {
        McAuthorityObserverHub hub = ACTIVE.getAcquire();
        return hub == null ? null : hub.contentSnapshot();
    }

    /** Client-thread G5 entry for the later G6 adapter; callers must honor non-blocking results. */
    public static RtSnapshotFactory snapshotFactory() {
        McAuthorityObserverHub hub = ACTIVE.getAcquire();
        return hub == null ? null : hub.snapshotFactory();
    }

    public static RtSnapshotFactorySnapshot snapshotFactorySnapshot() {
        McAuthorityObserverHub hub = ACTIVE.getAcquire();
        return hub == null ? null : hub.snapshotFactorySnapshot();
    }

    public static RtSnapshotCaptureAuditSnapshot snapshotCaptureAuditSnapshot() {
        McAuthorityObserverHub hub = ACTIVE.getAcquire();
        return hub == null ? null : hub.snapshotCaptureAuditSnapshot();
    }

    public static RtAssetCompilationPipelineSnapshot assetPipelineSnapshot() {
        McAuthorityObserverHub hub = ACTIVE.getAcquire();
        return hub == null ? null : hub.assetPipelineSnapshot();
    }

    public static RtSceneGateSnapshot sceneSnapshot() {
        RtAssetCompilationPipelineSnapshot pipeline = assetPipelineSnapshot();
        return pipeline == null ? null : pipeline.scene();
    }

    public static RtReplacementReadinessSnapshot replacementReadinessSnapshot() {
        McAuthorityObserverHub hub = ACTIVE.getAcquire();
        return hub == null ? null : hub.replacementReadinessSnapshot();
    }

    public static boolean frameReplacementReady() {
        RtReplacementReadinessSnapshot snapshot = replacementReadinessSnapshot();
        return snapshot != null && snapshot.ready();
    }

    public static RtFrameEnvironmentCapture beginFrameEnvironmentCapture() {
        McAuthorityObserverHub hub = ACTIVE.getAcquire();
        return hub == null ? null : hub.beginFrameEnvironmentCapture();
    }

    public static RtFrameEnvironmentGateSnapshot frameEnvironmentSnapshot() {
        McAuthorityObserverHub hub = ACTIVE.getAcquire();
        return hub == null ? null : hub.frameEnvironmentSnapshot();
    }

    public static RtFrameEnvironmentSnapshot latestFrameEnvironmentSnapshot() {
        McAuthorityObserverHub hub = ACTIVE.getAcquire();
        return hub == null ? null : hub.latestFrameEnvironmentSnapshot();
    }

    public static void reportFrameEnvironmentAfterCapture() {
        McAuthorityObserverHub hub = ACTIVE.getAcquire();
        if (hub != null) hub.reportFrameEnvironmentAfterCapture();
    }

    public static void markFrameEnvironmentFailure(Throwable failure) {
        McAuthorityObserverHub hub = ACTIVE.getAcquire();
        if (hub == null) {
            EARLY_EVENTS.incrementAndGet();
        } else {
            hub.markFrameEnvironmentFailure(failure);
        }
    }

    public static boolean beginActorFrame() {
        McAuthorityObserverHub hub = ACTIVE.getAcquire();
        return hub != null && hub.beginActorFrame();
    }

    public static boolean beginActorFrame(
            RtActorDirectionalLightingProfile directionalLightingProfile
    ) {
        McAuthorityObserverHub hub = ACTIVE.getAcquire();
        return hub != null && hub.beginActorFrame(directionalLightingProfile);
    }

    public static void endActorFrame() {
        McAuthorityObserverHub hub = ACTIVE.getAcquire();
        if (hub != null) hub.endActorFrame();
    }

    public static void abortActorFrame() {
        McAuthorityObserverHub hub = ACTIVE.getAcquire();
        if (hub != null) hub.abortActorFrame();
    }

    public static boolean bindActorFrameResourceGeneration(long resourceGeneration) {
        McAuthorityObserverHub hub = ACTIVE.getAcquire();
        return hub != null && hub.bindActorFrameResourceGeneration(resourceGeneration);
    }

    public static boolean bindDynamicFrameEnvironment(
            long environmentRevision,
            long levelEpoch,
            double cameraX,
            double cameraY,
            double cameraZ
    ) {
        McAuthorityObserverHub hub = ACTIVE.getAcquire();
        return hub != null && hub.bindDynamicFrameEnvironment(
                environmentRevision, levelEpoch, cameraX, cameraY, cameraZ
        );
    }

    public static RtActorGateSnapshot actorStateSnapshot() {
        McAuthorityObserverHub hub = ACTIVE.getAcquire();
        return hub == null ? null : hub.actorStateSnapshot();
    }

    /** Render-thread scope state used to bind environment data only to an admitted dynamic frame. */
    public static boolean actorFrameOpen() {
        RtActorGateSnapshot snapshot = actorStateSnapshot();
        return snapshot != null && snapshot.frameOpen();
    }

    public static RtActorSceneDelta actorCurrentDelta() {
        McAuthorityObserverHub hub = ACTIVE.getAcquire();
        return hub == null ? null : hub.actorCurrentDelta();
    }

    public static RtActorSceneDelta actorPreparedDelta() {
        McAuthorityObserverHub hub = ACTIVE.getAcquire();
        return hub == null ? null : hub.actorPreparedDelta();
    }

    public static boolean acceptActorPrepared(long environmentRevision) {
        McAuthorityObserverHub hub = ACTIVE.getAcquire();
        return hub != null && hub.acceptActorPrepared(environmentRevision);
    }

    public static boolean canAcceptActorPrepared(long environmentRevision) {
        McAuthorityObserverHub hub = ACTIVE.getAcquire();
        return hub != null && hub.canAcceptActorPrepared(environmentRevision);
    }

    public static void captureEntityCommon(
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
        McAuthorityObserverHub hub = ACTIVE.getAcquire();
        if (hub != null) {
            hub.captureEntityCommon(
                    entityId, typeId, uuidMost, uuidLeast, sectionKey,
                    x, y, z, yaw, pitch, minX, minY, minZ, maxX, maxY, maxZ, packedLight
            );
        }
    }

    public static void captureVisibleEntity(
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
        McAuthorityObserverHub hub = ACTIVE.getAcquire();
        if (hub != null) {
            hub.captureVisibleEntity(
                    entityId, typeId, uuidMost, uuidLeast, sectionKey,
                    x, y, z, yaw, pitch, minX, minY, minZ, maxX, maxY, maxZ,
                    ageInTicks,
                    width, height, eyeHeight, distanceToCameraSq, packedLight,
                    outlineColor, renderFlags, leashCount, shadowPieceCount,
                    renderStateClassId
            );
        }
    }

    public static void captureVisibleBlockEntity(
            long blockPos,
            int typeId,
            int blockStateId,
            int packedLight,
            int breakingProgress,
            int renderStateClassId,
            boolean globallyRendered
    ) {
        McAuthorityObserverHub hub = ACTIVE.getAcquire();
        if (hub != null) {
            hub.captureVisibleBlockEntity(
                    blockPos, typeId, blockStateId, packedLight, breakingProgress,
                    renderStateClassId, globallyRendered
            );
        }
    }

    public static boolean registerActorModelAsset(RtActorModelAssetDefinition definition) {
        McAuthorityObserverHub hub = ACTIVE.getAcquire();
        return hub != null && hub.registerActorModelAsset(definition);
    }

    public static boolean registerActorRenderType(RtActorRenderTypeDefinition definition) {
        McAuthorityObserverHub hub = ACTIVE.getAcquire();
        return hub != null && hub.registerActorRenderType(definition);
    }

    public static boolean registerActorSprite(RtActorSpriteDefinition definition) {
        McAuthorityObserverHub hub = ACTIVE.getAcquire();
        return hub != null && hub.registerActorSprite(definition);
    }

    public static int beginActorModelSubmission(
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
        McAuthorityObserverHub hub = ACTIVE.getAcquire();
        return hub == null ? -1 : hub.beginActorModelSubmission(
                kind, ownerKey, resourceGeneration, modelId, renderTypeId, spriteId,
                occurrence, packedLight, overlay, tint, outlineColor, flags,
                rootTransform, textureTransform, decalTransform
        );
    }

    public static void captureActorModelPart(
            int submissionIndex,
            long resourceGeneration,
            int assetId,
            Matrix4fc transform
    ) {
        McAuthorityObserverHub hub = ACTIVE.getAcquire();
        if (hub != null) {
            hub.captureActorModelPart(
                    submissionIndex, resourceGeneration, assetId, transform
            );
        }
    }

    public static void markActorStateFailure(Throwable failure) {
        McAuthorityObserverHub hub = ACTIVE.getAcquire();
        if (hub == null) {
            EARLY_EVENTS.incrementAndGet();
        } else {
            hub.markActorStateFailure(failure);
        }
    }

    public static boolean beginTransientFrame() {
        McAuthorityObserverHub hub = ACTIVE.getAcquire();
        return hub != null && hub.beginTransientFrame();
    }

    public static void beginTransientFramePayload(double cameraX, double cameraY, double cameraZ) {
        McAuthorityObserverHub hub = ACTIVE.getAcquire();
        if (hub != null) hub.beginTransientFramePayload(cameraX, cameraY, cameraZ);
    }

    public static boolean bindTransientFrameResourceGeneration(long resourceGeneration) {
        McAuthorityObserverHub hub = ACTIVE.getAcquire();
        return hub != null && hub.bindTransientFrameResourceGeneration(resourceGeneration);
    }

    public static void recordTransient(RtTransientKind kind, int amount) {
        McAuthorityObserverHub hub = ACTIVE.getAcquire();
        if (hub != null) hub.recordTransient(kind, amount);
    }

    public static void recordTransientParticle(
            boolean translucent, int spriteId,
            float x, float y, float z,
            float rotationX, float rotationY, float rotationZ, float rotationW,
            float scale, float u0, float u1, float v0, float v1,
            int argb, int packedLight
    ) {
        McAuthorityObserverHub hub = ACTIVE.getAcquire();
        if (hub != null) hub.recordTransientParticle(
                translucent, spriteId, x, y, z,
                rotationX, rotationY, rotationZ, rotationW,
                scale, u0, u1, v0, v1, argb, packedLight
        );
    }

    public static void recordTransientWeatherColumn(
            boolean snow, int x, int z, int bottomY, int topY,
            float uOffset, float vOffset, int packedLight, float intensity, int radius
    ) {
        McAuthorityObserverHub hub = ACTIVE.getAcquire();
        if (hub != null) hub.recordTransientWeatherColumn(
                snow, x, z, bottomY, topY, uOffset, vOffset, packedLight, intensity, radius
        );
    }

    public static void recordTransientWorldBorder(
            double minX, double maxX, double minZ, double maxZ,
            int tint, double alpha, double renderDistance, float depthFar, float textureOffset
    ) {
        McAuthorityObserverHub hub = ACTIVE.getAcquire();
        if (hub != null) hub.recordTransientWorldBorder(
                minX, maxX, minZ, maxZ, tint, alpha,
                renderDistance, depthFar, textureOffset
        );
    }

    public static void recordTransientFire(
            Matrix4fc transform, Matrix3fc normalTransform, Quaternionfc rotation,
            float width, float height, int packedLight
    ) {
        McAuthorityObserverHub hub = ACTIVE.getAcquire();
        if (hub != null) {
            hub.recordTransientFire(
                    transform, normalTransform, rotation, width, height, packedLight
            );
        }
    }

    public static void recordTransientLeash(
            Matrix4fc transform,
            double offsetX, double offsetY, double offsetZ,
            double startX, double startY, double startZ,
            double endX, double endY, double endZ,
            int startBlockLight, int endBlockLight, int startSkyLight, int endSkyLight,
            boolean slack
    ) {
        McAuthorityObserverHub hub = ACTIVE.getAcquire();
        if (hub != null) hub.recordTransientLeash(
                transform, offsetX, offsetY, offsetZ, startX, startY, startZ,
                endX, endY, endZ, startBlockLight, endBlockLight,
                startSkyLight, endSkyLight, slack
        );
    }

    public static void recordTransientShadowPiece(
            Matrix4fc transform, float radius,
            float relativeX, float relativeY, float relativeZ,
            double minX, double minY, double minZ,
            double maxX, double maxY, double maxZ, float alpha
    ) {
        McAuthorityObserverHub hub = ACTIVE.getAcquire();
        if (hub != null) hub.recordTransientShadowPiece(
                transform, radius, relativeX, relativeY, relativeZ,
                minX, minY, minZ, maxX, maxY, maxZ, alpha
        );
    }

    public static boolean beginTransientMovingBlock(
            RtMovingBlockOwnerKind ownerKind,
            long ownerKey,
            long blockPos,
            long seedPos,
            int blockStateId,
            Matrix4fc transform
    ) {
        McAuthorityObserverHub hub = ACTIVE.getAcquire();
        return hub != null && hub.beginTransientMovingBlock(
                ownerKind, ownerKey, blockPos, seedPos, blockStateId, transform
        );
    }

    public static boolean recordTransientMovingBlockQuad(RtMovingBlockQuadScratch quad) {
        McAuthorityObserverHub hub = ACTIVE.getAcquire();
        return hub != null && hub.recordTransientMovingBlockQuad(quad);
    }

    public static void endTransientMovingBlock(boolean commit) {
        McAuthorityObserverHub hub = ACTIVE.getAcquire();
        if (hub != null) hub.endTransientMovingBlock(commit);
    }

    public static void recordTransientBlockBreaking(
            long blockPos, long modelSeed, int blockStateId, int progress,
            float offsetX, float offsetY, float offsetZ
    ) {
        McAuthorityObserverHub hub = ACTIVE.getAcquire();
        if (hub != null) hub.recordTransientBlockBreaking(
                blockPos, modelSeed, blockStateId, progress, offsetX, offsetY, offsetZ
        );
    }

    public static void recordTransientBlockOutlineEdge(
            Matrix4fc transform,
            double x0, double y0, double z0,
            double x1, double y1, double z1,
            int color, float width, RtOutlineRenderStyle style, boolean afterTerrain
    ) {
        McAuthorityObserverHub hub = ACTIVE.getAcquire();
        if (hub != null) hub.recordTransientBlockOutlineEdge(
                transform, x0, y0, z0, x1, y1, z1, color, width, style, afterTerrain
        );
    }

    public static void recordTransientEntityOutline(int entityId, int color) {
        McAuthorityObserverHub hub = ACTIVE.getAcquire();
        if (hub != null) hub.recordTransientEntityOutline(entityId, color);
    }

    public static boolean beginTransientNameTag(
            Matrix4fc transform, Quaternionfc cameraOrientation,
            int entityId, double attachmentX, double attachmentY, double attachmentZ,
            int offset, boolean seeThrough, int packedLight, int backgroundColor
    ) {
        McAuthorityObserverHub hub = ACTIVE.getAcquire();
        return hub != null && hub.beginTransientNameTag(
                transform, cameraOrientation, entityId,
                attachmentX, attachmentY, attachmentZ,
                offset, seeThrough, packedLight, backgroundColor
        );
    }

    public static boolean recordTransientNameTagGlyph(
            int codepoint, int textColor, int shadowColor, int fontHash, int styleFlags
    ) {
        McAuthorityObserverHub hub = ACTIVE.getAcquire();
        return hub != null && hub.recordTransientNameTagGlyph(
                codepoint, textColor, shadowColor, fontHash, styleFlags
        );
    }

    public static void endTransientNameTag(boolean commit) {
        McAuthorityObserverHub hub = ACTIVE.getAcquire();
        if (hub != null) hub.endTransientNameTag(commit);
    }

    public static boolean beginTransientDebugGizmo(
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
        McAuthorityObserverHub hub = ACTIVE.getAcquire();
        return hub != null && hub.beginTransientDebugGizmo(
                kind, opaque, onTop, color, scalar,
                leftAdjustmentPresent, leftAdjustment, vertexCount, glyphCount
        );
    }

    public static boolean recordTransientDebugGizmoVertex(double x, double y, double z) {
        McAuthorityObserverHub hub = ACTIVE.getAcquire();
        return hub != null && hub.recordTransientDebugGizmoVertex(x, y, z);
    }

    public static boolean recordTransientDebugGizmoCodepoint(int codepoint) {
        McAuthorityObserverHub hub = ACTIVE.getAcquire();
        return hub != null && hub.recordTransientDebugGizmoCodepoint(codepoint);
    }

    public static void endTransientDebugGizmo(boolean commit) {
        McAuthorityObserverHub hub = ACTIVE.getAcquire();
        if (hub != null) hub.endTransientDebugGizmo(commit);
    }

    public static void endTransientFrame() {
        McAuthorityObserverHub hub = ACTIVE.getAcquire();
        if (hub != null) hub.endTransientFrame();
    }

    public static void abortTransientFrame() {
        McAuthorityObserverHub hub = ACTIVE.getAcquire();
        if (hub != null) hub.abortTransientFrame();
    }

    public static RtTransientGateSnapshot transientStateSnapshot() {
        McAuthorityObserverHub hub = ACTIVE.getAcquire();
        return hub == null ? null : hub.transientStateSnapshot();
    }

    /** Render-thread scope state used to keep actor and transient admission atomic. */
    public static boolean transientFrameOpen() {
        RtTransientGateSnapshot snapshot = transientStateSnapshot();
        return snapshot != null && snapshot.frameOpen();
    }

    public static RtTransientSceneDelta transientCurrentDelta() {
        McAuthorityObserverHub hub = ACTIVE.getAcquire();
        return hub == null ? null : hub.transientCurrentDelta();
    }

    public static RtTransientSceneDelta transientPreparedDelta() {
        McAuthorityObserverHub hub = ACTIVE.getAcquire();
        return hub == null ? null : hub.transientPreparedDelta();
    }

    public static boolean acceptTransientPrepared(long environmentRevision) {
        McAuthorityObserverHub hub = ACTIVE.getAcquire();
        return hub != null && hub.acceptTransientPrepared(environmentRevision);
    }

    public static boolean canAcceptTransientPrepared(long environmentRevision) {
        McAuthorityObserverHub hub = ACTIVE.getAcquire();
        return hub != null && hub.canAcceptTransientPrepared(environmentRevision);
    }

    public static boolean canAcceptTransientPreparedAndPinFramePrimitivePublication(
            long environmentRevision
    ) {
        McAuthorityObserverHub hub = ACTIVE.getAcquire();
        return hub != null
                && hub.canAcceptTransientPreparedAndPinFramePrimitivePublication(
                environmentRevision);
    }

    public static boolean acceptTransientPreparedAndPinFramePrimitivePublication(
            long environmentRevision
    ) {
        McAuthorityObserverHub hub = ACTIVE.getAcquire();
        return hub != null
                && hub.acceptTransientPreparedAndPinFramePrimitivePublication(
                environmentRevision);
    }

    public static boolean pinAcceptedFramePrimitivePublication(long environmentRevision) {
        McAuthorityObserverHub hub = ACTIVE.getAcquire();
        return hub != null && hub.pinAcceptedFramePrimitivePublication(environmentRevision);
    }

    public static RtFramePrimitivePublication framePrimitivePublication(long environmentRevision) {
        McAuthorityObserverHub hub = ACTIVE.getAcquire();
        return hub == null ? null : hub.framePrimitivePublication(environmentRevision);
    }

    public static void framePrimitiveSubmitted(long publicationId) {
        McAuthorityObserverHub hub = ACTIVE.getAcquire();
        if (hub != null) hub.framePrimitiveSubmitted(publicationId);
    }

    public static void framePrimitiveDiscarded(long publicationId) {
        McAuthorityObserverHub hub = ACTIVE.getAcquire();
        if (hub != null) hub.framePrimitiveDiscarded(publicationId);
    }

    public static void markTransientStateFailure() {
        McAuthorityObserverHub hub = ACTIVE.getAcquire();
        if (hub == null) {
            EARLY_EVENTS.incrementAndGet();
        } else {
            hub.markTransientStateFailure();
        }
    }

    public static long acceptedSceneRevision() {
        McAuthorityObserverHub hub = ACTIVE.getAcquire();
        return hub == null ? -1L : hub.acceptedSceneRevision();
    }

    public static long acceptedDynamicEnvironmentRevision() {
        McAuthorityObserverHub hub = ACTIVE.getAcquire();
        return hub == null ? 0L : hub.acceptedDynamicEnvironmentRevision();
    }

    public static long acceptedDynamicEnvironmentLevelEpoch() {
        McAuthorityObserverHub hub = ACTIVE.getAcquire();
        return hub == null ? 0L : hub.acceptedDynamicEnvironmentLevelEpoch();
    }

    public static long acceptedSceneResetCount() {
        McAuthorityObserverHub hub = ACTIVE.getAcquire();
        return hub == null ? 0L : hub.acceptedSceneResetCount();
    }

    public static boolean frameSemanticBlocked() {
        McAuthorityObserverHub hub = ACTIVE.getAcquire();
        return hub == null || hub.frameSemanticBlocked();
    }

    public static boolean frameGateFailed() {
        McAuthorityObserverHub hub = ACTIVE.getAcquire();
        return hub == null || hub.frameGateFailed();
    }

    public static void markInstallationFailure() {
        McAuthorityObserverHub hub = ACTIVE.getAcquire();
        if (hub == null) {
            EARLY_EVENTS.incrementAndGet();
        } else {
            hub.markExternalFailure();
        }
    }

    static void drainAndResetForShutdown() {
        McAuthorityObserverHub hub = ACTIVE.getAcquire();
        if (hub != null) hub.drainAndResetForShutdown();
    }

    static void drainAndResetForShutdownFromHook() {
        McAuthorityObserverHub hub = ACTIVE.getAcquire();
        if (hub != null) hub.drainAndResetForShutdownFromHook();
    }

    public static void reportFinal() {
        McAuthorityObserverHub hub = ACTIVE.getAcquire();
        if (hub != null && hub.registryInstalled()) {
            RtAuthorityRegistryReporter.reportFinal(hub.registrySnapshot());
        }
        McAuthorityObserverReporter.reportFinal();
    }

    public static void reportFinalFromShutdownHook() {
        McAuthorityObserverReporter.reportFinalFromShutdownHook();
    }

    static McAuthorityObserverHub activeHub() {
        return ACTIVE.getAcquire();
    }

    public static void emit(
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
        if (type == McAuthorityEventType.LEVEL_CHANGED) {
            emitLevelChanged(flags);
            return;
        }
        McAuthorityObserverHub hub = ACTIVE.getAcquire();
        if (hub == null) {
            EARLY_EVENTS.incrementAndGet();
            return;
        }
        hub.observe(
                type, flags, subject, secondary,
                payload0, payload1, payload2, payload3, payload4, payload5
        );
    }

    public static void emitLevelChanged(int flags) {
        long transitionToken = LEVEL_TRANSITION_CLOCK.incrementAndGet();
        if (transitionToken <= 0L) {
            markInstallationFailure();
            return;
        }
        McAuthorityObserverHub hub = ACTIVE.getAcquire();
        if (hub == null) {
            EARLY_EVENTS.incrementAndGet();
            return;
        }
        hub.observeLevelChanged(flags, transitionToken);
    }
}
