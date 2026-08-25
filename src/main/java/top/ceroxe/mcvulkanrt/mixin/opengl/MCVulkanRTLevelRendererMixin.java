package top.ceroxe.mcvulkanrt.mixin.opengl;

import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.resource.GraphicsResourceAllocator;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import org.joml.Matrix4fc;
import org.joml.Vector4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.bridge.ModelViewCaptureRelay;

/** Captures the complete model-view argument before LevelRenderer consumes it. */
@Mixin(LevelRenderer.class)
public abstract class MCVulkanRTLevelRendererMixin {
    @Inject(method = "render", at = @At("HEAD"), remap = true)
    private void mcvulkanrt$captureModelView(GraphicsResourceAllocator resourceAllocator,
            DeltaTracker deltaTracker, boolean renderOutline, CameraRenderState cameraState,
            Matrix4fc modelViewMatrix, GpuBufferSlice terrainFog, Vector4f fogColor,
            boolean shouldRenderSky, CallbackInfo callbackInfo) {
        ModelViewCaptureRelay.capture(modelViewMatrix);
    }
}
