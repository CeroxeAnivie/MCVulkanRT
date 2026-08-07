package top.ceroxe.mcvulkanrt.mixin;

import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.framegraph.FrameGraphBuilder;
import com.mojang.blaze3d.framegraph.FramePass;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.resource.ResourceHandle;
import com.mojang.blaze3d.systems.GpuDevice;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.vulkan.VulkanDevice;
import com.mojang.blaze3d.vulkan.VulkanGpuTexture;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.LevelTargetBundle;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.integration.transientstate.MinecraftTransientRenderStateAdapter;
import top.ceroxe.mcvulkanrt.integration.frame.RtFrameRuntime;
import top.ceroxe.mcvulkanrt.integration.actor.MinecraftActorRenderStateAdapter;
import top.ceroxe.mcvulkanrt.integration.presentation.RtPresentationRuntime;
import top.ceroxe.mcvulkanrt.integration.presentation.RtPostWorldPresentationFrame;

/** Delimits the only SubmitNodeStorage scope that contains world features. */
@Mixin(LevelRenderer.class)
abstract class LevelRendererMixin {
    @Shadow @Final private LevelTargetBundle targets;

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

    @Inject(method = "addAlwaysOnTopPass", at = @At("HEAD"))
    private void mcvulkanrt$addRtWorldCompositionPass(
            FrameGraphBuilder frame,
            FeatureRenderDispatcher.PreparedFrame featureFrame,
            GpuBufferSlice fog,
            CallbackInfo callback
    ) {
        FramePass pass = frame.addPass("mcvulkanrt_rt_world_composition");
        targets.main = pass.readsAndWrites(targets.main);
        ResourceHandle<RenderTarget> main = targets.main;
        pass.executes(() -> {
            RenderTarget target = main.get();
            if (!mcvulkanrt$composeRtWorld(target)) return;
            ((RtPostWorldPresentationFrame) featureFrame)
                    .mcvulkanrt$replayPostWorldPresentation();
            RtPresentationRuntime.postWorldPresentationReplayed();
        });
    }

    private static boolean mcvulkanrt$composeRtWorld(RenderTarget target) {
        GpuDevice gpuDevice = RenderSystem.getDevice();
        if (!(((GpuDeviceAccessor) gpuDevice).mcvulkanrt$backend()
                instanceof VulkanDevice vulkanDevice)) {
            RtPresentationRuntime.compositionUnavailable("Minecraft renderer backend is not Vulkan");
            return false;
        }
        GpuTexture color = target.getColorTexture();
        if (!(color instanceof VulkanGpuTexture mainTarget)) {
            RtPresentationRuntime.compositionUnavailable(
                    "Minecraft main render target is not a Vulkan texture"
            );
            return false;
        }
        return RtPresentationRuntime.composeWorld(gpuDevice, vulkanDevice, mainTarget);
    }
}
