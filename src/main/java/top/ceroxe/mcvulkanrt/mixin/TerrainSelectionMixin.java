package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.SubmitNodeStorage;
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher;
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
import top.ceroxe.mcvulkanrt.bridge.SectionDrawBindings;
import top.ceroxe.mcvulkanrt.bridge.SectionDrawCommands;
import top.ceroxe.mcvulkanrt.bridge.SectionDrawList;
import top.ceroxe.mcvulkanrt.bridge.SectionUniformBatch;
import net.minecraft.client.renderer.DynamicUniforms;
import net.minecraft.client.renderer.DynamicUniforms.ChunkSectionInfo;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectFunction;
import java.util.EnumMap;
import java.util.List;
import com.mojang.blaze3d.IndexType;
import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.systems.RenderPass;
import java.util.function.BiConsumer;
import top.ceroxe.mcvulkanrt.bridge.TerrainBridge;
import top.ceroxe.mcvulkanrt.bridge.WorldFeatureUpload;
import top.ceroxe.mcvulkanrt.bridge.LiquidMedia;
import com.mojang.blaze3d.resource.GraphicsResourceAllocator;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.textures.GpuSampler;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.client.DeltaTracker;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector4f;

@Mixin(LevelRenderer.class)
abstract class TerrainSelectionMixin {
    @Unique private SectionDrawCommands mcvulkanrt$commands;
    @Unique private static final ChunkSectionLayer[] mcvulkanrt$sectionLayers = ChunkSectionLayer.values();
    @Unique private float mcvulkanrt$sectionVisibility;
    @Unique private final SectionUniformBatch mcvulkanrt$sectionInputs = new SectionUniformBatch();
    @Unique private EnumMap<ChunkSectionLayer, Int2ObjectOpenHashMap<List<RenderPass.Draw<GpuBufferSlice[]>>>> mcvulkanrt$previousGroups;
    @Unique private ChunkSectionsToRender mcvulkanrt$preparedChunks;
    @Unique private final Runnable mcvulkanrt$onWorldVerticesReady = this::mcvulkanrt$prepareChunksBeforeFrameGraph;
    @Shadow @Final private LevelRenderState levelRenderState;
    @Shadow private SectionRenderDispatcher sectionRenderDispatcher;
    @Shadow public abstract ChunkSectionsToRender prepareChunkRenders(Matrix4fc view);

    @Inject(method = "invalidateCompiledGeometry", at = @At("RETURN"))
    private void resourcesReady(CallbackInfo ci) { TerrainBridge.endResourceReload(); }

    @Inject(method = "render", at = @At("HEAD"))
    private void camera(GraphicsResourceAllocator allocator, DeltaTracker delta, boolean outline, CameraRenderState camera,
            Matrix4fc view, GpuBufferSlice fog, Vector4f color, boolean sky, CallbackInfo ci) {
        mcvulkanrt$preparedChunks = null;
        TerrainBridge.beginWorld(); TerrainBridge.camera(camera); TerrainBridge.lighting(levelRenderState);
        top.ceroxe.mcvulkanrt.bridge.FeatureGeometry.begin(camera);
        top.ceroxe.mcvulkanrt.bridge.ShadowEntityGeometry.capture(camera,delta);
        top.ceroxe.mcvulkanrt.bridge.LiquidMedia.begin(camera);
    }

    @WrapOperation(method = "render", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/client/renderer/feature/FeatureRenderDispatcher;prepareFrame(Lnet/minecraft/client/renderer/SubmitNodeStorage;)Lnet/minecraft/client/renderer/feature/FeatureRenderDispatcher$PreparedFrame;"))
    private FeatureRenderDispatcher.PreparedFrame scheduleWorldChunks(FeatureRenderDispatcher features, SubmitNodeStorage nodes,
            Operation<FeatureRenderDispatcher.PreparedFrame> prepare) {
        var upload = (WorldFeatureUpload) features;
        upload.mcvulkanrt$beforeUpload(nodes, mcvulkanrt$onWorldVerticesReady);
        try {
            return prepare.call(features, nodes);
        } finally {
            upload.mcvulkanrt$beforeUpload(null, null);
        }
    }

    @Unique private void mcvulkanrt$prepareChunksBeforeFrameGraph() {
        mcvulkanrt$preparedChunks = prepareChunkRenders(levelRenderState.cameraRenderState.viewRotationMatrix);
    }

    @Redirect(method = "render", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/client/renderer/LevelRenderer;prepareChunkRenders(Lorg/joml/Matrix4fc;)Lnet/minecraft/client/renderer/chunk/ChunkSectionsToRender;"))
    private ChunkSectionsToRender takePreparedChunks(LevelRenderer renderer, Matrix4fc view) {
        var chunks = mcvulkanrt$preparedChunks;
        mcvulkanrt$preparedChunks = null;
        return chunks != null ? chunks : renderer.prepareChunkRenders(view);
    }

    @Inject(method="render",at=@At("RETURN"))
    private void endWorld(CallbackInfo ci){
        try{LiquidMedia.composite();}finally{LiquidMedia.endFrame();OpticalFallbackDraw.end();}
        top.ceroxe.mcvulkanrt.bridge.FeatureGeometry.end();
        TerrainBridge.endWorld();
    }

    @Inject(method = "prepareChunkRenders", at = @At("HEAD"))
    private void begin(Matrix4fc view, CallbackInfoReturnable<ChunkSectionsToRender> cir) {
        mcvulkanrt$sectionInputs.begin(view);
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

    // The outer loop still creates every material group, including empty ones.
    @Redirect(method = "prepareChunkRenders", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/client/renderer/chunk/ChunkSectionLayer;values()[Lnet/minecraft/client/renderer/chunk/ChunkSectionLayer;", ordinal = 0),
            require = 1, allow = 1)
    private ChunkSectionLayer[] mcvulkanrt$drawLayers() { return mcvulkanrt$sectionLayers; }

    @Redirect(method = "prepareChunkRenders", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/client/renderer/chunk/ChunkSectionLayer;values()[Lnet/minecraft/client/renderer/chunk/ChunkSectionLayer;", ordinal = 1),
            require = 1, allow = 1)
    private ChunkSectionLayer[] mcvulkanrt$boundLayers(@Local SectionMesh mesh) {
        if (mesh instanceof SectionDrawBindings.Owner owner) {
            var bindings = owner.mcvulkanrt$drawBindings();
            if (bindings == null) return SectionDrawBindings.noLayers();
            if (bindings.belongsTo(((SectionDrawBindings.Dispatcher) (Object) sectionRenderDispatcher).mcvulkanrt$stagingBuffer())) {
                return bindings.drawableLayers();
            }
        }
        return mcvulkanrt$sectionLayers;
    }

    // Only the redirected ChunkSectionInfo constructor receives this marker. The actual
    // view has already been captured once at method entry.
    @Redirect(method = "prepareChunkRenders", at = @At(value = "NEW", target =
            "(Lorg/joml/Matrix4fc;)Lorg/joml/Matrix4f;"), require = 1, allow = 1)
    private Matrix4f mcvulkanrt$sectionView(Matrix4fc view) { return SectionUniformBatch.VIEW_MARKER; }
    @Redirect(method = "prepareChunkRenders", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/chunk/SectionRenderDispatcher$RenderSection;getVisibility(J)F"))
    private float visibility(SectionRenderDispatcher.RenderSection section, long time) {
        return mcvulkanrt$sectionVisibility=section.getVisibility(time);
    }

    // Keep MC's traversal and admission hooks. Only replace its temporary uniform list payload.
    @Redirect(method = "prepareChunkRenders", at = @At(value = "INVOKE", target =
            "Ljava/util/List;size()I"), require = 1, allow = 1)
    private int mcvulkanrt$sectionCount(List<ChunkSectionInfo> ignored) { return mcvulkanrt$sectionInputs.size(); }

    @Redirect(method = "prepareChunkRenders", at = @At(value = "NEW", target =
            "(Lorg/joml/Matrix4fc;IIIFII)Lnet/minecraft/client/renderer/DynamicUniforms$ChunkSectionInfo;"),
            require = 1, allow = 1)
    private ChunkSectionInfo mcvulkanrt$stageSection(Matrix4fc view, int x, int y, int z, float visibility, int width, int height) {
        mcvulkanrt$sectionInputs.add(x, y, z, visibility, width, height);
        return SectionUniformBatch.STAGED_INFO;
    }

    @Redirect(method = "prepareChunkRenders", at = @At(value = "INVOKE", target =
            "Ljava/util/List;add(Ljava/lang/Object;)Z", ordinal = 0), require = 1, allow = 1)
    private boolean mcvulkanrt$stagedSection(List<ChunkSectionInfo> ignored, Object staged) { return true; }

    @Redirect(method = "prepareChunkRenders", at = @At(value = "INVOKE", target =
            "Ljava/util/List;toArray([Ljava/lang/Object;)[Ljava/lang/Object;"), require = 1, allow = 1)
    private Object[] mcvulkanrt$stagedInfos(List<ChunkSectionInfo> ignored, Object[] empty) { return SectionUniformBatch.NO_INFOS; }

    @Redirect(method = "prepareChunkRenders", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/client/renderer/DynamicUniforms;writeChunkSections([Lnet/minecraft/client/renderer/DynamicUniforms$ChunkSectionInfo;)[Lcom/mojang/blaze3d/buffers/GpuBufferSlice;"),
            require = 1, allow = 1)
    private GpuBufferSlice[] mcvulkanrt$writeSections(DynamicUniforms uniforms, ChunkSectionInfo[] ignored) {
        // Vanilla has finished admissions and released the section dispatcher lock here.
        // The native worker can start while the raster path uploads uniforms and seals draw lists.
        TerrainBridge.endSelection();
        var storage = ((SectionUniformBatch.Access) (Object) uniforms).mcvulkanrt$chunkSections();
        return ((SectionUniformBatch.Writer) (Object) storage).mcvulkanrt$writeSections(mcvulkanrt$sectionInputs);
    }

    @WrapOperation(method = "prepareChunkRenders", at = @At(value = "INVOKE", target =
            "Lit/unimi/dsi/fastutil/ints/Int2ObjectOpenHashMap;computeIfAbsent(ILit/unimi/dsi/fastutil/ints/Int2ObjectFunction;)Ljava/lang/Object;"),
            require = 1, allow = 1)
    private Object mcvulkanrt$drawList(Int2ObjectOpenHashMap<List<RenderPass.Draw<GpuBufferSlice[]>>> groups, int hash,
            Int2ObjectFunction<List<RenderPass.Draw<GpuBufferSlice[]>>> factory, Operation<Object> lookup,
            @Local ChunkSectionLayer layer) {
        var current = groups.get(hash);
        if (current != null) return current;
        var previous = mcvulkanrt$previousGroups == null ? null : mcvulkanrt$previousGroups.get(layer);
        var building = new SectionDrawList<>(previous == null ? null : previous.get(hash));
        groups.put(hash, building);
        return building;
    }
    @WrapOperation(method = "prepareChunkRenders", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/client/renderer/chunk/SectionRenderDispatcher;getRenderSectionSlice(Lnet/minecraft/client/renderer/chunk/SectionMesh;Lnet/minecraft/client/renderer/chunk/ChunkSectionLayer;)Lnet/minecraft/client/renderer/chunk/SectionRenderDispatcher$RenderSectionBufferSlice;"))
    private SectionRenderDispatcher.RenderSectionBufferSlice drawBinding(SectionRenderDispatcher dispatcher,
            SectionMesh mesh, ChunkSectionLayer layer, Operation<SectionRenderDispatcher.RenderSectionBufferSlice> lookup) {
        if (mesh instanceof SectionDrawBindings.Owner owner) {
            SectionDrawBindings bindings = owner.mcvulkanrt$drawBindings();
            if (bindings == null) return null;
            if (bindings.belongsTo(((SectionDrawBindings.Dispatcher) (Object) dispatcher).mcvulkanrt$stagingBuffer())) {
                return bindings.draw(layer.ordinal());
            }
        }
        return lookup.call(dispatcher, mesh, layer);
    }
    // MC 26.2's constructor lambda captures only finalUboIndex. Resolve it against the
    // uniform array supplied at execution, even if this command survives several frames.
    @Redirect(method = "prepareChunkRenders", at = @At(value = "NEW", target =
            "(ILcom/mojang/blaze3d/buffers/GpuBuffer;Lcom/mojang/blaze3d/buffers/GpuBuffer;Lcom/mojang/blaze3d/IndexType;IIILjava/util/function/BiConsumer;)Lcom/mojang/blaze3d/systems/RenderPass$Draw;"),
            require = 1, allow = 1)
    private RenderPass.Draw<GpuBufferSlice[]> mcvulkanrt$sectionCommand(int slot, GpuBuffer vertices, GpuBuffer indices,
            IndexType indexType, int first, int count, int base, BiConsumer<GpuBufferSlice[], RenderPass.UniformUploader> ignored,
            @Local SectionRenderDispatcher.RenderSectionBufferSlice slice, @Local(name = "finalUboIndex") int uboIndex) {
        if (mcvulkanrt$commands == null) mcvulkanrt$commands = new SectionDrawCommands();
        return mcvulkanrt$commands.resolve((SectionDrawCommands.Slice) (Object) slice, uboIndex, slot,
                vertices, indices, indexType, first, count, base);
    }
    @Inject(method="prepareChunkRenders",at=@At(value="INVOKE",target="Lnet/minecraft/client/renderer/chunk/ChunkSectionLayer;pipeline()Lcom/mojang/blaze3d/pipeline/RenderPipeline;"))
    private void admitted(Matrix4fc view,CallbackInfoReturnable<ChunkSectionsToRender> cir,
            @Local SectionMesh mesh,@Local ChunkSectionLayer layer,@Local SectionMesh.SectionDraw draw,@Local BlockPos origin){
        TerrainBridge.admitted(mesh,layer,draw,origin,mcvulkanrt$sectionVisibility);
    }
    @Inject(method = "prepareChunkRenders", at = @At("RETURN"))
    private void end(Matrix4fc view, CallbackInfoReturnable<ChunkSectionsToRender> cir) {
        var groups = cir.getReturnValue().drawGroupsPerLayer();
        for (var layer : groups.values()) {
            for (var group : layer.int2ObjectEntrySet()) {
                if (group.getValue() instanceof SectionDrawList<RenderPass.Draw<GpuBufferSlice[]>> building) {
                    group.setValue(building.snapshot());
                }
            }
        }
        mcvulkanrt$previousGroups = groups;
    }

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
