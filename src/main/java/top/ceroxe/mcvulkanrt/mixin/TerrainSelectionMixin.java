package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.SharedConstants;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.SubmitNodeStorage;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher;
import net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher;
import net.minecraft.client.renderer.chunk.*;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.material.FogType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import com.llamalad7.mixinextras.sugar.Local;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import net.minecraft.world.phys.Vec3;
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
import top.ceroxe.mcvulkanrt.terrain.TerrainTranslucency;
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
import top.ceroxe.mcvulkanrt.bridge.CompiledTerrain;
import top.ceroxe.mcvulkanrt.RenderSettings;
import top.ceroxe.mcvulkanrt.terrain.TerrainFogOcclusion;
import top.ceroxe.mcvulkanrt.terrain.TerrainFaceRanges;
import top.ceroxe.mcvulkanrt.bridge.CameraFrame;
import top.ceroxe.mcvulkanrt.bridge.VisibleBlockAnimations;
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
    @Unique private TerrainFogOcclusion mcvulkanrt$fogOcclusion;
    @Unique private boolean mcvulkanrt$collectAnimationUsage;
    @Unique private CameraFrame mcvulkanrt$faceCullingEye;
    @Unique private final TerrainFaceRanges.Selection mcvulkanrt$faceRanges = new TerrainFaceRanges.Selection();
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
        top.ceroxe.mcvulkanrt.bridge.WorldAtmosphere.begin(sky);
        top.ceroxe.mcvulkanrt.bridge.FeatureGeometry.begin(camera);
        top.ceroxe.mcvulkanrt.bridge.ShadowEntityGeometry.capture(camera,delta,levelRenderState.blockEntityRenderStates);
        top.ceroxe.mcvulkanrt.bridge.LiquidMedia.begin(camera);
        // A saturated terrain fragment has the clear fog color. Keep silhouettes in front
        // of a visible sky, and keep the terrain depth needed by the submerged composite.
        boolean fogBackdrop = !sky || camera.fogType == FogType.POWDER_SNOW || camera.fogType == FogType.LAVA
                || camera.entityRenderState.doesMobEffectBlockSky || levelRenderState.skyRenderState.skybox == DimensionType.Skybox.NONE;
        mcvulkanrt$fogOcclusion = RenderSettings.FOG_OCCLUSION.enabled() && fogBackdrop
                && FogRendererAccess.mcvulkanrt$fogEnabled() && !LiquidMedia.submerged()
                ? TerrainFogOcclusion.create(camera.pos, camera.fogData) : null;
    }

    @WrapOperation(method="submitBlockEntities", at=@At(value="INVOKE", target=
            "Lnet/minecraft/client/renderer/blockentity/BlockEntityRenderDispatcher;submit(Lnet/minecraft/client/renderer/blockentity/state/BlockEntityRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;Lnet/minecraft/client/renderer/state/level/CameraRenderState;)V"))
    private void mcvulkanrt$ownBlockEntitySubmit(BlockEntityRenderDispatcher dispatcher, BlockEntityRenderState state,
            PoseStack pose, SubmitNodeCollector nodes, CameraRenderState camera, Operation<Void> submit) {
        if(!RenderSettings.ENTITY_GEOMETRY.enabled()){
            submit.call(dispatcher,state,pose,nodes,camera);return;
        }
        var level=Minecraft.getInstance().level;
        var owner=level==null?null:level.getBlockEntity(state.blockPos);
        top.ceroxe.mcvulkanrt.bridge.FeatureGeometry.submitFrom(owner,()->submit.call(dispatcher,state,pose,nodes,camera));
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
        try{LiquidMedia.composite(); top.ceroxe.mcvulkanrt.bridge.WorldAtmosphere.finish();}finally{top.ceroxe.mcvulkanrt.bridge.WorldFrameCapture.end();LiquidMedia.endFrame();OpticalFallbackDraw.end();}
        mcvulkanrt$fogOcclusion = null;
        mcvulkanrt$faceCullingEye = null;
        top.ceroxe.mcvulkanrt.bridge.FeatureGeometry.end();
        TerrainBridge.endWorld();
    }

    @ModifyExpressionValue(method = "scheduleResort", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/client/renderer/chunk/SectionMesh;isDifferentPointOfView(Lnet/minecraft/client/renderer/chunk/TranslucencyPointOfView;)Z"))
    private boolean scheduleCameraResort(boolean different, @Local(argsOnly = true) SectionRenderDispatcher.RenderSection section,
            @Local(argsOnly = true) Vec3 eye) {
        if (different || !(section.getSectionMesh() instanceof CompiledSectionMesh mesh)) return different;
        var geometry = TerrainTranslucency.of(mesh.getTransparencyState());
        if (geometry == null) return false;
        var origin = section.getRenderOrigin();
        return geometry.needsUpload(TerrainTranslucency.Camera.at(eye, origin.getX(), origin.getY(), origin.getZ()));
    }

    @Inject(method = "prepareChunkRenders", at = @At("HEAD"))
    private void begin(Matrix4fc view, CallbackInfoReturnable<ChunkSectionsToRender> cir) {
        mcvulkanrt$collectAnimationUsage = VisibleBlockAnimations.enabled();
        mcvulkanrt$faceCullingEye = RenderSettings.BLOCK_FACE_CULLING.enabled()
                && !(SharedConstants.DEBUG_HOTKEYS && Minecraft.getInstance().wireframe) ? TerrainBridge.cameraFrame() : null;
        mcvulkanrt$sectionInputs.begin(view);
        TerrainBridge.beginSelection();
        OpticalFallbackDraw.begin(view, levelRenderState.cameraRenderState.pos);
        top.ceroxe.mcvulkanrt.bridge.LiquidMedia.terrainView(view);
    }

    @Redirect(method = "prepareChunkRenders", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/chunk/SectionRenderDispatcher$RenderSection;getSectionMesh()Lnet/minecraft/client/renderer/chunk/SectionMesh;"))
    private SectionMesh select(SectionRenderDispatcher.RenderSection section) {
        var mesh = section.getSectionMesh();
        if (mcvulkanrt$collectAnimationUsage && mesh.hasRenderableLayers()) {
            VisibleBlockAnimations.mark(mesh instanceof VisibleBlockAnimations.Mesh usage ? usage.mcvulkanrt$animationUsage() : null);
        }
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
        VisibleBlockAnimations.flush();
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
            SectionMesh mesh, ChunkSectionLayer layer, Operation<SectionRenderDispatcher.RenderSectionBufferSlice> lookup,
            @Local SectionRenderDispatcher.RenderSection section, @Local SectionMesh.SectionDraw draw,
            @Local BlockPos origin, @Local long now) {
        SectionRenderDispatcher.RenderSectionBufferSlice binding = null;
        if (mesh instanceof SectionDrawBindings.Owner owner) {
            SectionDrawBindings bindings = owner.mcvulkanrt$drawBindings();
            if (bindings == null) return null;
            if (bindings.belongsTo(((SectionDrawBindings.Dispatcher) (Object) dispatcher).mcvulkanrt$stagingBuffer())) {
                binding = bindings.draw(layer.ordinal());
                if (binding == null) return null;
            }
        }
        if (binding == null) binding = lookup.call(dispatcher, mesh, layer);
        if (mcvulkanrt$fogOcclusion != null && binding != null && draw != null && !draw.hasCustomIndexBuffer()
                && (layer == ChunkSectionLayer.SOLID || layer == ChunkSectionLayer.CUTOUT)
                && mesh instanceof CompiledTerrain terrain && terrain.mcvulkanrt$complete()) {
            var geometry = terrain.mcvulkanrt$mesh(layer);
            if (geometry != null && mcvulkanrt$fogOcclusion.covers(origin, geometry)) {
                TerrainBridge.admitted(mesh, layer, draw, origin, section.getVisibility(now));
                return null;
            }
        }
        return binding;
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

    @WrapOperation(method = "prepareChunkRenders", at = @At(value = "INVOKE", ordinal = 1, target =
            "Ljava/util/List;add(Ljava/lang/Object;)Z"), require = 1, allow = 1)
    private boolean appendVisibleFaces(List<RenderPass.Draw<GpuBufferSlice[]>> draws, Object original, Operation<Boolean> append,
            @Local SectionMesh mesh, @Local ChunkSectionLayer layer, @Local BlockPos origin,
            @Local SectionRenderDispatcher.RenderSectionBufferSlice binding) {
        var eye = mcvulkanrt$faceCullingEye;
        if (eye != null && (layer.pipeline() == RenderPipelines.SOLID_TERRAIN || layer.pipeline() == RenderPipelines.CUTOUT_TERRAIN)
                && mesh instanceof CompiledTerrain terrain && terrain.mcvulkanrt$complete()) {
            @SuppressWarnings("unchecked") var draw = (RenderPass.Draw<GpuBufferSlice[]>) original;
            var geometry = terrain.mcvulkanrt$mesh(layer);
            if (draw.indexBuffer() == null && geometry != null && geometry.indexCount() == draw.indexCount()) {
                var ranges = geometry.faceRanges();
                var selected = mcvulkanrt$faceRanges;
                if (ranges != null && ranges.select(eye.x() - origin.getX(), eye.y() - origin.getY(), eye.z() - origin.getZ(), selected)) {
                    var cache = (SectionDrawCommands.Slice) (Object) binding;
                    if (selected.firstCount > 0) append.call(draws, cache.mcvulkanrt$faceDraw(draw, 0, selected.first, selected.firstCount));
                    if (selected.secondCount > 0) append.call(draws, cache.mcvulkanrt$faceDraw(draw, 1, selected.second, selected.secondCount));
                    return selected.firstCount > 0 || selected.secondCount > 0;
                }
            }
        }
        return append.call(draws, original);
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
                || !LiquidMedia.dielectricSurfaceEnabled());
    }
}
