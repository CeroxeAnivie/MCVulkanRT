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
class LightingContractNativeTest {
    @Test void neutralDirectAndZeroGiHaveDefinedBytesAcrossBothOutputPanels() throws Exception {
        try(var renderer=Renderer.open(TerrainRenderer.configuration())) {
            long revision=renderer.apply(SceneTransaction.builder(1)
                    .upsert(MaterialAsset.builder(1).doubleSided(true).build())
                    .upsert(MeshAsset.triangles(1,new float[]{-10,-10,0,10,-10,0,10,10,0,-10,10,0},new int[]{0,1,2,2,3,0},1))
                    .upsert(SceneInstance.builder(1,1).visibilityMask(3).build()).build()).acceptedSceneRevision();
            var camera=CameraFrame.create(1,8,8,new Matrix4f().setPerspective((float)Math.toRadians(65),1,1000,.05f,true),new Matrix4f(),0,0,4);
            var blocks=new ResourceData(ByteBuffer.wrap(new BlockLightIndex().pack().bytes()).order(ByteOrder.LITTLE_ENDIAN));
            for(int panels=1;panels<=2;++panels) {
                int width=8*panels;
                var projection=ExactProjectionState.builder(width,8).matrixLayout(ExactProjectionState.MatrixLayout.ROW_MAJOR)
                        .coordinateSystem(ExactProjectionState.CoordinateSystem.RIGHT_HANDED_NEGATIVE_Z_FORWARD)
                        .depthConvention(ExactProjectionState.DepthConvention.ZERO_TO_ONE)
                        .cameraToWorld(camera.cameraToWorld()).clipFromView(camera.projection()).build();
                var options=new ResourceData(ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
                        .putInt(0,(panels==2?1:0)|16).putInt(4,0).putFloat(8,6).putFloat(12,.35f));
                var frame=FrameDelivery.render(renderer,RenderFrameRequest.builder(panels,width,8,CameraState.exactProjection(projection))
                        .minimumSceneRevision(revision).shaderData(List.of(blocks,SurfaceVisibility.defaults(),DynamicLightBuffer.empty(),options)).build(),Duration.ofSeconds(30));
                var pixels=frame.pixels();
                System.out.println("LIGHTING_LAYOUT_PROBE: panels="+panels+", first="+Integer.toHexString(pixels.getInt(0))+", center="+Integer.toHexString(pixels.getInt((4*width+4)*4)));
                for(int y=0;y<8;++y) for(int x=0;x<width;++x) {
                    int offset=(y*width+x)*4;
                    for(int c=0;c<3;++c) assertEquals(x<8?128:0,Byte.toUnsignedInt(pixels.get(offset+c)),"panel="+panels+", pixel="+x+","+y+", channel="+c);
                    assertEquals(255,Byte.toUnsignedInt(pixels.get(offset+3)));
                }
            }
        }
    }
}
