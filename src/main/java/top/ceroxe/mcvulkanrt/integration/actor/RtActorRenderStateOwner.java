package top.ceroxe.mcvulkanrt.integration.actor;

import org.joml.Matrix4fc;

import top.ceroxe.mcvulkanrt.integration.authority.RtAuthorityRecordKind;
import top.ceroxe.mcvulkanrt.integration.authority.RtAuthorityRecordState;
import top.ceroxe.mcvulkanrt.integration.authority.RtAuthorityRecordView;

/**
 * G11 actor-state owner. G3 records own membership; this owner only adds generation-stamped
 * common and visible render state without allowing visibility to create or retire an actor.
 */
public final class RtActorRenderStateOwner {
    private static final long UNBOUND_THREAD = -1L;

    private final RtEntityFrameStateTable entities = new RtEntityFrameStateTable();
    private final RtBlockEntityFrameStateTable blockEntities = new RtBlockEntityFrameStateTable();
    private final RtActorModelAssetCatalog modelAssets = new RtActorModelAssetCatalog();
    private final RtActorMaterialCatalog modelMaterials = new RtActorMaterialCatalog();
    private final RtActorModelFramePayload modelPayload = new RtActorModelFramePayload();
    private final RtActorPublishedFrame publishedFrame = new RtActorPublishedFrame();
    private RtActorFrameSink frameSink;

    private volatile long observedTransitionToken;
    private volatile long appliedTransitionToken;
    private volatile long levelEpoch;
    private volatile long ownerThreadId = UNBOUND_THREAD;
    private volatile RtActorFailureCode firstFailureCode = RtActorFailureCode.NONE;
    private volatile String firstFailureType = "";
    private volatile boolean levelActive;
    private volatile boolean frameOpen;
    private volatile boolean closed;
    private volatile boolean gateFailed;

    private long framesStarted;
    private long framesPublished;
    private long entityTickUpdates;
    private long entityVisibleUpdates;
    private long blockEntityVisibleUpdates;
    private long membershipActivations;
    private long membershipRetirements;
    private long transitionPendingSkips;
    private long inactiveLevelSkips;
    private long membershipPendingSkips;
    private long staleGenerationSkips;
    private long invalidInputs;
    private long wrongThreadAccesses;
    private long reentrantFrames;
    private long abortedFrames;
    private long entityCapacityRejected;
    private long blockEntityCapacityRejected;
    private long frameSequence;
    private long modelSubmissionsTotal;
    private long modelPartsTotal;
    private long modelCapacityRejected;
    private long modelAbortedSubmissions;
    private long modelAbortedParts;
    private long modelFrameResourceGeneration;
    private long modelFrameEnvironmentRevision;
    private long modelFrameEnvironmentLevelEpoch;
    private double modelFrameCameraX;
    private double modelFrameCameraY;
    private double modelFrameCameraZ;
    private RtActorDirectionalLightingProfile modelFrameDirectionalLightingProfile =
            RtActorDirectionalLightingProfile.DEFAULT;
    private long modelFramesOffered;
    private long modelFrameBackpressure;
    private long modelFrameCausalitySkips;
    private long stateRevision;
    private int visibleEntitiesThisFrame;
    private int visibleBlockEntitiesThisFrame;

    public void observeLevelTransition(long token) {
        if (!enterOwnerThread()) return;
        if (closed) {
            fail(RtActorFailureCode.CLOSED_OWNER_ACCESS, "");
            return;
        }
        if (token <= 0L || token <= observedTransitionToken) {
            fail(RtActorFailureCode.INVALID_TRANSITION, "");
            return;
        }
        observedTransitionToken = token;
        if (frameOpen) {
            frameOpen = false;
            abortedFrames++;
        }
    }

    public void applyLevelTransition(long token, long epoch, boolean active) {
        if (!enterOwnerThread()) return;
        if (closed) {
            fail(RtActorFailureCode.CLOSED_OWNER_ACCESS, "");
            return;
        }
        if (token <= appliedTransitionToken || token > observedTransitionToken
                || epoch <= levelEpoch) {
            fail(RtActorFailureCode.INVALID_TRANSITION, "");
            return;
        }
        entities.clear();
        blockEntities.clear();
        levelEpoch = epoch;
        levelActive = active;
        appliedTransitionToken = token;
    }

    public void reconcileMembership(RtAuthorityRecordView view) {
        if (!enterOwnerThread() || closed || view == null) return;
        if (view.kind() != RtAuthorityRecordKind.ENTITY
                && view.kind() != RtAuthorityRecordKind.BLOCK_ENTITY) return;
        if (view.levelEpoch() != levelEpoch) {
            staleGenerationSkips++;
            return;
        }
        boolean active = view.state() == RtAuthorityRecordState.ACTIVE;
        boolean changed = view.kind() == RtAuthorityRecordKind.ENTITY
                ? entities.reconcile(view) : blockEntities.reconcile(view);
        if (active) {
            if (!changed) {
                if (view.kind() == RtAuthorityRecordKind.ENTITY) entityCapacityRejected++;
                else blockEntityCapacityRejected++;
                fail(RtActorFailureCode.CAPACITY_EXHAUSTED, "");
            } else {
                membershipActivations++;
            }
        } else if (changed) {
            membershipRetirements++;
        }
    }

    public boolean acceptsEntity(int entityId, long generation) {
        return generation > 0L && entities.accepts(entityId, generation);
    }

    public boolean acceptsBlockEntity(long blockPos, long generation) {
        return generation > 0L && blockEntities.accepts(blockPos, generation);
    }

    public void generationSuperseded(
            RtAuthorityRecordKind kind,
            long key,
            long retiredLevelEpoch,
            long retiredGeneration
    ) {
        if (!enterOwnerThread() || closed) return;
        boolean removed = switch (kind) {
            case ENTITY -> key >= 0L && key <= Integer.MAX_VALUE
                    && entities.retire((int) key, retiredLevelEpoch, retiredGeneration);
            case BLOCK_ENTITY -> blockEntities.retire(key, retiredLevelEpoch, retiredGeneration);
            default -> false;
        };
        if (removed) membershipRetirements++;
    }

    public boolean beginFrame() {
        return beginFrame(RtActorDirectionalLightingProfile.DEFAULT);
    }

    public boolean beginFrame(RtActorDirectionalLightingProfile directionalLightingProfile) {
        framesStarted++;
        if (!enterOwnerThread()) return false;
        if (closed) {
            fail(RtActorFailureCode.CLOSED_OWNER_ACCESS, "");
            return false;
        }
        if (frameOpen) {
            reentrantFrames++;
            fail(RtActorFailureCode.REENTRANT_FRAME, "");
            return false;
        }
        if (!currentTransition()) {
            transitionPendingSkips++;
            return false;
        }
        if (directionalLightingProfile == null) {
            invalidInputs++;
            fail(RtActorFailureCode.INVALID_INPUT, "directional-lighting-profile");
            return false;
        }
        if (!levelActive || levelEpoch <= 0L) {
            inactiveLevelSkips++;
            return false;
        }
        long nextFrame = frameSequence + 1L;
        if (nextFrame <= 0L) {
            fail(RtActorFailureCode.REVISION_EXHAUSTED, "");
            return false;
        }
        frameSequence = nextFrame;
        visibleEntitiesThisFrame = 0;
        visibleBlockEntitiesThisFrame = 0;
        modelPayload.beginFrame();
        modelFrameResourceGeneration = 0L;
        modelFrameEnvironmentRevision = 0L;
        modelFrameEnvironmentLevelEpoch = 0L;
        modelFrameCameraX = 0.0;
        modelFrameCameraY = 0.0;
        modelFrameCameraZ = 0.0;
        modelFrameDirectionalLightingProfile = directionalLightingProfile;
        frameOpen = true;
        return true;
    }

    public boolean endFrame() {
        if (!enterOwnerThread()) return false;
        if (!frameOpen) return false;
        if (!currentTransition() || !levelActive) {
            frameOpen = false;
            abortedFrames++;
            return false;
        }
        frameOpen = false;
        modelSubmissionsTotal = addMetric(
                modelSubmissionsTotal, modelPayload.submissionCount(), "model-submissions"
        );
        modelPartsTotal = addMetric(modelPartsTotal, modelPayload.partCount(), "model-parts");
        if (frameSink != null && modelFrameResourceGeneration > 0L
                && modelFrameEnvironmentRevision > 0L) {
            modelFramesOffered = addMetric(modelFramesOffered, 1L, "model-frames-offered");
            publishedFrame.open(
                    frameSequence, modelFrameResourceGeneration,
                    modelFrameEnvironmentRevision, modelFrameEnvironmentLevelEpoch,
                    modelFrameCameraX, modelFrameCameraY, modelFrameCameraZ,
                    modelFrameDirectionalLightingProfile,
                    modelAssets, modelMaterials, modelPayload
            );
            try {
                if (!frameSink.publish(publishedFrame)) {
                    modelFrameBackpressure = addMetric(
                            modelFrameBackpressure, 1L, "model-frame-backpressure"
                    );
                }
            } catch (Exception failure) {
                fail(RtActorFailureCode.EXTERNAL_FAILURE, failure.getClass().getName());
            } finally {
                publishedFrame.closeBorrow();
            }
        } else if (frameSink != null) {
            modelFrameCausalitySkips = addMetric(
                    modelFrameCausalitySkips, 1L, "model-frame-causality-skips"
            );
        }
        framesPublished++;
        return true;
    }

    public void installFrameSink(RtActorFrameSink sink) {
        if (!enterOwnerThread() || closed || frameOpen || frameSink != null || sink == null) {
            fail(RtActorFailureCode.INVALID_INPUT, "frame-sink");
            return;
        }
        frameSink = sink;
    }

    /**
     * Binds the active Minecraft resource generation even when the frame contains no models.
     * Empty publications are semantically required so the scene compiler can retire instances
     * that disappeared since the previous frame without confusing invisibility with membership.
     */
    public boolean bindFrameResourceGeneration(long resourceGeneration) {
        if (!enterOwnerThread() || !frameOpen) return false;
        if (!bindModelResourceGeneration(resourceGeneration)) {
            invalidInputs++;
            fail(RtActorFailureCode.RESOURCE_GENERATION_MISMATCH, "frame-resource-generation");
            return false;
        }
        return true;
    }

    /** Binds the exact environment publication used by this still-open actor frame. */
    public boolean bindFrameEnvironment(
            long environmentRevision,
            long environmentLevelEpoch,
            double cameraX,
            double cameraY,
            double cameraZ
    ) {
        if (!enterOwnerThread() || !frameOpen) return false;
        if (environmentRevision <= 0L || environmentLevelEpoch != levelEpoch
                || modelFrameEnvironmentRevision != 0L
                || !Double.isFinite(cameraX) || !Double.isFinite(cameraY)
                || !Double.isFinite(cameraZ)) {
            invalidInputs++;
            fail(RtActorFailureCode.INVALID_INPUT, "frame-environment");
            return false;
        }
        modelFrameEnvironmentRevision = environmentRevision;
        modelFrameEnvironmentLevelEpoch = environmentLevelEpoch;
        modelFrameCameraX = cameraX;
        modelFrameCameraY = cameraY;
        modelFrameCameraZ = cameraZ;
        return true;
    }

    public void abortFrame() {
        if (!enterOwnerThread() || !frameOpen) return;
        frameOpen = false;
        modelAbortedSubmissions = addMetric(
                modelAbortedSubmissions, modelPayload.submissionCount(),
                "model-aborted-submissions"
        );
        modelAbortedParts = addMetric(
                modelAbortedParts, modelPayload.partCount(), "model-aborted-parts"
        );
        modelPayload.abortFrame();
        modelFrameResourceGeneration = 0L;
        modelFrameEnvironmentRevision = 0L;
        modelFrameEnvironmentLevelEpoch = 0L;
        modelFrameDirectionalLightingProfile = RtActorDirectionalLightingProfile.DEFAULT;
        abortedFrames++;
    }

    public boolean registerModelAsset(RtActorModelAssetDefinition definition) {
        if (!enterOwnerThread() || !frameOpen) return false;
        if (definition == null || !bindModelResourceGeneration(definition.resourceGeneration())) {
            invalidInputs++;
            fail(RtActorFailureCode.RESOURCE_GENERATION_MISMATCH, "model-asset");
            return false;
        }
        try {
            boolean accepted = modelAssets.register(definition);
            if (!accepted) staleGenerationSkips++;
            return accepted;
        } catch (IllegalArgumentException failure) {
            invalidInputs++;
            fail(RtActorFailureCode.ASSET_IDENTITY_CONFLICT, failure.getClass().getName());
            return false;
        } catch (IllegalStateException failure) {
            invalidInputs++;
            fail(RtActorFailureCode.CAPACITY_EXHAUSTED, failure.getClass().getName());
            return false;
        }
    }

    public boolean registerRenderType(RtActorRenderTypeDefinition definition) {
        if (!enterOwnerThread() || !frameOpen) return false;
        if (definition == null || !bindModelResourceGeneration(definition.resourceGeneration())) {
            invalidInputs++;
            fail(RtActorFailureCode.RESOURCE_GENERATION_MISMATCH, "render-type");
            return false;
        }
        try {
            boolean accepted = modelMaterials.register(definition);
            if (!accepted) staleGenerationSkips++;
            return accepted;
        } catch (IllegalArgumentException failure) {
            invalidInputs++;
            fail(RtActorFailureCode.ASSET_IDENTITY_CONFLICT, failure.getClass().getName());
            return false;
        } catch (IllegalStateException | ArithmeticException failure) {
            invalidInputs++;
            fail(RtActorFailureCode.CAPACITY_EXHAUSTED, failure.getClass().getName());
            return false;
        }
    }

    public boolean registerSprite(RtActorSpriteDefinition definition) {
        if (!enterOwnerThread() || !frameOpen) return false;
        if (definition == null || !bindModelResourceGeneration(definition.resourceGeneration())) {
            invalidInputs++;
            fail(RtActorFailureCode.RESOURCE_GENERATION_MISMATCH, "sprite");
            return false;
        }
        try {
            boolean accepted = modelMaterials.register(definition);
            if (!accepted) staleGenerationSkips++;
            return accepted;
        } catch (IllegalArgumentException failure) {
            invalidInputs++;
            fail(RtActorFailureCode.ASSET_IDENTITY_CONFLICT, failure.getClass().getName());
            return false;
        } catch (IllegalStateException | ArithmeticException failure) {
            invalidInputs++;
            fail(RtActorFailureCode.CAPACITY_EXHAUSTED, failure.getClass().getName());
            return false;
        }
    }

    public int beginModelSubmission(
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
        return beginModelSubmission(
                kind, ownerKey, resourceGeneration, modelId, renderTypeId, spriteId,
                occurrence, packedLight, overlay, tint, 0, flags,
                rootTransform, null, decalTransform
        );
    }

    public int beginModelSubmission(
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
        if (!enterOwnerThread() || !frameOpen) return -1;
        if (!bindModelResourceGeneration(resourceGeneration)) {
            invalidInputs++;
            fail(RtActorFailureCode.RESOURCE_GENERATION_MISMATCH, "model-submission");
            return -1;
        }
        long generation = kind == RtActorModelOwnerKind.ENTITY
                ? entities.generation((int) ownerKey)
                : blockEntities.generation(ownerKey);
        if (generation <= 0L) {
            membershipPendingSkips++;
            return -1;
        }
        try {
            int submission = modelPayload.beginSubmission(
                    kind, ownerKey, generation, resourceGeneration,
                    modelId, renderTypeId, spriteId, occurrence,
                    packedLight, overlay, tint, outlineColor, flags,
                    rootTransform, textureTransform, decalTransform
            );
            if (submission < 0) {
                modelCapacityRejected++;
                fail(RtActorFailureCode.CAPACITY_EXHAUSTED, "model-submission");
            }
            return submission;
        } catch (IllegalArgumentException failure) {
            invalidInputs++;
            fail(RtActorFailureCode.INVALID_INPUT, failure.getClass().getName());
            return -1;
        }
    }

    public void captureModelPart(
            int submissionIndex, long resourceGeneration, int assetId, Matrix4fc transform
    ) {
        if (!enterOwnerThread() || !frameOpen) return;
        if (resourceGeneration != modelFrameResourceGeneration
                || !modelPayload.submissionUsesGeneration(
                        submissionIndex, resourceGeneration
                )) {
            staleGenerationSkips++;
            fail(RtActorFailureCode.RESOURCE_GENERATION_MISMATCH, "model-part");
            return;
        }
        if (!modelAssets.contains(resourceGeneration, assetId)) {
            staleGenerationSkips++;
            fail(RtActorFailureCode.INVALID_INPUT, "missing-model-asset");
            return;
        }
        try {
            if (!modelPayload.addPart(submissionIndex, assetId, transform)) {
                modelCapacityRejected++;
                fail(RtActorFailureCode.CAPACITY_EXHAUSTED, "model-part");
            }
        } catch (IllegalArgumentException failure) {
            invalidInputs++;
            fail(RtActorFailureCode.INVALID_INPUT, failure.getClass().getName());
        }
    }

    public void updateEntityCommon(
            int entityId,
            long generation,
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
        if (!admitUpdate(generation)) return;
        if (entityId < 0 || !finiteEntity(
                x, y, z, yaw, pitch, minX, minY, minZ, maxX, maxY, maxZ
        ) || !validPackedLight(packedLight)) {
            invalidInputs++;
            fail(RtActorFailureCode.INVALID_INPUT, "");
            return;
        }
        long revision = nextStateRevision();
        if (revision == 0L) return;
        if (!entities.updateCommon(
                entityId, generation, revision, frameSequence, sectionKey,
                x, y, z, yaw, pitch, minX, minY, minZ, maxX, maxY, maxZ, packedLight
        )) {
            staleGenerationSkips++;
            return;
        }
        entityTickUpdates++;
    }

    public void updateVisibleEntity(
            int entityId,
            long generation,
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
        if (!frameOpen || !admitUpdate(generation)) {
            if (!frameOpen) fail(RtActorFailureCode.FRAME_NOT_OPEN, "");
            return;
        }
        if (entityId < 0 || !finiteEntity(
                x, y, z, yaw, pitch, minX, minY, minZ, maxX, maxY, maxZ
        ) || !Float.isFinite(ageInTicks)
                || !Float.isFinite(width) || width < 0.0f
                || !Float.isFinite(height) || height < 0.0f
                || !Float.isFinite(eyeHeight) || eyeHeight < 0.0f
                || !Double.isFinite(distanceToCameraSq) || distanceToCameraSq < 0.0
                || !validPackedLight(packedLight) || leashCount < 0 || shadowPieceCount < 0) {
            invalidInputs++;
            fail(RtActorFailureCode.INVALID_INPUT, "");
            return;
        }
        long revision = nextStateRevision();
        if (revision == 0L) return;
        if (!entities.updateVisible(
                entityId, generation, revision, frameSequence, sectionKey, x, y, z,
                yaw, pitch, minX, minY, minZ, maxX, maxY, maxZ,
                ageInTicks, width, height, eyeHeight, distanceToCameraSq,
                packedLight, outlineColor, renderFlags, leashCount,
                shadowPieceCount, renderStateClassId
        )) {
            staleGenerationSkips++;
            return;
        }
        entityVisibleUpdates++;
        visibleEntitiesThisFrame++;
    }

    public void updateVisibleBlockEntity(
            long blockPos,
            long generation,
            int blockStateId,
            int packedLight,
            int breakingProgress,
            int renderStateClassId,
            boolean globallyRendered
    ) {
        if (!frameOpen || !admitUpdate(generation)) {
            if (!frameOpen) fail(RtActorFailureCode.FRAME_NOT_OPEN, "");
            return;
        }
        if (blockStateId < 0 || !validPackedLight(packedLight)
                || breakingProgress < -1 || breakingProgress > 9) {
            invalidInputs++;
            fail(RtActorFailureCode.INVALID_INPUT, "");
            return;
        }
        long revision = nextStateRevision();
        if (revision == 0L) return;
        if (!blockEntities.updateVisible(
                blockPos, generation, revision, frameSequence, blockStateId,
                packedLight, breakingProgress, renderStateClassId, globallyRendered
        )) {
            staleGenerationSkips++;
            return;
        }
        blockEntityVisibleUpdates++;
        visibleBlockEntitiesThisFrame++;
    }

    public void recordMembershipPending() {
        membershipPendingSkips++;
    }

    public RtEntityFrameStateSnapshot entitySnapshot(int entityId) {
        return entities.snapshot(entityId);
    }

    public RtBlockEntityFrameStateSnapshot blockEntitySnapshot(long blockPos) {
        return blockEntities.snapshot(blockPos);
    }

    public RtActorGateSnapshot gateSnapshot() {
        return new RtActorGateSnapshot(
                framesStarted, framesPublished, entityTickUpdates, entityVisibleUpdates,
                blockEntityVisibleUpdates, membershipActivations, membershipRetirements,
                transitionPendingSkips, inactiveLevelSkips, membershipPendingSkips,
                staleGenerationSkips, invalidInputs, wrongThreadAccesses, reentrantFrames,
                abortedFrames, entityCapacityRejected, blockEntityCapacityRejected,
                observedTransitionToken, appliedTransitionToken, levelEpoch, frameSequence,
                stateRevision, entities.size(), blockEntities.size(),
                visibleEntitiesThisFrame, visibleBlockEntitiesThisFrame, ownerThreadId,
                modelPayload.submissionCount(), modelPayload.partCount(),
                modelSubmissionsTotal, modelPartsTotal, modelCapacityRejected,
                modelAbortedSubmissions, modelAbortedParts, modelFrameResourceGeneration,
                modelFrameEnvironmentRevision, modelFrameEnvironmentLevelEpoch,
                modelFrameCameraX, modelFrameCameraY, modelFrameCameraZ,
                modelAssets.resourceGeneration(), modelAssets.size(), modelAssets.primitiveBytes(),
                modelMaterials.resourceGeneration(), modelMaterials.renderTypeCount(),
                MinecraftActorMaterialCapture.retainedRenderTypeIdentityCount(),
                MinecraftActorMaterialCapture.renderTypeSemanticCount(),
                modelMaterials.spriteCount(), modelMaterials.retainedBytes(),
                modelFramesOffered, modelFrameBackpressure, modelFrameCausalitySkips,
                modelPayload.submissionPageAllocations(), modelPayload.partPageAllocations(),
                modelPayload.retainedPrimitiveBytes(),
                firstFailureCode, firstFailureType, levelActive, frameOpen, closed, gateFailed
        );
    }

    public RtActorOffscreenStrategy entityOffscreenStrategy() {
        return RtActorOffscreenStrategy.ENTITY_TICK_COMMON_STATE_REDUCED_RATE;
    }

    public RtActorOffscreenStrategy blockEntityOffscreenStrategy() {
        return RtActorOffscreenStrategy.BLOCK_ENTITY_EVICT_AND_REBUILD;
    }

    public void markExternalFailure(Throwable failure) {
        fail(
                RtActorFailureCode.EXTERNAL_FAILURE,
                failure == null ? "unknown" : failure.getClass().getName()
        );
    }

    public void close() {
        if (closed) return;
        if (frameOpen) {
            abortFrame();
        }
        levelActive = false;
        entities.clear();
        blockEntities.clear();
        closed = true;
    }

    private boolean admitUpdate(long generation) {
        if (!enterOwnerThread()) return false;
        if (closed) {
            fail(RtActorFailureCode.CLOSED_OWNER_ACCESS, "");
            return false;
        }
        if (!currentTransition()) {
            transitionPendingSkips++;
            return false;
        }
        if (!levelActive || levelEpoch <= 0L) {
            inactiveLevelSkips++;
            return false;
        }
        if (generation <= 0L) {
            membershipPendingSkips++;
            return false;
        }
        return true;
    }

    private long nextStateRevision() {
        long next = stateRevision + 1L;
        if (next <= 0L) {
            fail(RtActorFailureCode.REVISION_EXHAUSTED, "");
            return 0L;
        }
        stateRevision = next;
        return next;
    }

    private boolean bindModelResourceGeneration(long resourceGeneration) {
        if (resourceGeneration <= 0L) return false;
        if (modelFrameResourceGeneration == 0L) {
            modelFrameResourceGeneration = resourceGeneration;
            return true;
        }
        return modelFrameResourceGeneration == resourceGeneration;
    }

    private boolean currentTransition() {
        return observedTransitionToken != 0L
                && observedTransitionToken == appliedTransitionToken;
    }

    private boolean enterOwnerThread() {
        long current = Thread.currentThread().threadId();
        if (ownerThreadId == UNBOUND_THREAD) {
            ownerThreadId = current;
            return true;
        }
        if (ownerThreadId == current) return true;
        wrongThreadAccesses++;
        fail(RtActorFailureCode.WRONG_THREAD, "");
        return false;
    }

    private void fail(RtActorFailureCode code, String failureType) {
        gateFailed = true;
        if (firstFailureCode == RtActorFailureCode.NONE) {
            firstFailureType = failureType;
            firstFailureCode = code;
        }
    }

    private long addMetric(long current, long delta, String name) {
        if (delta < 0L || current > Long.MAX_VALUE - delta) {
            fail(RtActorFailureCode.REVISION_EXHAUSTED, name);
            return Long.MAX_VALUE;
        }
        return current + delta;
    }

    private static boolean finiteEntity(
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
            double maxZ
    ) {
        return Double.isFinite(x) && Double.isFinite(y) && Double.isFinite(z)
                && Float.isFinite(yaw) && Float.isFinite(pitch)
                && Double.isFinite(minX) && Double.isFinite(minY) && Double.isFinite(minZ)
                && Double.isFinite(maxX) && Double.isFinite(maxY) && Double.isFinite(maxZ)
                && minX <= maxX && minY <= maxY && minZ <= maxZ;
    }

    private static boolean validPackedLight(int packedLight) {
        int block = packedLight >>> 4 & 0x0f;
        int sky = packedLight >>> 20 & 0x0f;
        return packedLight == (block << 4 | sky << 20);
    }
}
