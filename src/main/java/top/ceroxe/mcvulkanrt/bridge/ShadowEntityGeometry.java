package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.vertex.*;
import java.util.LinkedHashMap;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.renderer.SubmitNodeStorage;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.feature.*;
import net.minecraft.client.renderer.feature.submit.SubmitNode;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.world.entity.Entity;
import top.ceroxe.mcvulkanrt.lighting.EntityLightStates;

/** Reuse vanilla's animated models and equipment; submit only owned CPU geometry, never raster draws. */
public final class ShadowEntityGeometry {
    private ShadowEntityGeometry() {}
    private record Builder(ByteBufferBuilder bytes, BufferBuilder vertices) {}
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
        var submits=new SubmitNodeStorage();
        var pose=new PoseStack();
        for(var entity:client.level.entitiesForRendering()) {
            // Visible meshes are copied from MC's actual prepared draws. Supplement
            // only missing models; view-frustum rejection must not erase shadows.
            if(entity==client.getCameraEntity() || entity.distanceToSqr(camera.pos)>range*range
                    || EntityLightStates.nativeVisible(entity)) continue;
            if(entity.isSpectator() || entity.isRemoved()) continue;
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
        var previous=ModelPartGeometry.begin(submit);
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
    }
}
