package top.ceroxe.mcvulkanrt.integration.authority;

import org.joml.Matrix4fc;
import top.ceroxe.mcvulkanrt.integration.actor.RtActorGateSnapshot;
import top.ceroxe.mcvulkanrt.integration.actor.RtActorModelAssetDefinition;
import top.ceroxe.mcvulkanrt.integration.actor.RtActorModelOwnerKind;
import top.ceroxe.mcvulkanrt.integration.actor.RtActorRenderTypeDefinition;
import top.ceroxe.mcvulkanrt.integration.actor.RtActorRenderStateOwner;
import top.ceroxe.mcvulkanrt.integration.actor.RtActorSpriteDefinition;
import top.ceroxe.mcvulkanrt.integration.actor.RtActorStateReporter;
import top.ceroxe.mcvulkanrt.integration.actor.RtActorDirectionalLightingProfile;
import top.ceroxe.mcvulkanrt.integration.actor.RtActorSceneCompiler;
import top.ceroxe.mcvulkanrt.integration.actor.RtActorSceneCompilerSnapshot;
import top.ceroxe.mcvulkanrt.integration.actor.RtActorSceneCompileResult;
import top.ceroxe.mcvulkanrt.integration.actor.RtActorSceneDelta;
import top.ceroxe.mcvulkanrt.integration.scene.RtSceneTransactionAssembler;

/** Narrow G3 membership-generation to G11 actor-state bridge. */
final class RtActorAuthorityBridge {
    private final RtAuthorityRegistry registry;
    private final RtActorRenderStateOwner owner = new RtActorRenderStateOwner();
    private final RtActorSceneCompiler sceneCompiler = new RtActorSceneCompiler();
    private RtSceneTransactionAssembler scene;

    RtActorAuthorityBridge(RtAuthorityRegistry registry) {
        this.registry = java.util.Objects.requireNonNull(registry, "registry");
        owner.installFrameSink(this::compileFrame);
    }

    void installSceneAssembler(RtSceneTransactionAssembler scene) {
        if (this.scene != null) throw new IllegalStateException("actor scene assembler installed twice");
        this.scene = java.util.Objects.requireNonNull(scene, "scene");
        scene.installActorCompiler(sceneCompiler);
    }

    void observeLevelTransition(long token) {
        owner.observeLevelTransition(token);
    }

    void applyLevelTransition(long token, long epoch, boolean active) {
        owner.applyLevelTransition(token, epoch, active);
    }

    void generationSuperseded(
            RtAuthorityRecordKind kind,
            long key,
            long levelEpoch,
            long generation
    ) {
        owner.generationSuperseded(kind, key, levelEpoch, generation);
        RtActorModelOwnerKind ownerKind = kind == RtAuthorityRecordKind.ENTITY
                ? RtActorModelOwnerKind.ENTITY
                : kind == RtAuthorityRecordKind.BLOCK_ENTITY
                ? RtActorModelOwnerKind.BLOCK_ENTITY : null;
        if (ownerKind != null) sceneCompiler.retireOwner(ownerKind, key, generation);
    }

    boolean beginFrame() {
        return owner.beginFrame();
    }

    boolean beginFrame(RtActorDirectionalLightingProfile directionalLightingProfile) {
        return owner.beginFrame(directionalLightingProfile);
    }

    void endFrame() {
        owner.endFrame();
        RtActorStateReporter.reportAfterFrame(owner);
    }

    void abortFrame() {
        owner.abortFrame();
    }

    boolean bindFrameResourceGeneration(long resourceGeneration) {
        return owner.bindFrameResourceGeneration(resourceGeneration);
    }

    boolean bindFrameEnvironment(
            long environmentRevision,
            long levelEpoch,
            double cameraX,
            double cameraY,
            double cameraZ
    ) {
        return owner.bindFrameEnvironment(
                environmentRevision, levelEpoch, cameraX, cameraY, cameraZ
        );
    }

    RtActorGateSnapshot snapshot() {
        return owner.gateSnapshot();
    }

    RtActorSceneCompilerSnapshot sceneSnapshot() { return sceneCompiler.snapshot(); }

    RtActorSceneDelta currentDelta() {
        RtActorSceneCompileResult result = sceneCompiler.lastResult();
        return result == null ? null : result.delta();
    }

    RtActorSceneDelta preparedDelta() { return sceneCompiler.preparedDelta(); }

    boolean acceptPrepared(long environmentRevision) {
        return sceneCompiler.acceptPrepared(environmentRevision);
    }

    boolean canAcceptPrepared(long environmentRevision) {
        return sceneCompiler.canAcceptPrepared(environmentRevision);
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
        long key = Integer.toUnsignedLong(entityId);
        long generation = registry.activeActorGeneration(
                RtAuthorityRecordKind.ENTITY, key, typeId, uuidMost, uuidLeast
        );
        if (!ensureRecord(RtAuthorityRecordKind.ENTITY, key, generation)) return;
        owner.updateEntityCommon(
                entityId, generation, sectionKey, x, y, z, yaw, pitch,
                minX, minY, minZ, maxX, maxY, maxZ, packedLight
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
        long key = Integer.toUnsignedLong(entityId);
        long generation = registry.activeActorGeneration(
                RtAuthorityRecordKind.ENTITY, key, typeId, uuidMost, uuidLeast
        );
        if (!ensureRecord(RtAuthorityRecordKind.ENTITY, key, generation)) return;
        owner.updateVisibleEntity(
                entityId, generation, sectionKey, x, y, z, yaw, pitch,
                minX, minY, minZ, maxX, maxY, maxZ,
                ageInTicks, width, height, eyeHeight,
                distanceToCameraSq, packedLight, outlineColor, renderFlags,
                leashCount, shadowPieceCount, renderStateClassId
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
        long generation = registry.activeActorGeneration(
                RtAuthorityRecordKind.BLOCK_ENTITY, blockPos, typeId, 0L, 0L
        );
        if (!ensureRecord(RtAuthorityRecordKind.BLOCK_ENTITY, blockPos, generation)) return;
        owner.updateVisibleBlockEntity(
                blockPos, generation, blockStateId, packedLight, breakingProgress,
                renderStateClassId, globallyRendered
        );
    }

    boolean registerModelAsset(RtActorModelAssetDefinition definition) {
        return owner.registerModelAsset(definition);
    }

    boolean registerRenderType(RtActorRenderTypeDefinition definition) {
        return owner.registerRenderType(definition);
    }

    boolean registerSprite(RtActorSpriteDefinition definition) {
        return owner.registerSprite(definition);
    }

    int beginModelSubmission(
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
        return owner.beginModelSubmission(
                kind, ownerKey, resourceGeneration, modelId, renderTypeId, spriteId,
                occurrence, packedLight, overlay, tint, outlineColor, flags,
                rootTransform, textureTransform, decalTransform
        );
    }

    void captureModelPart(
            int submissionIndex,
            long resourceGeneration,
            int assetId,
            Matrix4fc transform
    ) {
        owner.captureModelPart(submissionIndex, resourceGeneration, assetId, transform);
    }

    void markFailure(Throwable failure) {
        owner.markExternalFailure(failure);
    }

    void close() {
        owner.close();
        sceneCompiler.close();
    }

    private boolean compileFrame(top.ceroxe.mcvulkanrt.integration.actor.RtActorPublishedFrame frame) {
        boolean ready = sceneCompiler.publish(frame);
        if (scene != null) {
            if (ready && sceneCompiler.lastStatus()
                    == top.ceroxe.mcvulkanrt.integration.actor.RtActorSceneCompilerStatus.NO_CHANGES) {
                scene.actorFrameNoChanges(
                        frame.environmentRevision(), frame.environmentLevelEpoch()
                );
            } else if (!ready && sceneCompiler.lastStatus()
                    != top.ceroxe.mcvulkanrt.integration.actor.RtActorSceneCompilerStatus.PENDING_ACCEPTANCE) {
                scene.actorFrameBlocked(
                        frame.environmentRevision(), frame.environmentLevelEpoch(),
                        sceneCompiler.lastStatus()
                );
            }
        }
        return ready;
    }

    private boolean ensureRecord(RtAuthorityRecordKind kind, long key, long generation) {
        if (generation <= 0L) {
            owner.recordMembershipPending();
            return false;
        }
        boolean accepted = kind == RtAuthorityRecordKind.ENTITY
                ? owner.acceptsEntity((int) key, generation)
                : owner.acceptsBlockEntity(key, generation);
        if (accepted) return true;
        RtAuthorityRecordView view = registry.recordView(kind, key);
        if (view == null || view.state() != RtAuthorityRecordState.ACTIVE
                || view.generation() != generation) {
            owner.recordMembershipPending();
            return false;
        }
        owner.reconcileMembership(view);
        return kind == RtAuthorityRecordKind.ENTITY
                ? owner.acceptsEntity((int) key, generation)
                : owner.acceptsBlockEntity(key, generation);
    }
}
