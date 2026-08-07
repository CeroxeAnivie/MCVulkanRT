package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.renderer.SubmitNodeCollection;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.integration.transientstate.MinecraftTransientRenderStateAdapter;
import top.ceroxe.mcvulkanrt.integration.actor.MinecraftActorModelCapture;

import java.util.List;

/** Counts final world feature submissions; the adapter rejects hand, screen and GUI scopes. */
@Mixin(SubmitNodeCollection.class)
abstract class SubmitNodeCollectionMixin {
    @Inject(method = "submitModel", at = @At("HEAD"))
    private void mcvulkanrt$beginModelEnvelope(
            net.minecraft.client.model.Model<?> model,
            Object state,
            com.mojang.blaze3d.vertex.PoseStack poseStack,
            RenderType renderType,
            int lightCoords,
            int overlayCoords,
            int tintedColor,
            TextureAtlasSprite sprite,
            int outlineColor,
            ModelFeatureRenderer.CrumblingOverlay crumblingOverlay,
            CallbackInfo callback
    ) {
        MinecraftActorModelCapture.beginSubmitEnvelope(renderType, outlineColor);
    }

    @Inject(method = "submitModel", at = @At("RETURN"))
    private void mcvulkanrt$endModelEnvelope(
            net.minecraft.client.model.Model<?> model,
            Object state,
            com.mojang.blaze3d.vertex.PoseStack poseStack,
            RenderType renderType,
            int lightCoords,
            int overlayCoords,
            int tintedColor,
            TextureAtlasSprite sprite,
            int outlineColor,
            ModelFeatureRenderer.CrumblingOverlay crumblingOverlay,
            CallbackInfo callback
    ) {
        MinecraftActorModelCapture.endSubmitEnvelope();
    }

    @Inject(method = "submitShadow", at = @At("HEAD"))
    private void mcvulkanrt$onShadow(
            com.mojang.blaze3d.vertex.PoseStack poseStack,
            float radius,
            List<EntityRenderState.ShadowPiece> pieces,
            CallbackInfo callback
    ) {
        MinecraftTransientRenderStateAdapter.recordShadows(poseStack, radius, pieces);
    }

    @Inject(method = "submitFlame", at = @At("HEAD"))
    private void mcvulkanrt$onFlame(
            com.mojang.blaze3d.vertex.PoseStack poseStack,
            EntityRenderState state,
            org.joml.Quaternionf rotation,
            CallbackInfo callback
    ) {
        MinecraftTransientRenderStateAdapter.recordFire(poseStack, state, rotation);
    }

    @Inject(method = "submitNameTag", at = @At("HEAD"))
    private void mcvulkanrt$onNameTag(
            com.mojang.blaze3d.vertex.PoseStack poseStack,
            net.minecraft.world.phys.Vec3 attachment,
            int offset,
            net.minecraft.network.chat.Component name,
            boolean seeThrough,
            int lightCoords,
            net.minecraft.client.renderer.state.level.CameraRenderState camera,
            CallbackInfo callback
    ) {
        MinecraftTransientRenderStateAdapter.recordNameTag(
                poseStack, attachment, offset, name, seeThrough, lightCoords, camera
        );
    }

    @Inject(method = "submitLeash", at = @At("HEAD"))
    private void mcvulkanrt$onLeash(
            com.mojang.blaze3d.vertex.PoseStack poseStack,
            EntityRenderState.LeashState state,
            CallbackInfo callback
    ) {
        MinecraftTransientRenderStateAdapter.recordLeash(poseStack, state);
    }

    @Inject(method = "submitBreakingBlockModel", at = @At("HEAD"))
    private void mcvulkanrt$onBreakingBlock(
            com.mojang.blaze3d.vertex.PoseStack poseStack,
            List<?> parts,
            int progress,
            CallbackInfo callback
    ) {
        // Captured from BlockBreakingRenderState at the world-submit boundary so block identity,
        // position and progress remain paired; this callback intentionally adds no second count.
    }

    @Inject(method = "submitMovingBlock", at = @At("HEAD"))
    private void mcvulkanrt$attachMovingBlockIdentity(
            com.mojang.blaze3d.vertex.PoseStack poseStack,
            net.minecraft.client.renderer.block.MovingBlockRenderState state,
            int outlineColor,
            CallbackInfo callback
    ) {
        MinecraftTransientRenderStateAdapter.attachMovingBlockIdentity(state);
    }

    @Inject(method = "submitShapeOutline", at = @At("HEAD"))
    private void mcvulkanrt$onShapeOutline(
            com.mojang.blaze3d.vertex.PoseStack poseStack,
            net.minecraft.world.phys.shapes.VoxelShape shape,
            net.minecraft.client.renderer.rendertype.RenderType renderType,
            int color,
            float width,
            boolean afterTerrain,
            CallbackInfo callback
    ) {
        MinecraftTransientRenderStateAdapter.recordBlockOutline(
                poseStack, shape, renderType, color, width, afterTerrain
        );
    }

    @Inject(method = "submitGizmoPrimitives", at = @At("HEAD"))
    private void mcvulkanrt$onGizmoGroup(
            net.minecraft.client.renderer.gizmos.DrawableGizmoPrimitives.Group group,
            net.minecraft.client.renderer.state.level.CameraRenderState camera,
            boolean onTop,
            CallbackInfo callback
    ) {
        MinecraftTransientRenderStateAdapter.recordDebugGizmoGroup(group, onTop);
    }
}
