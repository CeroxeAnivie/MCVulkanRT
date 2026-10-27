package top.ceroxe.mcvulkanrt.renderer;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.time.Duration;
import java.util.List;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import top.ceroxe.mcvulkanrt.bridge.CameraFrame;
import top.ceroxe.mcvulkanrt.lighting.*;
import top.ceroxe.rt.renderer.api.*;
import static org.junit.jupiter.api.Assertions.*;

@Tag("native")
class NativeLightGainTest {
    @Test void staticLightmapDisagreementDoesNotApplyNewEmitterGainButDynamicLightStillWorks() throws Exception {
        try(var renderer=Renderer.open(TerrainRenderer.configuration())) {
            long revision=renderer.apply(SceneTransaction.builder(1)
                    .upsert(MaterialAsset.builder(1).doubleSided(true).build())
                    .upsert(MeshAsset.triangles(1,new float[]{-10,-10,0,10,-10,0,10,10,0,-10,10,0},new int[]{0,1,2,2,3,0},1))
                    .upsert(SceneInstance.builder(1,1).visibilityMask(3).build()).build()).acceptedSceneRevision();
            var camera=CameraFrame.create(1,16,16,new Matrix4f().setPerspective((float)Math.toRadians(65),1,1000,.05f,true),new Matrix4f(),0,0,4);
            var projection=ExactProjectionState.builder(16,16).matrixLayout(ExactProjectionState.MatrixLayout.ROW_MAJOR)
                    .coordinateSystem(ExactProjectionState.CoordinateSystem.RIGHT_HANDED_NEGATIVE_Z_FORWARD)
                    .depthConvention(ExactProjectionState.DepthConvention.ZERO_TO_ONE)
                    .cameraToWorld(camera.cameraToWorld()).clipFromView(camera.projection()).build();
            var blocks=new BlockLightIndex();blocks.set(0,0,1,15,0xffffff);
            var data=new ResourceData(ByteBuffer.wrap(blocks.pack(null,System.nanoTime(),true).bytes()).order(ByteOrder.LITTLE_ENDIAN));
            var dynamic=new DynamicLightBuffer();
            for(int mode=0;mode<2;mode++) {
                dynamic.begin();if(mode==1) dynamic.add(.5,.5,1.5,15,0x00bbff,.05f);
                var frame=FrameDelivery.render(renderer,RenderFrameRequest.builder(mode+1,16,16,CameraState.exactProjection(projection))
                        .minimumSceneRevision(revision).shaderData(List.of(data,SurfaceVisibility.defaults(),dynamic.finish(null),LightingOptions.directOnly())).build(),Duration.ofSeconds(30));
                int offset=(8*16+8)*4,red=Byte.toUnsignedInt(frame.pixels().get(offset)),blue=Byte.toUnsignedInt(frame.pixels().get(offset+2));
                if(mode==0) {assertEquals(128,red);assertEquals(128,blue,"Native light is not new radiance to multiply again");}
                else {assertEquals(128,red);assertTrue(blue>220,"A genuinely added blue emitter must retain its illumination");}
            }
        }
    }
}
