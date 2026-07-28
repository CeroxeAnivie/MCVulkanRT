package top.ceroxe.mcvulkanrt.integration.actor;

import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.model.Model;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer;
import top.ceroxe.mcvulkanrt.integration.asset.RtAssetResourceCatalog;
import top.ceroxe.mcvulkanrt.integration.authority.McAuthorityObservers;

import java.util.IdentityHashMap;

/**
 * Minecraft-only bridge which mirrors vanilla's already-prepared model traversal into G11.
 *
 * <p>No model is animated twice and no ModelPart tree is traversed a second time. The cube hook is
 * entered by vanilla's own {@code Cube.compile}; immutable local geometry is registered once per
 * resource generation while only the final matrix/material tuple is copied each frame.</p>
 */
public final class MinecraftActorModelCapture {
    private static final int ID_CAPACITY = 1 << 16;
    static final int FLAG_SPRITE = 1;
    static final int FLAG_DECAL = 1 << 1;
    static final int FLAG_BLEND = 1 << 2;
    static final int FLAG_OUTLINE = 1 << 3;

    private static final IdentityHashMap<Model<?>, Integer> MODEL_IDS = new IdentityHashMap<>();
    private static final IdentityHashMap<ModelPart.Cube, Integer> CUBE_IDS =
            new IdentityHashMap<>();
    private static final RtActorModelOccurrenceTable OCCURRENCES =
            new RtActorModelOccurrenceTable();

    private static long ownerThreadId = -1L;
    private static long resourceGeneration;
    private static boolean frameOpen;
    private static boolean blockEntitySubmitOpen;
    private static long blockEntityOwnerKey = Long.MIN_VALUE;
    private static boolean modelSubmitOpen;
    private static int activeSubmission = -1;
    private static int nextModelId;
    private static int nextCubeId;

    private MinecraftActorModelCapture() {
    }

    public static boolean beginFrame() {
        if (!enterOwnerThread()) return false;
        if (frameOpen || blockEntitySubmitOpen || modelSubmitOpen) {
            fail(new IllegalStateException("actor model capture frame reentered"));
            resetFrameState();
            return false;
        }
        long currentGeneration = RtAssetResourceCatalog.current().generation();
        if (currentGeneration <= 0L) return false;
        if (currentGeneration != resourceGeneration) activateGeneration(currentGeneration);
        if (!McAuthorityObservers.bindActorFrameResourceGeneration(currentGeneration)) return false;
        OCCURRENCES.beginFrame();
        frameOpen = true;
        return true;
    }

    public static boolean endFrame() {
        if (!frameOpen) return false;
        boolean clean = !blockEntitySubmitOpen && !modelSubmitOpen && activeSubmission == -1;
        if (!clean) fail(new IllegalStateException("actor model capture scope leaked"));
        resetFrameState();
        return clean;
    }

    public static void abortFrame() {
        resetFrameState();
    }

    public static boolean beginBlockEntitySubmit(BlockEntityRenderState state) {
        if (!frameOpen || state == null || blockEntitySubmitOpen) {
            if (frameOpen && blockEntitySubmitOpen) {
                fail(new IllegalStateException("block entity submit reentered"));
            }
            return false;
        }
        long blockPos = ((RtBlockEntityRenderStateIdentityCarrier) (Object) state)
                .mcvulkanrt$blockPos();
        if (blockPos == Long.MIN_VALUE) return false;
        blockEntityOwnerKey = blockPos;
        blockEntitySubmitOpen = true;
        return true;
    }

    public static void endBlockEntitySubmit() {
        blockEntitySubmitOpen = false;
        blockEntityOwnerKey = Long.MIN_VALUE;
    }

    public static void attachSubmissionIdentity(
            RtActorModelSubmissionIdentityCarrier target,
            Object state
    ) {
        if (!frameOpen || target == null) return;
        if (state instanceof EntityRenderState entityState) {
            int entityId = ((RtEntityRenderStateIdentityCarrier) (Object) entityState)
                    .mcvulkanrt$entityId();
            if (entityId >= 0) {
                target.mcvulkanrt$setActorModelOwner(
                        RtActorModelOwnerKind.ENTITY, Integer.toUnsignedLong(entityId)
                );
                return;
            }
        }
        if (state instanceof BlockEntityRenderState blockEntityState) {
            long blockPos = ((RtBlockEntityRenderStateIdentityCarrier) (Object) blockEntityState)
                    .mcvulkanrt$blockPos();
            if (blockPos != Long.MIN_VALUE) {
                target.mcvulkanrt$setActorModelOwner(RtActorModelOwnerKind.BLOCK_ENTITY, blockPos);
                return;
            }
        }
        if (blockEntitySubmitOpen) {
            target.mcvulkanrt$setActorModelOwner(
                    RtActorModelOwnerKind.BLOCK_ENTITY, blockEntityOwnerKey
            );
        }
    }

    public static boolean beginModel(ModelFeatureRenderer.Submit<?> submit) {
        if (!frameOpen || submit == null) return false;
        if (modelSubmitOpen) {
            fail(new IllegalStateException("actor model submit reentered"));
            return false;
        }
        RtActorModelSubmissionIdentityCarrier identity =
                (RtActorModelSubmissionIdentityCarrier) (Object) submit;
        RtActorModelOwnerKind kind = identity.mcvulkanrt$actorModelOwnerKind();
        long ownerKey = identity.mcvulkanrt$actorModelOwnerKey();
        if (kind == null) return false;
        try {
            int modelId = modelId(submit.model());
            int renderTypeId = MinecraftActorMaterialCapture.renderTypeId(submit.renderType());
            int spriteId = MinecraftActorMaterialCapture.spriteId(submit.sprite());
            int occurrence = OCCURRENCES.next(
                    kind, ownerKey, modelId, renderTypeId, spriteId
            );
            int flags = (submit.sprite() == null ? 0 : FLAG_SPRITE)
                    | (submit.sheetedDecalPose() == null ? 0 : FLAG_DECAL)
                    | (submit.renderType().hasBlending() ? FLAG_BLEND : 0)
                    | (submit.renderType().isOutline() ? FLAG_OUTLINE : 0);
            activeSubmission = McAuthorityObservers.beginActorModelSubmission(
                    kind, ownerKey, resourceGeneration,
                    modelId, renderTypeId, spriteId, occurrence,
                    submit.lightCoords(), submit.overlayCoords(), submit.tintedColor(), flags,
                    submit.pose().pose(),
                    submit.sheetedDecalPose() == null
                            ? null : submit.sheetedDecalPose().pose()
            );
            modelSubmitOpen = activeSubmission >= 0;
            return modelSubmitOpen;
        } catch (RuntimeException failure) {
            fail(failure);
            return false;
        }
    }

    public static void endModel() {
        modelSubmitOpen = false;
        activeSubmission = -1;
    }

    public static void captureCube(ModelPart.Cube cube, PoseStack.Pose pose) {
        if (!modelSubmitOpen || cube == null || pose == null) return;
        try {
            Integer knownId = CUBE_IDS.get(cube);
            int assetId;
            if (knownId == null) {
                if (nextCubeId == ID_CAPACITY) {
                    throw new IllegalStateException("actor cube identity capacity exhausted");
                }
                assetId = nextCubeId;
                RtActorModelAssetDefinition definition = RtActorModelCubeCompiler.compile(
                        cube, resourceGeneration, assetId
                );
                if (!McAuthorityObservers.registerActorModelAsset(definition)) return;
                CUBE_IDS.put(cube, assetId);
                nextCubeId++;
            } else {
                assetId = knownId;
            }
            McAuthorityObservers.captureActorModelPart(
                    activeSubmission, resourceGeneration, assetId, pose.pose()
            );
        } catch (RuntimeException failure) {
            fail(failure);
        }
    }

    static int occurrenceRetainedPrimitiveBytes() {
        return OCCURRENCES.retainedPrimitiveBytes();
    }

    private static int modelId(Model<?> model) {
        if (model == null) throw new IllegalArgumentException("model must be present");
        Integer id = MODEL_IDS.get(model);
        if (id != null) return id;
        if (nextModelId == ID_CAPACITY) throw new IllegalStateException("model capacity exhausted");
        int next = nextModelId++;
        MODEL_IDS.put(model, next);
        return next;
    }

    private static void activateGeneration(long generation) {
        resourceGeneration = generation;
        MODEL_IDS.clear();
        CUBE_IDS.clear();
        nextModelId = 0;
        nextCubeId = 0;
        MinecraftActorMaterialCapture.activateGeneration(generation);
    }

    private static boolean enterOwnerThread() {
        long current = Thread.currentThread().threadId();
        if (ownerThreadId == -1L) ownerThreadId = current;
        if (ownerThreadId == current) return true;
        fail(new IllegalStateException("actor model capture used from a second thread"));
        return false;
    }

    private static void resetFrameState() {
        modelSubmitOpen = false;
        activeSubmission = -1;
        blockEntitySubmitOpen = false;
        blockEntityOwnerKey = Long.MIN_VALUE;
        frameOpen = false;
    }

    private static void fail(Throwable failure) {
        McAuthorityObservers.markActorStateFailure(failure);
    }
}
