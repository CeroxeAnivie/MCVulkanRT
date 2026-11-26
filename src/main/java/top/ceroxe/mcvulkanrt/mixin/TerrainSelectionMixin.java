package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.chunk.*;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.core.BlockPos;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Final;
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
    @Unique private float mcvulkanrt$sectionVisibility;
    @Shadow @Final private LevelRenderState levelRenderState;

    @Inject(method = "invalidateCompiledGeometry", at = @At("RETURN"))
    private void resourcesReady(CallbackInfo ci) { TerrainBridge.endResourceReload(); }

    @Inject(method = "render", at = @At("HEAD"))
    private void camera(GraphicsResourceAllocator allocator, DeltaTracker delta, boolean outline, CameraRenderState camera,
            Matrix4fc view, GpuBufferSlice fog, Vector4f color, boolean sky, CallbackInfo ci) {
        top.ceroxe.mcvulkanrt.bridge.FeatureGeometry.begin(camera);
        top.ceroxe.mcvulkanrt.bridge.ShadowEntityGeometry.capture(camera,delta);
        top.ceroxe.mcvulkanrt.bridge.LiquidMedia.begin(camera);
        TerrainBridge.beginWorld(); TerrainBridge.camera(camera); TerrainBridge.lighting(levelRenderState);
    }

    @Inject(method="render",at=@At("RETURN"))
    private void endWorld(CallbackInfo ci){top.ceroxe.mcvulkanrt.bridge.LiquidMedia.composite();top.ceroxe.mcvulkanrt.bridge.FeatureGeometry.end();}

    @Inject(method = "prepareChunkRenders", at = @At("HEAD"))
    private void begin(Matrix4fc view, CallbackInfoReturnable<ChunkSectionsToRender> cir) {
        TerrainBridge.beginSelection();
        top.ceroxe.mcvulkanrt.bridge.LiquidMedia.terrainView(view);
    }

    @Redirect(method = "prepareChunkRenders", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/chunk/SectionRenderDispatcher$RenderSection;getSectionMesh()Lnet/minecraft/client/renderer/chunk/SectionMesh;"))
    private SectionMesh select(SectionRenderDispatcher.RenderSection section) {
        var mesh = section.getSectionMesh();
        top.ceroxe.mcvulkanrt.bridge.LiquidMedia.select(section,mesh);
        return mesh;
    }
    @Redirect(method = "prepareChunkRenders", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/chunk/SectionRenderDispatcher$RenderSection;getVisibility(J)F"))
    private float visibility(SectionRenderDispatcher.RenderSection section, long time) {
        return mcvulkanrt$sectionVisibility=section.getVisibility(time);
    }
    @Inject(method="prepareChunkRenders",at=@At(value="INVOKE",target="Lnet/minecraft/client/renderer/chunk/ChunkSectionLayer;pipeline()Lcom/mojang/blaze3d/pipeline/RenderPipeline;"))
    private void admitted(Matrix4fc view,CallbackInfoReturnable<ChunkSectionsToRender> cir,
            @Local SectionMesh mesh,@Local ChunkSectionLayer layer,@Local SectionMesh.SectionDraw draw,@Local BlockPos origin){
        TerrainBridge.admitted(mesh,layer,draw,origin,mcvulkanrt$sectionVisibility);
    }
    @Inject(method = "prepareChunkRenders", at = @At("RETURN"))
    private void end(Matrix4fc view, CallbackInfoReturnable<ChunkSectionsToRender> cir) { TerrainBridge.endSelection(); }
}
