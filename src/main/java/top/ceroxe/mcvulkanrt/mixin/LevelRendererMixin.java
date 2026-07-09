package top.ceroxe.mcvulkanrt.mixin;

import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.resource.GraphicsResourceAllocator;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import org.joml.Matrix4fc;
import org.joml.Vector4f;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.bridge.RenderObservationHooks;

@Mixin(value = LevelRenderer.class, remap = false)
public abstract class LevelRendererMixin {
    @Shadow
    @Final
    private GameRenderer gameRenderer;

    @Shadow
    @Final
    private LevelRenderState levelRenderState;

    @Inject(
            method = "render(Lcom/mojang/blaze3d/resource/GraphicsResourceAllocator;Lnet/minecraft/client/DeltaTracker;ZLnet/minecraft/client/renderer/state/level/CameraRenderState;Lorg/joml/Matrix4fc;Lcom/mojang/blaze3d/buffers/GpuBufferSlice;Lorg/joml/Vector4f;Z)V",
            at = @At("HEAD"),
            cancellable = true,
            remap = false
    )
    private void mcvulkanrt$beforeRender(
            GraphicsResourceAllocator resourceAllocator,
            DeltaTracker deltaTracker,
            boolean renderBlockOutline,
            CameraRenderState cameraRenderState,
            Matrix4fc levelModelViewMatrix,
            GpuBufferSlice fogBuffer,
            Vector4f fogColor,
            boolean renderBlockEntities,
            CallbackInfo callbackInfo
    ) {
        RenderObservationHooks.levelRendererStart(renderBlockOutline, renderBlockEntities);
        RenderObservationHooks.dynamicFrameCollectionStart();
        RenderObservationHooks.skyRenderState(levelRenderState.skyRenderState);
        RenderTarget target = gameRenderer.mainRenderTarget();
        RenderObservationHooks.levelRendererFrameState(
                cameraRenderState,
                levelModelViewMatrix,
                target == null ? 0 : target.width,
                target == null ? 0 : target.height,
                renderBlockOutline,
                renderBlockEntities
        );
        if (RenderObservationHooks.tryReplaceLevelRender(target)) {
            RenderObservationHooks.dynamicFrameCollectionEnd();
            callbackInfo.cancel();
        }
    }

    @Inject(
            method = "render(Lcom/mojang/blaze3d/resource/GraphicsResourceAllocator;Lnet/minecraft/client/DeltaTracker;ZLnet/minecraft/client/renderer/state/level/CameraRenderState;Lorg/joml/Matrix4fc;Lcom/mojang/blaze3d/buffers/GpuBufferSlice;Lorg/joml/Vector4f;Z)V",
            at = @At("RETURN"),
            remap = false
    )
    private void mcvulkanrt$afterRender(
            GraphicsResourceAllocator resourceAllocator,
            DeltaTracker deltaTracker,
            boolean renderBlockOutline,
            CameraRenderState cameraRenderState,
            Matrix4fc levelModelViewMatrix,
            GpuBufferSlice fogBuffer,
            Vector4f fogColor,
            boolean renderBlockEntities,
            CallbackInfo callbackInfo
    ) {
        RenderObservationHooks.dynamicFrameCollectionEnd();
        RenderObservationHooks.levelRendererEnd(gameRenderer.mainRenderTarget());
    }
}
