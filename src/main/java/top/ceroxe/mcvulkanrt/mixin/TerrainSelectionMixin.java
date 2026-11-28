package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.chunk.*;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Util;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import top.ceroxe.mcvulkanrt.bridge.OpticalFallbackDraw;
import top.ceroxe.mcvulkanrt.bridge.OpticalFallbackMesh;
import top.ceroxe.mcvulkanrt.bridge.TerrainBridge;
import top.ceroxe.mcvulkanrt.bridge.LiquidMedia;
import com.mojang.blaze3d.resource.GraphicsResourceAllocator;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.textures.GpuSampler;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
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
        TerrainBridge.beginWorld(); TerrainBridge.camera(camera); TerrainBridge.lighting(levelRenderState);
        top.ceroxe.mcvulkanrt.bridge.FeatureGeometry.begin(camera);
        top.ceroxe.mcvulkanrt.bridge.ShadowEntityGeometry.capture(camera,delta);
        top.ceroxe.mcvulkanrt.bridge.LiquidMedia.begin(camera);
    }

    @Inject(method="render",at=@At("RETURN"))
    private void endWorld(CallbackInfo ci){
        try{LiquidMedia.composite();}finally{LiquidMedia.endFrame();OpticalFallbackDraw.end();}
        top.ceroxe.mcvulkanrt.bridge.FeatureGeometry.end();
        TerrainBridge.endWorld();
    }

    @Inject(method = "prepareChunkRenders", at = @At("HEAD"))
    private void begin(Matrix4fc view, CallbackInfoReturnable<ChunkSectionsToRender> cir) {
        TerrainBridge.beginSelection();
        OpticalFallbackDraw.begin(view);
        top.ceroxe.mcvulkanrt.bridge.LiquidMedia.terrainView(view);
    }

    @Redirect(method = "prepareChunkRenders", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/chunk/SectionRenderDispatcher$RenderSection;getSectionMesh()Lnet/minecraft/client/renderer/chunk/SectionMesh;"))
    private SectionMesh select(SectionRenderDispatcher.RenderSection section) {
        var mesh = section.getSectionMesh();
        top.ceroxe.mcvulkanrt.bridge.LiquidMedia.select(section,mesh);
        if (mesh instanceof OpticalFallbackMesh.Owner owner) {
            var fallback = owner.mcvulkanrt$opticalFallback();
            if (!fallback.isEmpty()) {
                var origin = section.getRenderOrigin();
                OpticalFallbackDraw.select(fallback, origin.getX(), origin.getY(), origin.getZ(),
                        section.getVisibility(Util.getMillis()));
            }
        }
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

    @WrapOperation(method = "lambda$addMainPass$0", at = @At(value = "INVOKE", ordinal = 0, target =
            "Lnet/minecraft/client/renderer/chunk/ChunkSectionsToRender;renderGroup(Lnet/minecraft/client/renderer/chunk/ChunkSectionLayerGroup;Lcom/mojang/blaze3d/textures/GpuSampler;)V"))
    private void bindFallbackAtlas(ChunkSectionsToRender chunks, ChunkSectionLayerGroup group, GpuSampler sampler,
            Operation<Void> draw) {
        if (OpticalFallbackDraw.hasModels()) OpticalFallbackDraw.bindAtlas(chunks.textureView(), sampler);
        draw.call(chunks, group, sampler);
    }

    @Inject(method = "lambda$addMainPass$0", at = @At(value = "INVOKE", shift = At.Shift.AFTER, target =
            "Lnet/minecraft/client/renderer/feature/FeatureRenderDispatcher$PreparedFrame;executeSolid()V"))
    private void fallbackBeforeDepthCopies(CallbackInfo ci) {
        // If an earlier display hook drew these models already, the draw is a no-op.
        // Depth is still copied into the particles/translucent targets after this point.
        if (mcvulkanrt$missingOpticalPlane()) OpticalFallbackDraw.drawOpaque();
    }

    @WrapOperation(method = "lambda$addMainPass$0", at = @At(value = "INVOKE", ordinal = 1, target =
            "Lnet/minecraft/client/renderer/chunk/ChunkSectionsToRender;renderGroup(Lnet/minecraft/client/renderer/chunk/ChunkSectionLayerGroup;Lcom/mojang/blaze3d/textures/GpuSampler;)V"))
    private void fallbackTranslucentModels(ChunkSectionsToRender chunks, ChunkSectionLayerGroup group, GpuSampler sampler,
            Operation<Void> draw) {
        draw.call(chunks, group, sampler);
        if (mcvulkanrt$missingOpticalPlane()) OpticalFallbackDraw.drawTranslucent();
    }

    @Unique private static boolean mcvulkanrt$missingOpticalPlane() {
        return OpticalFallbackDraw.hasModels() && (!TerrainBridge.worldPresented() || LiquidMedia.dielectricRadiance() == null
                || !LiquidMedia.enabled() || Boolean.getBoolean("mcvulkanrt.disableLiquidSurface")
                || Boolean.getBoolean("mcvulkanrt.liquidShowNormals"));
    }
}
