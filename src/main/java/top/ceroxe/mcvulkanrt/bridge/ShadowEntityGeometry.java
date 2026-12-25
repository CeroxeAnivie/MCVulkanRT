package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.vertex.*;
import java.util.LinkedHashMap;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.renderer.SubmitNodeStorage;
import net.minecraft.client.renderer.block.BlockQuadOutput;
import net.minecraft.client.renderer.block.ModelBlockRenderer;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher;
import net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.feature.*;
import net.minecraft.client.renderer.feature.submit.SubmitNode;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.Direction;
import net.minecraft.util.ARGB;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.entity.BlockEntity;
import top.ceroxe.mcvulkanrt.lighting.EntityLightStates;
import top.ceroxe.mcvulkanrt.RenderControl;
import top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming;
import top.ceroxe.mcvulkanrt.mixin.BufferBuilderAccess;

/** Reuse vanilla's animated models and equipment; submit only owned CPU geometry, never raster draws. */
public final class ShadowEntityGeometry {
    private ShadowEntityGeometry() {}
    private static final class Builder {
        final ByteBufferBuilder bytes=new ByteBufferBuilder(4096);
        final BufferBuilder vertices;
        final boolean traced;
        String origin;
        int firstVertex;
        final List<RetainedFeatureCapture.Span> sources=new ArrayList<>();
        Object sourceOwner,sourceSubmit;
        int sourceFirst;
        Builder(RenderType type){
            vertices=new BufferBuilder(bytes,type.primitiveTopology(),type.format());
            var depth=type.pipeline().getDepthStencilState();
            var format=type.format();
            traced=ComponentTiming.ENABLED&&!type.isOutline()&&depth!=null&&depth.writeDepth()
                &&(type.primitiveTopology()==com.mojang.blaze3d.PrimitiveTopology.QUADS||type.primitiveTopology()==com.mojang.blaze3d.PrimitiveTopology.TRIANGLES)
                &&format.contains("Normal")&&format.contains("UV0")&&format.contains("Position")
                &&format.getElement("Position").format()==com.mojang.blaze3d.GpuFormat.RGB32_FLOAT;
        }
        void origin(String next){
            if(!traced||origin==next)return;
            int end=((BufferBuilderAccess)(Object)vertices).mcvulkanrt$vertices();
            if(origin!=null&&end>firstVertex)ComponentTiming.count(origin,end-firstVertex);
            origin=next;
            firstVertex=end;
        }
        void source(Object owner,Object submit){
            if(sourceSubmit==submit)return;
            finishSource();
            sourceOwner=owner;sourceSubmit=submit;
        }
        void finishSource(){
            int end=((BufferBuilderAccess)(Object)vertices).mcvulkanrt$vertices();
            if(end>sourceFirst)sources.add(new RetainedFeatureCapture.Span(sourceOwner,sourceFirst,end));
            sourceFirst=end;
        }
    }
    private static final Direction[] BLOCK_FACES=Direction.values();
    // Render thread only. PoseStack keeps one pair of matrices per visited model depth.
    private static PoseStack spareModelPose;
    private static volatile int capturedEntities;
    public static int capturedEntities() { return capturedEntities; }

    public static void capture(CameraRenderState camera, DeltaTracker delta,List<BlockEntityRenderState> rasterBlockEntities) {
        capturedEntities=0;
        var client=Minecraft.getInstance();
        if (client.level == null || !FeatureGeometry.captureEnabled() || RenderControl.disabled()) return;
        long started=top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.start();
        try {
        var dispatcher=client.getEntityRenderDispatcher();
        var submits=new SubmitNodeStorage();
        var pose=new PoseStack();
        Map<RenderType,Builder> buffers=new LinkedHashMap<>();
        try {
        for(var entity:client.level.entitiesForRendering()) {
            // Visible meshes are copied from MC's actual prepared draws. Supplement
            // only missing models; view-frustum rejection must not erase shadows.
            // The client-owned renderable set is the lifetime bound. A sphere
            // of one render-distance radius incorrectly drops occupied corners
            // of the loaded square before any ray-contribution test.
            if(entity==client.getCameraEntity() || EntityLightStates.nativeVisible(entity)) continue;
            if(entity.isSpectator() || entity.isRemoved()) continue;
            // Match LevelExtractor's first-frame interpolation for entities omitted by raster culling.
            if(entity.tickCount==0){entity.xOld=entity.getX();entity.yOld=entity.getY();entity.zOld=entity.getZ();}
            float partial=delta.getGameTimeDeltaPartialTick(!client.level.tickRateManager().isEntityFrozen(entity));
            var state=extractShadowOnly(dispatcher,entity,partial);
            dispatcher.submit(state,camera,state.x-camera.pos.x,state.y-camera.pos.y,state.z-camera.pos.z,pose,submits);
            capturedEntities++;
        }
        // The local camera entity is not guaranteed to be in entitiesForRendering().
        var local=client.getCameraEntity();
        if(client.options.getCameraType().isFirstPerson() && local!=null && !local.isSpectator() && !local.isRemoved()
                 && !EntityLightStates.nativeVisible(local)) {
            float partial=delta.getGameTimeDeltaPartialTick(!client.level.tickRateManager().isEntityFrozen(local));
            var state=extractShadowOnly(dispatcher,local,partial);
            dispatcher.submit(state,camera,state.x-camera.pos.x,state.y-camera.pos.y,state.z-camera.pos.z,pose,submits);
            capturedEntities++;
        }
            supplementBlockEntities(client,camera,delta,rasterBlockEntities,pose,submits);
            submits.drainPhases(phase->phase.sortInto((node,ordered)->copy(node,buffers,client)));
            for(var entry:buffers.entrySet()) {
                entry.getValue().finishSource();
                if(ComponentTiming.ENABLED)entry.getValue().origin(null);
                try(var mesh=entry.getValue().vertices.build()) {
                    RigidFeatureCapture.flushing(entry.getValue().vertices);
                    if(mesh!=null) FeatureGeometry.captureShadow(entry.getKey(),mesh,entry.getValue().sources);
                    RigidFeatureCapture.flushed(entry.getValue().vertices);
                }
            }
        } finally {
            submits.getSubmitsPerOrder().clear();
            for(var builder:buffers.values()) builder.bytes.close();
        }
        } finally {top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.end("entity.nativeSupplement.inclusive",started);}
    }
    private static void supplementBlockEntities(Minecraft client,CameraRenderState camera,DeltaTracker delta,
            List<BlockEntityRenderState> raster,PoseStack pose,SubmitNodeStorage submits){
        var seen=new HashSet<net.minecraft.core.BlockPos>();
        for(var state:raster)seen.add(state.blockPos);
        var dispatcher=client.getBlockEntityRenderDispatcher();
        float partial=delta.getGameTimeDeltaPartialTick(false);
        Consumer<BlockEntity> capture=blockEntity->{
            var pos=blockEntity.getBlockPos();
            if(blockEntity.isRemoved()||seen.contains(pos)||client.level.getBlockEntity(pos)!=blockEntity)return;
            // Preserve the dispatcher validity and authored extraction, but
            // not the raster distance test: even remote geometry can block sun.
            var state=extractBlockEntity(dispatcher,blockEntity,partial,camera);
            if(state==null)return;
            seen.add(pos);
            pose.pushPose();
            try{
                pose.translate(pos.getX()-camera.pos.x,pos.getY()-camera.pos.y,pos.getZ()-camera.pos.z);
                FeatureGeometry.submitFrom(blockEntity,()->dispatcher.submit(state,pose,submits,camera));
            }finally{pose.popPose();}
        };
        OffscreenTerrain.forEachRenderableBlockEntity(client.level,capture);
        for(var global:client.level.getGloballyRenderedBlockEntities())capture.accept(global);
    }
    private static <E extends BlockEntity,S extends BlockEntityRenderState> S extractBlockEntity(
            BlockEntityRenderDispatcher dispatcher,E entity,float partial,CameraRenderState camera){
        var renderer=dispatcher.<E,S>getRenderer(entity);
        if(renderer==null||!entity.hasLevel()||!entity.getType().isValid(entity.getBlockState()))return null;
        S state=renderer.createRenderState();
        renderer.extractRenderState(entity,state,partial,camera.pos,null);
        return state;
    }
    private static EntityRenderState extractShadowOnly(EntityRenderDispatcher dispatcher,Entity entity,float partial){
        EntityRenderer<?,?> renderer;boolean supported;
        try {renderer=dispatcher.getRenderer(entity);supported=ShadowOnlyRendererPolicy.supported(renderer);}
        catch(RuntimeException|LinkageError unsafe){
            top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.count("entity.shadowOnly.preservedExtractions",1);
            return dispatcher.extractEntity(entity,partial);
        }
        top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.count(
                supported?"entity.shadowOnly.eligibleExtractions":"entity.shadowOnly.preservedExtractions",1);
        // Preserve native dispatcher error handling and owner/light-state capture.
        // The scope ends before submit, drain, animation, or any ordinary world rendering.
        try(var ignored=ShadowOnlyExtraction.open(supported?renderer:null)){
            return dispatcher.extractEntity(entity,partial);
        }
    }
    private static VertexConsumer buffer(RenderType type,Map<RenderType,Builder> buffers,String origin,Object owner,Object submit) {
        var target=buffers.computeIfAbsent(type,Builder::new);
        target.source(owner==null?type:owner,submit);
        if(ComponentTiming.ENABLED)target.origin(origin);
        var builder=target.vertices;
        RigidFeatureCapture.track(builder,type);return builder;
    }
    private static <S> void model(ModelFeatureRenderer.Submit<S> submit,Map<RenderType,Builder> buffers,Object owner) {
        var vertices=buffer(submit.renderType(),buffers,"entity.shadowVertices.model",owner,submit);
        if(submit.sheetedDecalPose()!=null)vertices=new SheetedDecalTextureGenerator(vertices,submit.sheetedDecalPose(),1f);
        else if(submit.sprite()!=null) vertices=submit.sprite().wrap(vertices);
        // Decal UVs depend on the current pose and must use the exact vanilla output.
        if(submit.sheetedDecalPose()!=null){renderShadowModel(submit,vertices);return;}
        var previous=ModelPartGeometry.beginShadow(submit,vertices);
        try {
            renderShadowModel(submit,vertices);
        } finally {
            ModelPartGeometry.end(previous);
        }
    }
    static <S> void renderShadowModel(ModelFeatureRenderer.Submit<S> submit,VertexConsumer vertices) {
        var pose=spareModelPose;
        if(pose==null)pose=new PoseStack();
        // A nested submit needs a separate stack until this model returns.
        spareModelPose=null;
        pose.last().set(submit.pose());
        try {
            submit.model().setupAnim(submit.state());
            submit.model().renderToBuffer(pose,vertices,submit.lightCoords(),submit.overlayCoords(),submit.tintedColor());
        } finally {
            // A failed ModelPart.render can leave one or more pushed poses.
            if(pose.isEmpty())spareModelPose=pose;
        }
    }
    private static void copy(SubmitNode submit,Map<RenderType,Builder> buffers,Minecraft client) {
        var owner=FeatureCaptureSources.owner(submit);
        if(submit instanceof ModelFeatureRenderer.Submit<?> model) model(model,buffers,owner);
        else if(submit instanceof CustomFeatureRenderer.Submit custom)
            custom.customGeometryRenderer().render(custom.pose(),buffer(custom.renderType(),buffers,"entity.shadowVertices.custom",owner,submit));
        else if(submit instanceof ItemFeatureRenderer.Submit item) {
            var quadInstance=new QuadInstance();quadInstance.setLightCoords(item.lightCoords());quadInstance.setOverlayCoords(item.overlayCoords());
            for(var quad:item.quads()) {
                var material=quad.materialInfo();int tint=material.tintIndex();
                quadInstance.setColor(material.isTinted() && tint>=0 && tint<item.tintLayers().length?item.tintLayers()[tint]:-1);
                buffer(material.itemRenderType(),buffers,"entity.shadowVertices.item",owner,submit).putBakedQuad(item.pose(),quad,quadInstance);
            }
        }
        else if(submit instanceof BlockModelFeatureRenderer.Submit block) block(block,buffers,owner);
        else if(submit instanceof MovingBlockFeatureRenderer.Submit moving) movingBlock(moving,buffers,owner,client);
    }
    private static void movingBlock(MovingBlockFeatureRenderer.Submit submit,Map<RenderType,Builder> buffers,Object owner,Minecraft client){
        var moving=submit.movingBlockRenderState();var state=moving.blockState;
        var model=client.getModelManager().getBlockStateModelSet().get(state);
        boolean cutoutLeaves=client.options.cutoutLeaves().get();
        boolean opaque=ModelBlockRenderer.forceOpaque(cutoutLeaves,state);
        var renderer=new ModelBlockRenderer(client.options.ambientOcclusion().get(),false,client.getBlockColors());
        var pose=new PoseStack();pose.mulPose(submit.pose());
        BlockQuadOutput output=(x,y,z,quad,instance)->{
            var layer=opaque?ChunkSectionLayer.SOLID:quad.materialInfo().layer();
            var type=switch(layer){
                case SOLID->RenderTypes.solidMovingBlock();
                case CUTOUT->RenderTypes.cutoutMovingBlock();
                case TRANSLUCENT->RenderTypes.translucentMovingBlock();
            };
            pose.pushPose();
            try{
                pose.translate(x,y,z);
                buffer(type,buffers,"entity.shadowVertices.movingBlock",owner,submit).putBakedQuad(pose.last(),quad,instance);
            }finally{pose.popPose();}
        };
        // Same model, quad tint/light and seed as MovingBlockFeatureRenderer, without outlines or raster output.
        renderer.tesselateBlock(output,0,0,0,moving,moving.blockPos,state,model,state.getSeed(moving.randomSeedPos));
    }
    private static void block(BlockModelFeatureRenderer.Submit submit,Map<RenderType,Builder> buffers,Object owner) {
        VertexConsumer vertices=buffer(submit.renderType(),buffers,"entity.shadowVertices.block",owner,submit);
        if(submit.sheetedDecalPose()!=null)
            vertices=new SheetedDecalTextureGenerator(vertices,submit.sheetedDecalPose(),1f);
        final var output=vertices;
        var pose=submit.pose();var quadInstance=new QuadInstance();
        quadInstance.setLightCoords(submit.lightCoords());quadInstance.setOverlayCoords(submit.overlayCoords());
        var tintLayers=submit.tintLayers();int tintColor=submit.tintColor();
        for(var part:submit.modelParts())forEachBlockQuad(part,quad->{
            quadInstance.setColor(blockColor(tintColor,tintLayers,quad));
            output.putBakedQuad(pose,quad,quadInstance);
        });
    }
    static void forEachBlockQuad(BlockStateModelPart part,Consumer<BakedQuad> consumer) {
        for(var direction:BLOCK_FACES)for(var quad:part.getQuads(direction))consumer.accept(quad);
        for(var quad:part.getQuads(null))consumer.accept(quad);
    }
    static int blockColor(int tintColor,int[] tintLayers,BakedQuad quad) {
        int tint=quad.materialInfo().tintIndex();
        return tint>=0&&tint<tintLayers.length?ARGB.multiply(tintColor,tintLayers[tint]):tintColor;
    }
}
