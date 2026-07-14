package top.ceroxe.mcvulkanrt.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import top.ceroxe.mcvulkanrt.bridge.RenderObservationHooks;
import top.ceroxe.mcvulkanrt.bridge.RtModelCaptureSubmitCollector;
import top.ceroxe.mcvulkanrt.bridge.VanillaBlockEntityRenderStateAdapter;
import top.ceroxe.mcvulkanrt.bridge.VanillaSubmitCaptureContext;

@Mixin(value = BlockEntityRenderDispatcher.class, remap = false)
public abstract class BlockEntityRenderDispatcherMixin {
    @Inject(
            method = "tryExtractRenderState(Lnet/minecraft/world/level/block/entity/BlockEntity;FLnet/minecraft/client/renderer/feature/ModelFeatureRenderer$CrumblingOverlay;Z)Lnet/minecraft/client/renderer/blockentity/state/BlockEntityRenderState;",
            at = @At("RETURN"),
            remap = false
    )
    private void mcvulkanrt$captureBlockEntity(
            BlockEntity blockEntity,
            float partialTicks,
            ModelFeatureRenderer.CrumblingOverlay breakProgress,
            boolean globallyRendered,
            CallbackInfoReturnable<BlockEntityRenderState> callbackInfo
    ) {
        BlockEntityRenderState state = callbackInfo.getReturnValue();
        if (state != null) {
            VanillaSubmitCaptureContext.registerBlockEntity(
                    state,
                    VanillaBlockEntityRenderStateAdapter.primitive(state)
            );
        }
    }

    @Redirect(
            method = "submit(Lnet/minecraft/client/renderer/blockentity/state/BlockEntityRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;Lnet/minecraft/client/renderer/state/level/CameraRenderState;)V",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/renderer/blockentity/BlockEntityRenderer;submit(Lnet/minecraft/client/renderer/blockentity/state/BlockEntityRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;Lnet/minecraft/client/renderer/state/level/CameraRenderState;)V"
            ),
            remap = false
    )
    @SuppressWarnings({"rawtypes", "unchecked"})
    private void mcvulkanrt$captureBlockEntitySubmit(
            BlockEntityRenderer renderer,
            BlockEntityRenderState state,
            PoseStack poseStack,
            SubmitNodeCollector submitNodeCollector,
            CameraRenderState camera
    ) {
        try (VanillaSubmitCaptureContext.CaptureSession session =
                     VanillaSubmitCaptureContext.open(state, camera)) {
            SubmitNodeCollector target = RenderObservationHooks.renderReplacementOwnsWorldTail()
                    ? RtModelCaptureSubmitCollector.INSTANCE
                    : submitNodeCollector;
            renderer.submit(state, poseStack, target, camera);
            session.commit();
        }
    }
}
