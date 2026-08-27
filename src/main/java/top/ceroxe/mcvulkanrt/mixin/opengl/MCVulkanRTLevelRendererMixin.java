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
import top.ceroxe.mcvulkanrt.bridge.SemanticCaptureCoordinator;

/** Captures the complete LevelRenderer model-view matrix at its real boundary. */
@Mixin(value = LevelRenderer.class, remap = false)
public abstract class MCVulkanRTLevelRendererMixin {
    @Inject(method = "render", at = @At("HEAD"), remap = false)
    private void mcvulkanrt$viewMatrix(GraphicsResourceAllocator resourceAllocator, DeltaTracker deltaTracker,
            boolean renderOutline, CameraRenderState cameraState, Matrix4fc modelViewMatrix,
            GpuBufferSlice terrainFog, Vector4f fogColor, boolean shouldRenderSky, CallbackInfo callback) {
        float[] values = new float[16];
        modelViewMatrix.get(values);
        float[] projection = new float[16];
        cameraState.projectionMatrix.get(projection);
        SemanticCaptureCoordinator.get().recordViewState(values, projection,
                cameraState.pos.x(), cameraState.pos.y(), cameraState.pos.z(),
                cameraState.xRot, cameraState.yRot, cameraState.depthFar);
    }

    @Inject(method = "render", at = @At("TAIL"), remap = false)
    private void mcvulkanrt$worldEnd(GraphicsResourceAllocator resourceAllocator, DeltaTracker deltaTracker,
            boolean renderOutline, CameraRenderState cameraState, Matrix4fc modelViewMatrix,
            GpuBufferSlice terrainFog, Vector4f fogColor, boolean shouldRenderSky, CallbackInfo callback) {
        SemanticCaptureCoordinator.get().endWorld();
    }
}
