package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.chunk.*;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import top.ceroxe.mcvulkanrt.bridge.TerrainBridge;
import com.mojang.blaze3d.resource.GraphicsResourceAllocator;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import net.minecraft.client.DeltaTracker;
import org.joml.Matrix4fc;
import org.joml.Vector4f;

@Mixin(LevelRenderer.class)
abstract class TerrainSelectionMixin {
    @Unique private top.ceroxe.mcvulkanrt.diagnostics.RenderCosts.Scope mcvulkanrt$selectionCost;
    @Shadow private SectionRenderDispatcher sectionRenderDispatcher;
    @Shadow @Final private LevelRenderState levelRenderState;

    @Inject(method = "render", at = @At("HEAD"))
    private void camera(GraphicsResourceAllocator allocator, DeltaTracker delta, boolean outline, CameraRenderState camera,
            Matrix4fc view, GpuBufferSlice fog, Vector4f color, boolean sky, CallbackInfo ci) {
        TerrainBridge.camera(camera); TerrainBridge.lighting(levelRenderState);
        top.ceroxe.mcvulkanrt.bridge.FeatureGeometry.begin(camera);
        top.ceroxe.mcvulkanrt.bridge.ShadowEntityGeometry.capture(camera,delta);
    }

    @Inject(method = "render", at = @At("RETURN"))
    private void endWorldFrame(CallbackInfo ci) { top.ceroxe.mcvulkanrt.bridge.FeatureGeometry.end(); }

    @Inject(method = "prepareChunkRenders", at = @At("HEAD"))
    private void begin(Matrix4fc view, CallbackInfoReturnable<ChunkSectionsToRender> cir) {
        mcvulkanrt$selectionCost=top.ceroxe.mcvulkanrt.diagnostics.RenderCosts.begin(top.ceroxe.mcvulkanrt.diagnostics.RenderCosts.Stage.SELECTION);
        TerrainBridge.beginSelection();
    }

    @Redirect(method = "prepareChunkRenders", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/chunk/SectionRenderDispatcher$RenderSection;getSectionMesh()Lnet/minecraft/client/renderer/chunk/SectionMesh;"))
    private SectionMesh select(SectionRenderDispatcher.RenderSection section) {
        var mesh = section.getSectionMesh();
        TerrainBridge.select(section, mesh, sectionRenderDispatcher);
        return mesh;
    }
    @Redirect(method = "prepareChunkRenders", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/chunk/SectionRenderDispatcher$RenderSection;getVisibility(J)F"))
    private float visibility(SectionRenderDispatcher.RenderSection section, long time) {
        float value = section.getVisibility(time); TerrainBridge.visibility(value); return value;
    }
    @Inject(method = "prepareChunkRenders", at = @At("RETURN"))
    private void end(Matrix4fc view, CallbackInfoReturnable<ChunkSectionsToRender> cir) {
        TerrainBridge.endSelection();mcvulkanrt$selectionCost.close();
    }
}
