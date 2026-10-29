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
class ProjectionDepthNativeTest {
    @Test void scalarDepthMatchesMatrixInverseWithJitterAndObliqueFallback() throws Exception {
        int panelWidth=40,height=32,width=panelWidth*3;
        try(var renderer=Renderer.open(TerrainRenderer.configuration(false))) {
            long revision=renderer.apply(SceneTransaction.builder(1)
                    .upsert(MaterialAsset.builder(1).doubleSided(true).build())
                    .upsert(MeshAsset.triangles(1,new float[]{-20,-20,0,20,-20,0,20,20,0,-20,20,0},new int[]{0,1,2,2,3,0},1))
                    .upsert(SceneInstance.builder(1,1).visibilityMask(5).build()).build()).acceptedSceneRevision();
            var lights=new ResourceData(ByteBuffer.wrap(new BlockLightIndex().pack(null,System.nanoTime(),true).bytes()));
            var dynamic=new DynamicLightBuffer();dynamic.begin();var dynamicData=dynamic.finish(null);
            long sequence=0;int checked=0;
            for(int variant=0;variant<4;variant++) {
                var matrix=new Matrix4f().setPerspective((float)Math.toRadians(65),1.25f,1000,.05f,true);
                if(variant==1) matrix.m20(.07f).m21(-.03f);
                if(variant==2) matrix.m02(.015f);
                if(variant==3) matrix.setPerspective((float)Math.toRadians(110),1.25f,4096,.01f,true);
                var camera=CameraFrame.create(variant,panelWidth,height,matrix,new Matrix4f().rotationXYZ(.2f,.3f,.1f),0,0,4);
                var projection=ExactProjectionState.builder(width,height).matrixLayout(ExactProjectionState.MatrixLayout.ROW_MAJOR)
                        .coordinateSystem(ExactProjectionState.CoordinateSystem.RIGHT_HANDED_NEGATIVE_Z_FORWARD)
                        .depthConvention(ExactProjectionState.DepthConvention.ZERO_TO_ONE)
                        .cameraToWorld(camera.cameraToWorld()).clipFromView(camera.projection()).build();
                ByteBuffer[] outputs=new ByteBuffer[2];
                for(int reference=0;reference<2;reference++) {
                    var options=ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
                            .putInt(0,37|(reference==1?4096:0)).putInt(4,2).putFloat(8,6).putFloat(12,.35f);
                    var frame=FrameDelivery.render(renderer,RenderFrameRequest.builder(++sequence,width,height,CameraState.exactProjection(projection))
                            .minimumSceneRevision(revision).shaderData(List.of(lights,SurfaceVisibility.defaults(),dynamicData,new ResourceData(options))).build(),Duration.ofSeconds(30));
                    outputs[reference]=ByteBuffer.allocate(frame.pixels().remaining()).order(ByteOrder.LITTLE_ENDIAN);
                    outputs[reference].put(frame.pixels().duplicate());
                }
                for(int y=0;y<height;y++) for(int x=0;x<width;x++) {
                    int offset=(y*width+x)*4;
                    if(x<panelWidth*2) assertEquals(outputs[1].getInt(offset),outputs[0].getInt(offset),"Lighting changed for projection "+variant);
                    else {
                        float expected=Float.intBitsToFloat(outputs[1].getInt(offset));
                        float actual=Float.intBitsToFloat(outputs[0].getInt(offset));
                        assertTrue(Float.isFinite(actual));
                        assertEquals(expected,actual,2e-6f,"Depth changed for projection "+variant);
                        if(expected>0) checked++;
                    }
                }
            }
            assertTrue(checked>1000,"The comparison must include actual surface hits");
            System.out.println("PROJECTION_DEPTH_EQUIVALENCE_OK: hitPixels="+checked+", four projections, unchanged lighting, depth tolerance=2e-6");
        } finally {FrameWait.closeCurrentThread();}
    }
}
