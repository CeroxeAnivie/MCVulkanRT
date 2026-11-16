package top.ceroxe.mcvulkanrt.renderer;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.time.Duration;
import java.util.List;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import top.ceroxe.mcvulkanrt.bridge.CameraFrame;
import top.ceroxe.mcvulkanrt.lighting.NativeLightmapResponse;
import top.ceroxe.mcvulkanrt.lighting.BlockLightIndex;
import top.ceroxe.mcvulkanrt.lighting.DynamicLightBuffer;
import top.ceroxe.rt.renderer.api.*;
import static org.junit.jupiter.api.Assertions.*;

/** Same GPU scene, same native response bytes, only the shader-data representation changes. */
@Tag("native")
class NativeLightmapPackedGpuTest {
    private static ResourceData response(NativeLightmapResponse.Parameters p,boolean packed) {
        var bytes=ByteBuffer.allocate(16+NativeLightmapResponse.TEXELS*(packed?4:12)).order(ByteOrder.LITTLE_ENDIAN);
        bytes.putInt(0x4d434c4d).putInt(16).putInt(16).putInt(packed?1:0);
        if(packed)for(int texel:NativeLightmapResponse.packed(p))bytes.putInt(texel);
        else for(float value:NativeLightmapResponse.table(p))bytes.putFloat(value);
        bytes.flip();return new ResourceData(bytes);
    }
    @Test void packedAndLegacyResponseProduceTheSameActualGpuPixels()throws Exception {
        try(var renderer=NativeTestRenderer.open(TerrainRenderer.configuration())) {
            var receiver=MeshAsset.builder(1,new float[]{-5,-5,0,5,-5,0,5,5,0,-5,5,0},
                    new int[]{0,1,2,2,3,0},new long[]{1,1})
                    .lightmapCoordinates(new float[]{.2f,.4f,.2f,.4f,.2f,.4f,.2f,.4f}).build();
            long revision=renderer.apply(SceneTransaction.builder(1)
                    .upsert(MaterialAsset.builder(1).doubleSided(true).build()).upsert(receiver)
                    .upsert(SceneInstance.builder(1,1).visibilityMask(3).build()).build()).acceptedSceneRevision();
            var camera=CameraFrame.create(1,32,32,new Matrix4f().setPerspective((float)Math.toRadians(65),1,1000,.05f,true),new Matrix4f(),0,0,4);
            var projection=ExactProjectionState.builder(32,32).matrixLayout(ExactProjectionState.MatrixLayout.ROW_MAJOR)
                    .coordinateSystem(ExactProjectionState.CoordinateSystem.RIGHT_HANDED_NEGATIVE_Z_FORWARD)
                    .depthConvention(ExactProjectionState.DepthConvention.ZERO_TO_ONE)
                    .cameraToWorld(camera.cameraToWorld()).clipFromView(camera.projection()).build();
            var block=new ResourceData(ByteBuffer.wrap(new BlockLightIndex().pack().bytes()).order(ByteOrder.LITTLE_ENDIAN));
            var dynamic=new DynamicLightBuffer();dynamic.begin();dynamic.add(-3,.5,2,15,0xff4060,.1f);
            var states=List.of(
                    new NativeLightmapResponse.Parameters(1,1,.7f,.4f,0,1,1,1,.04f,.04f,.04f,0,0,0,1,1,1,0),
                    new NativeLightmapResponse.Parameters(.8f,.3f,.9f,.6f,.7f,.3f,.7f,1,.02f,.03f,.01f,.8f,.01f,0,1,1,1,.2f),
                    new NativeLightmapResponse.Parameters(1,1,1,1,.2f,.8f,.7f,1,.04f,.04f,.04f,.5f,.1f,.6f,.7f,.9f,1,0),
                    new NativeLightmapResponse.Parameters(1,1,1,1,1,1,1,1,.04f,.04f,.04f,1,0,0,1,1,1,0),
                    new NativeLightmapResponse.Parameters(0,1,1,1,0,1,1,1,0,0,0,0,0,0,1,1,1,0));
            long sequence=0;
            for(int sample=0;sample<states.size();sample++) {
                byte[] legacy=null;
                for(boolean packed:new boolean[]{false,true}) {
                    var request=NativeTestFrame.builder(++sequence,32,32,CameraState.exactProjection(projection))
                            .minimumSceneRevision(revision).lightingInputs(List.of(block,SurfaceVisibility.defaults(),
                                    dynamic.finish(null),response(states.get(sample),packed))).build();
                    var frame=FrameDelivery.render(renderer,request,Duration.ofSeconds(30));
                    byte[] pixels=new byte[frame.pixels().remaining()];frame.pixels().duplicate().get(pixels);
                    assertEquals(32*32*4,pixels.length);
                    if(!packed)legacy=pixels;
                    else assertArrayEquals(legacy,pixels,"Native response format changed GPU pixels, state="+sample);
                    if(sample==0) {
                        int center=(16*32+16)*4;
                        assertTrue(Byte.toUnsignedInt(pixels[center])!=128||Byte.toUnsignedInt(pixels[center+1])!=128
                                ||Byte.toUnsignedInt(pixels[center+2])!=128,"Scene must exercise the response rather than compare neutral fallback pixels");
                    }
                }
            }
            System.out.println("V4_NATIVE_LIGHTMAP_PACKED_LEGACY_GPU_PIXELS_EQUIVALENT states="+states.size());
        }
    }
}
