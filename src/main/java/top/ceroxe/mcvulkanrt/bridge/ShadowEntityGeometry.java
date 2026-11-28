package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.vertex.*;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Consumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.renderer.SubmitNodeStorage;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.feature.*;
import net.minecraft.client.renderer.feature.submit.SubmitNode;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.Direction;
import net.minecraft.util.ARGB;
import net.minecraft.world.entity.Entity;
import top.ceroxe.mcvulkanrt.lighting.EntityLightStates;
import top.ceroxe.mcvulkanrt.renderer.CasterFrustum;

/** Reuse vanilla's animated models and equipment; submit only owned CPU geometry, never raster draws. */
public final class ShadowEntityGeometry {
    private ShadowEntityGeometry() {}
    private record Builder(ByteBufferBuilder bytes, BufferBuilder vertices) {}
    private static final Direction[] BLOCK_FACES=Direction.values();
    private static volatile int capturedEntities;
    public static int capturedEntities() { return capturedEntities; }

    public static void capture(CameraRenderState camera, DeltaTracker delta) {
        capturedEntities=0;
        var client=Minecraft.getInstance();
        if(client.level==null || Boolean.getBoolean("mcvulkanrt.featureGeometryDisabled") || Boolean.getBoolean("mcvulkanrt.disabled")) return;
        long started=top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.start();
        try {
        var dispatcher=client.getEntityRenderDispatcher();
        float range=client.options.renderDistance().get()*16f;
        var cameraFrame=TerrainBridge.cameraFrame();
        var frustum=cameraFrame==null?null:new CasterFrustum(cameraFrame);
        var environment=TerrainBridge.environment();
        var sun=new ShadowCasterVolume.Direction(-environment.sunDirectionX(),-environment.sunDirectionY(),
                -environment.sunDirectionZ(),environment.sunIntensity()>0);
        var moonLight=TerrainBridge.moonlight();
        var moon=moonLight==null?new ShadowCasterVolume.Direction(0,0,0,false):
                new ShadowCasterVolume.Direction(moonLight.x(),moonLight.y(),moonLight.z(),moonLight.weight()>0);
        var submits=new SubmitNodeStorage();
        var pose=new PoseStack();
        for(var entity:client.level.entitiesForRendering()) {
            // Visible meshes are copied from MC's actual prepared draws. Supplement
            // only missing models; view-frustum rejection must not erase shadows.
            if(entity==client.getCameraEntity() || entity.distanceToSqr(camera.pos)>range*range
                    || EntityLightStates.nativeVisible(entity)) continue;
            if(entity.isSpectator() || entity.isRemoved()) continue;
            if(outsideCasterFrustum(dispatcher,entity,frustum,sun,moon))continue;
            float partial=delta.getGameTimeDeltaPartialTick(!client.level.tickRateManager().isEntityFrozen(entity));
            var state=extractShadowOnly(dispatcher,entity,partial);
            dispatcher.submit(state,camera,state.x-camera.pos.x,state.y-camera.pos.y,state.z-camera.pos.z,pose,submits);
            capturedEntities++;
        }
        // The local camera entity is not guaranteed to be in entitiesForRendering().
        var local=client.getCameraEntity();
        if(client.options.getCameraType().isFirstPerson() && local!=null && !local.isSpectator() && !local.isRemoved()
                && !EntityLightStates.nativeVisible(local)&&!outsideCasterFrustum(dispatcher,local,frustum,sun,moon)) {
            float partial=delta.getGameTimeDeltaPartialTick(!client.level.tickRateManager().isEntityFrozen(local));
            var state=extractShadowOnly(dispatcher,local,partial);
            dispatcher.submit(state,camera,state.x-camera.pos.x,state.y-camera.pos.y,state.z-camera.pos.z,pose,submits);
            capturedEntities++;
        }
        Map<RenderType,Builder> buffers=new LinkedHashMap<>();
        try {
            submits.drainPhases(phase->phase.sortInto((submit,ordered)->copy(submit,buffers)));
            for(var entry:buffers.entrySet()) {
                try(var mesh=entry.getValue().vertices.build()) {
                    RigidFeatureCapture.flushing(entry.getValue().vertices);
                    if(mesh!=null) FeatureGeometry.captureShadow(entry.getKey(),mesh);
                    RigidFeatureCapture.flushed(entry.getValue().vertices);
                }
            }
        } finally {
            submits.getSubmitsPerOrder().clear();
            for(var builder:buffers.values()) builder.bytes.close();
        }
        } finally {top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.end("entity.nativeSupplement.inclusive",started);}
    }
    private static boolean outsideCasterFrustum(EntityRenderDispatcher dispatcher,Entity entity,CasterFrustum frustum,
            ShadowCasterVolume.Direction sun,ShadowCasterVolume.Direction moon){
        if(frustum==null)return false;
        EntityRenderer<?,?> renderer;
        try{renderer=dispatcher.getRenderer(entity);}
        catch(RuntimeException|LinkageError unavailable){return false;}
        // Custom renderers may emit geometry outside entity bounds; preserve their exact capture path.
        if(!ShadowOnlyRendererPolicy.supported(renderer))return false;
        var box=entity.getBoundingBox();
        double[] bounds={box.minX-1d,box.minY-2d,box.minZ-1d,box.maxX+1d,box.maxY+2d,box.maxZ+1d};
        return !frustum.mayCast(bounds,sun,moon);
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
    private static VertexConsumer buffer(RenderType type,Map<RenderType,Builder> buffers) {
        var builder=buffers.computeIfAbsent(type,key->{
            var bytes=new ByteBufferBuilder(4096);
            return new Builder(bytes,new BufferBuilder(bytes,key.primitiveTopology(),key.format()));
        }).vertices;
        RigidFeatureCapture.track(builder,type);return builder;
    }
    private static <S> void model(ModelFeatureRenderer.Submit<S> submit,Map<RenderType,Builder> buffers) {
        var pose=new PoseStack();pose.last().set(submit.pose());
        var vertices=buffer(submit.renderType(),buffers);
        if(submit.sprite()!=null) vertices=submit.sprite().wrap(vertices);
        var previous=ModelPartGeometry.beginShadow(submit,vertices);
        try{submit.model().setupAnim(submit.state());
            submit.model().renderToBuffer(pose,vertices,submit.lightCoords(),submit.overlayCoords(),submit.tintedColor());
        }finally{ModelPartGeometry.end(previous);}
    }
    private static void copy(SubmitNode submit,Map<RenderType,Builder> buffers) {
        if(submit instanceof ModelFeatureRenderer.Submit<?> model) model(model,buffers);
        else if(submit instanceof CustomFeatureRenderer.Submit custom)
            custom.customGeometryRenderer().render(custom.pose(),buffer(custom.renderType(),buffers));
        else if(submit instanceof ItemFeatureRenderer.Submit item) {
            var quadInstance=new QuadInstance();quadInstance.setLightCoords(item.lightCoords());quadInstance.setOverlayCoords(item.overlayCoords());
            for(var quad:item.quads()) {
                var material=quad.materialInfo();int tint=material.tintIndex();
                quadInstance.setColor(material.isTinted() && tint>=0 && tint<item.tintLayers().length?item.tintLayers()[tint]:-1);
                buffer(material.itemRenderType(),buffers).putBakedQuad(item.pose(),quad,quadInstance);
            }
        }
        else if(submit instanceof BlockModelFeatureRenderer.Submit block) block(block,buffers);
    }
    private static void block(BlockModelFeatureRenderer.Submit submit,Map<RenderType,Builder> buffers) {
        VertexConsumer vertices=buffer(submit.renderType(),buffers);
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
