package top.ceroxe.mcvulkanrt.mixin;

import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.QuadInstance;
import com.mojang.blaze3d.vertex.VertexSorting;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Share;
import com.llamalad7.mixinextras.sugar.Local;
import com.llamalad7.mixinextras.sugar.ref.LocalRef;
import com.llamalad7.mixinextras.sugar.ref.LocalIntRef;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.minecraft.client.renderer.SectionBufferBuilderPack;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.RenderSectionRegion;
import net.minecraft.client.renderer.chunk.SectionCompiler;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import top.ceroxe.mcvulkanrt.bridge.OpticalBlockMaterials;
import top.ceroxe.mcvulkanrt.bridge.OpticalFallbackMesh;
import top.ceroxe.mcvulkanrt.bridge.OpticalMediumGeometry;
import top.ceroxe.mcvulkanrt.bridge.OpticalMediumMesh;
import top.ceroxe.mcvulkanrt.bridge.OpticalRasterRegion;
import top.ceroxe.mcvulkanrt.bridge.TerrainVertexFrames;
import top.ceroxe.mcvulkanrt.bridge.TerrainCompileSnapshot;
import top.ceroxe.mcvulkanrt.bridge.TerrainRoughness;
import top.ceroxe.mcvulkanrt.bridge.TerrainSectionSnapshot;
import top.ceroxe.mcvulkanrt.bridge.TerrainSurfaceFlags;
import top.ceroxe.mcvulkanrt.bridge.WaterMediumGeometry;
import top.ceroxe.mcvulkanrt.terrain.TerrainFaceSplit;
import top.ceroxe.mcvulkanrt.terrain.TerrainTranslucency;

/** Vanilla and Fabric both obtain terrain writers here, before emitting vertices. */
@Mixin(SectionCompiler.class)
abstract class TerrainSectionCompilerMixin {
    @Unique private OpticalBlockMaterials.Snapshot mcvulkanrt$optics;
    @Unique private boolean mcvulkanrt$packCubeRasterOverride;

    @Inject(method="<init>",at=@At("TAIL"))
    private void pinOpticalProfiles(CallbackInfo ci){
        mcvulkanrt$optics=OpticalBlockMaterials.snapshot();
        // Keep both paths available after compilation so a render setting can switch
        // between the optical surface and the captured original model.
        mcvulkanrt$packCubeRasterOverride = mcvulkanrt$optics.hasPackCubes();
    }

    @WrapMethod(method = "compile")
    private SectionCompiler.Results compileWithSnapshot(SectionPos section, RenderSectionRegion region,
            VertexSorting sorting, SectionBufferBuilderPack builders, Operation<SectionCompiler.Results> compile) {
        if (region instanceof OpticalRasterRegion) return compile.call(section, region, sorting, builders);
        if (region.getClass() != RenderSectionRegion.class) {
            return compile.call(section, rasterView(region), sorting, builders);
        }
        try (var snapshot = new TerrainSectionSnapshot(region, section)) {
            return compile.call(section, rasterView(snapshot), sorting, builders);
        }
    }

    @Unique
    private RenderSectionRegion rasterView(RenderSectionRegion region) {
        return mcvulkanrt$packCubeRasterOverride ? new OpticalRasterRegion(region, mcvulkanrt$optics) : region;
    }

    @WrapOperation(method={"lambda$compile$0","lambda$compile$1"},at=@At(value="INVOKE",
        target="Lcom/mojang/blaze3d/vertex/BufferBuilder;putBlockBakedQuad(FFFLnet/minecraft/client/resources/model/geometry/BakedQuad;Lcom/mojang/blaze3d/vertex/QuadInstance;)V"))
    private void captureMaterial(BufferBuilder writer,float x,float y,float z,BakedQuad quad,QuadInstance instance,Operation<Void> put){
        ((TerrainRoughness.Writer)writer).mcvulkanrt$roughnessQuad(quad.materialInfo().sprite());
        put.call(writer,x,y,z,quad,instance);
    }

    @Unique private static final String MODEL_DRAW = "Lnet/minecraft/client/renderer/block/ModelBlockRenderer;tesselateBlock(Lnet/minecraft/client/renderer/block/BlockQuadOutput;FFFLnet/minecraft/client/renderer/block/BlockAndTintGetter;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/client/renderer/block/dispatch/BlockStateModel;J)V";

    // Only the emitting block owns this receiver. A pumpkin shares its cap texture with unlit
    // pumpkins, and expanding the light box would also exempt neighboring receivers from shadows.
    @Inject(method="compile",at=@At(value="INVOKE",target=MODEL_DRAW))
    private void beginLampModel(CallbackInfoReturnable<SectionCompiler.Results> ci, @Local BlockState state,
            @Local Map<ChunkSectionLayer,BufferBuilder> layers, @Share("lampStart") LocalIntRef first) {
        if (!state.is(Blocks.SEA_LANTERN) && !state.is(Blocks.JACK_O_LANTERN)) { first.set(-1); return; }
        var writer = layers.get(ChunkSectionLayer.SOLID);
        first.set(writer == null ? 0 : ((BufferBuilderAccess)writer).mcvulkanrt$vertices());
    }

    @Inject(method="compile",at=@At(value="INVOKE",target=MODEL_DRAW,shift=At.Shift.AFTER))
    private void endLampModel(CallbackInfoReturnable<SectionCompiler.Results> ci,
            @Local Map<ChunkSectionLayer,BufferBuilder> layers, @Share("lampStart") LocalIntRef first) {
        if (first.get()<0) return;
        var writer = layers.get(ChunkSectionLayer.SOLID);
        if (writer==null) return;
        int count=((BufferBuilderAccess)writer).mcvulkanrt$vertices()-first.get();
        if (count>0) ((TerrainSurfaceFlags.Writer)writer).mcvulkanrt$emissiveVertices(first.get(),count);
    }
    @Inject(method="compile",at=@At("HEAD"))
    private void beginLiquids(SectionPos section,RenderSectionRegion region,VertexSorting sorting,
            SectionBufferBuilderPack builders,CallbackInfoReturnable<SectionCompiler.Results> result,
            @Share("opticalCapture") LocalRef<OpticalMediumGeometry.Capture> captureRef){
        if (region instanceof OpticalRasterRegion raster && raster.isFallback()) return;
        top.ceroxe.mcvulkanrt.bridge.LiquidBoundaryCapture.begin();
        if (WaterMediumGeometry.ENABLED) WaterMediumGeometry.beginSection();
        captureRef.set(new OpticalMediumGeometry.Capture(section,mcvulkanrt$optics));
    }

    @WrapOperation(method = "compile", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/client/renderer/chunk/RenderSectionRegion;getBlockState(Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/block/state/BlockState;"))
    private BlockState captureOpticalCandidate(RenderSectionRegion region, BlockPos pos, Operation<BlockState> read,
            @Share("opticalCapture") LocalRef<OpticalMediumGeometry.Capture> captureRef) {
        var raster = region instanceof OpticalRasterRegion view ? view : null;
        BlockState state = read.call(raster == null ? region : raster.original(),pos);
        var optical=captureRef.get();
        if (optical != null && optical.captures(state)) optical.add(pos);
        return raster == null ? state : raster.compileState(pos, state);
    }

    @WrapOperation(method = "compile", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/core/BlockPos;betweenClosed(Lnet/minecraft/core/BlockPos;Lnet/minecraft/core/BlockPos;)Ljava/lang/Iterable;"))
    private Iterable<BlockPos> compilePositions(BlockPos min, BlockPos max, Operation<Iterable<BlockPos>> positions,
            @Local(argsOnly = true) RenderSectionRegion region) {
        // Replay only omitted models, while lighting and face culling still read the full original neighborhood.
        if (region instanceof OpticalRasterRegion raster && raster.isFallback()) return raster.fallbackPositions();
        return positions.call(min, max);
    }

    @Inject(method="compile",at=@At("RETURN"))
    private void prepareTerrainSnapshot(SectionPos section,RenderSectionRegion region,VertexSorting sorting,
            SectionBufferBuilderPack builders, CallbackInfoReturnable<SectionCompiler.Results> result,
            @Share("opticalCapture") LocalRef<OpticalMediumGeometry.Capture> captureRef){
        var raster = region instanceof OpticalRasterRegion view ? view : null;
        var compiled = result.getReturnValue();
        if (raster != null && raster.isFallback()) {
            mcvulkanrt$splitRasterFaces(compiled, sorting, builders);
            return;
        }
        ((top.ceroxe.mcvulkanrt.bridge.LiquidMesh.Owner)(Object)compiled).mcvulkanrt$liquid(top.ceroxe.mcvulkanrt.bridge.LiquidBoundaryCapture.finish());
        var capture = captureRef.get();
        var original = raster == null ? region : raster.original();
        List<OpticalMediumMesh> media = capture == null ? List.of() : capture.finish(original,section);
        if (WaterMediumGeometry.ENABLED) {
            var water = WaterMediumGeometry.finishSection();
            if (water != null) {
                if (media.isEmpty()) media = List.of(water);
                else {
                    var both = new ArrayList<>(media);
                    both.add(water);
                    media = List.copyOf(both);
                }
            }
        }
        ((TerrainCompileSnapshot)(Object)compiled).mcvulkanrt$prepareTerrain(media);
        mcvulkanrt$splitRasterFaces(compiled, sorting, builders);
        if (raster != null && raster.omittedModels()) {
            var fallback = ((SectionCompiler)(Object)this).compile(section, raster.fallback(), sorting, builders);
            try {
                ((OpticalFallbackMesh.Owner)(Object)compiled).mcvulkanrt$opticalFallback(OpticalFallbackMesh.capture(fallback));
            } finally {
                fallback.release();
            }
        }
    }

    @Unique
    private static void mcvulkanrt$splitRasterFaces(SectionCompiler.Results compiled, VertexSorting sorting,
            SectionBufferBuilderPack builders) {
        var layer = ChunkSectionLayer.TRANSLUCENT;
        var mesh = compiled.renderedLayers.get(layer);
        if (mesh == null || compiled.transparencyState == null || !(sorting instanceof TerrainTranslucency.Camera camera)) return;

        // The RT snapshot has already captured the unsplit geometry and its material flags.
        var raster = TerrainFaceSplit.expand(mesh, compiled.transparencyState, builders.buffer(layer), camera);
        if (raster == null) return;
        compiled.renderedLayers.put(layer, raster.mesh());
        compiled.transparencyState = raster.sorting();
        mesh.close();
    }

    @Inject(method = "getOrBeginLayer", at = @At("RETURN"))
    private void captureOpaqueNormals(Map<ChunkSectionLayer, BufferBuilder> builders, SectionBufferBuilderPack buffers,
            ChunkSectionLayer layer, CallbackInfoReturnable<BufferBuilder> result) {
        if (!layer.translucent()) ((TerrainVertexFrames.Builder)result.getReturnValue()).mcvulkanrt$captureTerrainNormals();
    }
}
