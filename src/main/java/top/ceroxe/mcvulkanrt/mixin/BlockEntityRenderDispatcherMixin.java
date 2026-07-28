package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import top.ceroxe.mcvulkanrt.integration.actor.MinecraftActorRenderStateAdapter;
import top.ceroxe.mcvulkanrt.integration.actor.MinecraftActorModelCapture;
import top.ceroxe.mcvulkanrt.integration.authority.McAuthorityEventType;
import top.ceroxe.mcvulkanrt.integration.authority.McAuthorityObservers;

@Mixin(BlockEntityRenderDispatcher.class)
abstract class BlockEntityRenderDispatcherMixin {
    @Redirect(
            method = "submit",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/renderer/blockentity/BlockEntityRenderer;submit(Lnet/minecraft/client/renderer/blockentity/state/BlockEntityRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;Lnet/minecraft/client/renderer/state/level/CameraRenderState;)V"
            )
    )
    @SuppressWarnings({"rawtypes", "unchecked"})
    private void mcvulkanrt$withinBlockEntitySubmit(
            BlockEntityRenderer renderer,
            BlockEntityRenderState state,
            PoseStack poseStack,
            SubmitNodeCollector collector,
            CameraRenderState camera
    ) {
        boolean opened = MinecraftActorModelCapture.beginBlockEntitySubmit(state);
        try {
            renderer.submit(state, poseStack, collector, camera);
        } finally {
            if (opened) MinecraftActorModelCapture.endBlockEntitySubmit();
        }
    }

    @Inject(method = "onResourceManagerReload", at = @At("RETURN"))
    private void mcvulkanrt$afterRendererReload(ResourceManager resources, CallbackInfo callback) {
        McAuthorityObservers.emit(
                McAuthorityEventType.BLOCK_ENTITY_RENDERERS_RELOADED,
                0, 0L, 0L,
                McAuthorityObservers.UNUSED, McAuthorityObservers.UNUSED,
                McAuthorityObservers.UNUSED, McAuthorityObservers.UNUSED,
                McAuthorityObservers.UNUSED, McAuthorityObservers.UNUSED
        );
    }

    @Inject(method = "tryExtractRenderState", at = @At("RETURN"))
    private <E extends BlockEntity, S extends BlockEntityRenderState>
    void mcvulkanrt$afterVisibleBlockEntity(
            E blockEntity,
            float partialTicks,
            ModelFeatureRenderer.CrumblingOverlay breakProgress,
            boolean globallyRendered,
            CallbackInfoReturnable<S> callback
    ) {
        S state = callback.getReturnValue();
        if (state != null) {
            MinecraftActorRenderStateAdapter.captureVisible(blockEntity, state, globallyRendered);
        }
    }
}
