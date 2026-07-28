package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.integration.transientstate.MinecraftTransientRenderStateAdapter;
import top.ceroxe.mcvulkanrt.integration.frame.RtFrameRuntime;
import top.ceroxe.mcvulkanrt.integration.actor.MinecraftActorRenderStateAdapter;

/** Delimits the only SubmitNodeStorage scope that contains world features. */
@Mixin(LevelRenderer.class)
abstract class LevelRendererMixin {
    @Inject(method = "submitFeatures", at = @At("HEAD"))
    private void mcvulkanrt$beforeWorldFeatureSubmit(
            LevelRenderState state,
            SubmitNodeCollector collector,
            boolean renderOutline,
            CallbackInfo callback
    ) {
        MinecraftTransientRenderStateAdapter.beginWorldSubmit(state);
    }

    @Inject(method = "submitFeatures", at = @At("RETURN"))
    private void mcvulkanrt$afterWorldFeatureSubmit(
            LevelRenderState state,
            SubmitNodeCollector collector,
            boolean renderOutline,
            CallbackInfo callback
    ) {
        MinecraftTransientRenderStateAdapter.endWorldSubmit();
    }

    @Inject(
            method = "render",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/renderer/feature/FeatureRenderDispatcher;prepareFrame(Lnet/minecraft/client/renderer/SubmitNodeStorage;)Lnet/minecraft/client/renderer/feature/FeatureRenderDispatcher$PreparedFrame;",
                    shift = At.Shift.AFTER
            )
    )
    private void mcvulkanrt$afterWorldFeaturesPrepared(CallbackInfo callback) {
        MinecraftActorRenderStateAdapter.endFrame();
        MinecraftTransientRenderStateAdapter.endFrame();
        RtFrameRuntime.commitStaged();
    }
}
