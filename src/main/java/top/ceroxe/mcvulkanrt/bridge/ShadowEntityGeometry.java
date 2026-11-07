package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.vertex.*;
import java.util.LinkedHashMap;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.renderer.SubmitNodeStorage;
import net.minecraft.client.renderer.feature.*;
import net.minecraft.client.renderer.feature.submit.SubmitNode;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.state.level.CameraRenderState;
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
        var dispatcher=client.getEntityRenderDispatcher();
        float range=top.ceroxe.mcvulkanrt.renderer.LightingQuality.current().shadowEntityDistance();
        var submits=new SubmitNodeStorage();
        var pose=new PoseStack();
        for(var entity:client.level.entitiesForRendering()) {
            // Visible meshes are copied from MC's actual prepared draws. Supplement
            // only missing models; view-frustum rejection must not erase shadows.
            if(entity==client.getCameraEntity() || entity.distanceToSqr(camera.pos)>range*range
                    || EntityLightStates.nativeVisible(entity)) continue;
            if(entity.isSpectator() || entity.isRemoved()) continue;
            float partial=delta.getGameTimeDeltaPartialTick(!client.level.tickRateManager().isEntityFrozen(entity));
            var state=dispatcher.extractEntity(entity,partial);
            dispatcher.submit(state,camera,state.x-camera.pos.x,state.y-camera.pos.y,state.z-camera.pos.z,pose,submits);
            capturedEntities++;
        }
        // The local camera entity is not guaranteed to be in entitiesForRendering().
        var local=client.getCameraEntity();
        if(client.options.getCameraType().isFirstPerson() && local!=null && !local.isSpectator() && !local.isRemoved()
                && !EntityLightStates.nativeVisible(local) && !PlayerShadowPolicy.suppressed(local)) {
            float partial=delta.getGameTimeDeltaPartialTick(!client.level.tickRateManager().isEntityFrozen(local));
            var state=dispatcher.extractEntity(local,partial);
            dispatcher.submit(state,camera,state.x-camera.pos.x,state.y-camera.pos.y,state.z-camera.pos.z,pose,submits);
            capturedEntities++;
        }
        Map<RenderType,Builder> buffers=new LinkedHashMap<>();
        try {
            submits.drainPhases(phase->phase.sortInto((submit,ordered)->copy(submit,buffers)));
            for(var entry:buffers.entrySet()) {
                try(var mesh=entry.getValue().vertices.build()) {
                    if(mesh!=null) FeatureGeometry.captureShadow(entry.getKey(),mesh);
                }
            }
        } finally {
            submits.getSubmitsPerOrder().clear();
            for(var builder:buffers.values()) builder.bytes.close();
        }
    }
    private static VertexConsumer buffer(RenderType type,Map<RenderType,Builder> buffers) {
        return buffers.computeIfAbsent(type,key->{
            var bytes=new ByteBufferBuilder(4096);
            return new Builder(bytes,new BufferBuilder(bytes,key.primitiveTopology(),key.format()));
        }).vertices;
    }
    private static <S> void model(ModelFeatureRenderer.Submit<S> submit,Map<RenderType,Builder> buffers) {
        var pose=new PoseStack();pose.last().set(submit.pose());
        var vertices=buffer(submit.renderType(),buffers);
        if(submit.sprite()!=null) vertices=submit.sprite().wrap(vertices);
        submit.model().setupAnim(submit.state());
        submit.model().renderToBuffer(pose,vertices,submit.lightCoords(),submit.overlayCoords(),submit.tintedColor());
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
