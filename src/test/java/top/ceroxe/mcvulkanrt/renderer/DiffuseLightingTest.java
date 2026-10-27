package top.ceroxe.mcvulkanrt.renderer;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.time.Duration;
import java.util.List;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import top.ceroxe.mcvulkanrt.bridge.CameraFrame;
import top.ceroxe.mcvulkanrt.lighting.BlockLightIndex;
import top.ceroxe.mcvulkanrt.lighting.DynamicLightBuffer;
import top.ceroxe.rt.renderer.api.*;
import static org.junit.jupiter.api.Assertions.*;

@Tag("native")
class DiffuseLightingTest {
    @Test void actualBounceAlbedoSourceAndGeometryControlIndirectLightWithoutHistory() throws Exception {
        try(var renderer=Renderer.open(TerrainRenderer.configuration())) {
            float[] quad={-20,-20,0,20,-20,0,20,20,0,-20,20,0};
            float[] bounce={-20,-20,2,20,-20,2,20,20,2,-20,20,2};
            int[] indices={0,1,2,2,3,0};
            long revision=renderer.apply(SceneTransaction.builder(1)
                    .upsert(MaterialAsset.builder(1).doubleSided(true).build())
                    .upsert(MaterialAsset.builder(2).doubleSided(true).baseColorRgba8(0xff0000ff).build())
                    .upsert(MeshAsset.triangles(1,quad,indices,1)).upsert(MeshAsset.triangles(2,bounce,indices,2))
                    .upsert(SceneInstance.builder(1,1).visibilityMask(3).build())
                    // This isolated fixture makes the bounce visible to secondary rays only.
                    .upsert(SceneInstance.builder(2,2).visibilityMask(2).build()).build()).acceptedSceneRevision();
            var camera=CameraFrame.create(1,32,32,new Matrix4f().setPerspective((float)Math.toRadians(65),1,1000,.05f,true),new Matrix4f(),0,0,4);
            var projection=ExactProjectionState.builder(64,32).matrixLayout(ExactProjectionState.MatrixLayout.ROW_MAJOR)
                    .coordinateSystem(ExactProjectionState.CoordinateSystem.RIGHT_HANDED_NEGATIVE_Z_FORWARD)
                    .depthConvention(ExactProjectionState.DepthConvention.ZERO_TO_ONE).cameraToWorld(camera.cameraToWorld())
                    .clipFromView(camera.projection()).build();
            var staticData=new ResourceData(ByteBuffer.wrap(new BlockLightIndex().pack().bytes()).order(ByteOrder.LITTLE_ENDIAN));
            var dynamic=new DynamicLightBuffer();
            byte[] redReference=null;
            for(int phase=0;phase<6;phase++) {
                if(phase==1 || phase==4) revision=renderer.apply(SceneTransaction.builder(phase+1)
                        .upsert(MaterialAsset.builder(2).doubleSided(true).baseColorRgba8(phase==1?0xffff0000:0xff0000ff).build())
                        .upsert(SceneInstance.builder(2,2).visibilityMask(2).build()).build()).acceptedSceneRevision();
                if(phase==3) revision=renderer.apply(SceneTransaction.builder(phase+1).removeInstance(2).build()).acceptedSceneRevision();
                dynamic.begin(); if(phase!=2) dynamic.add(0,0,1,15,0xffffff,.05f);
                var frame=FrameDelivery.render(renderer,RenderFrameRequest.builder(phase+1,64,32,CameraState.exactProjection(projection))
                        .minimumSceneRevision(revision).shaderData(List.of(staticData,SurfaceVisibility.defaults(),dynamic.finish(null),
                                LightingOptions.create(true,phase==5?0:4,6,.35f))).build(),Duration.ofSeconds(30));
                var pixels=frame.pixels(); int right=(16*64+48)*4;
                int red=Byte.toUnsignedInt(pixels.get(right)),green=Byte.toUnsignedInt(pixels.get(right+1)),blue=Byte.toUnsignedInt(pixels.get(right+2));
                if(phase==0 || phase==4) { assertTrue(red>20,"Real red bounce must illuminate: "+red); assertEquals(0,green); assertEquals(0,blue); }
                else if(phase==1) { assertTrue(blue>20); assertEquals(0,red); assertEquals(0,green); }
                else { assertEquals(0,red+green+blue,"Retired light, removed bounce or disabled GI must not leave history"); }
                byte[] current=new byte[pixels.remaining()]; pixels.duplicate().get(current);
                if(phase==0) redReference=current;
                if(phase==4) assertArrayEquals(redReference,current,"Restored exact scene must reproduce the same diffuse samples");
            }
            System.out.println("GPU_DIFFUSE_ALBEDO_COLOR_SOURCE_RETIRE_GEOMETRY_RETIRE_STABILITY_OK");
        }
    }
}
