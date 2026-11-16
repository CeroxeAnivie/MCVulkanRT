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
class VisualCorrectnessSmokeTest {
    private static final float[] POSITIONS={-5,-5,0,5,-5,0,5,5,0,-5,5,0};
    private static final int[] INDICES={0,1,2,2,3,0};
    private static final long[] MATERIALS={1,1};
    private static ResourceData response(float sky,float ambient,float vision){
        var parameters=new NativeLightmapResponse.Parameters(1,1,1,1,sky,1,1,1,ambient,ambient,ambient,0,0,vision,1,1,1,0);
        float[] values=NativeLightmapResponse.table(parameters);
        var bytes=ByteBuffer.allocate(16+values.length*4).order(ByteOrder.LITTLE_ENDIAN);
        bytes.putInt(0x4d434c4d).putInt(16).putInt(16).putInt(0);for(float value:values)bytes.putFloat(value);
        bytes.flip();return new ResourceData(bytes);
    }
    private static ExactProjectionState projection(){
        var camera=CameraFrame.create(1,32,32,new Matrix4f().setPerspective((float)Math.toRadians(65),1,1000,.05f,true),new Matrix4f(),0,0,4);
        return ExactProjectionState.builder(32,32).matrixLayout(ExactProjectionState.MatrixLayout.ROW_MAJOR)
            .coordinateSystem(ExactProjectionState.CoordinateSystem.RIGHT_HANDED_NEGATIVE_Z_FORWARD)
            .depthConvention(ExactProjectionState.DepthConvention.ZERO_TO_ONE).cameraToWorld(camera.cameraToWorld()).clipFromView(camera.projection()).build();
    }
    private static double[] render(NativeTestRenderer renderer,long sequence,long revision,DynamicLightBuffer dynamic,ResourceData nativeResponse)throws Exception{
        var block=new ResourceData(ByteBuffer.wrap(new BlockLightIndex().pack().bytes()).order(ByteOrder.LITTLE_ENDIAN));
        var request=NativeTestFrame.builder(sequence,32,32,CameraState.exactProjection(projection())).minimumSceneRevision(revision)
            .lightingInputs(List.of(block,SurfaceVisibility.defaults(),dynamic.finish(null),nativeResponse)).build();
        var frame=FrameDelivery.render(renderer,request,Duration.ofSeconds(30));var values=new double[3];
        for(int c=0;c<3;c++){int code=Byte.toUnsignedInt(frame.pixels().get((16*32+16)*4+c));
            values[c]=code<=128?code/128.0:Math.pow(255,(code-128)/127.0);}
        return values;
    }
    private static MeshAsset receiver(boolean sky,float[] normals){
        return MeshAsset.builder(1,POSITIONS,INDICES,MATERIALS).normals(normals)
            .lightmapCoordinates(new float[]{0,sky?1:0,0,sky?1:0,0,sky?1:0,0,sky?1:0}).build();
    }
    // Medium transmission is excluded by the user. Masked animation/vertex alpha are independently enabled.
    @Test void nativeAnimatedMaskedAlphaUpdatesEveryGpuShadowPixel()throws Exception{AtlasOpacityGpuChecks.animatedMaskedAlpha();}
    @Test void nativeCutoutVertexAlphaUpdatesEveryGpuShadowPixel()throws Exception{AtlasOpacityGpuChecks.capturedVertexAlpha();}
    @Test void nativeAtlasReloadAssetsArePresentInTheFirstGpuFrame()throws Exception{AtlasOpacityGpuChecks.reloadedAssetsFirstFrame();}
    @Test void capturedNormalsAndNativeDayNightVisionBlackResponseAreUsed()throws Exception{
        try(var renderer=NativeTestRenderer.open(TerrainRenderer.configuration())){
            long revision=renderer.apply(SceneTransaction.builder(1).upsert(MaterialAsset.builder(1).build())
                .upsert(receiver(false,new float[]{-1,0,0,-1,0,0,-1,0,0,-1,0,0}))
                .upsert(SceneInstance.builder(1,1).visibilityMask(3).build()).build()).acceptedSceneRevision();
            var dynamic=new DynamicLightBuffer();dynamic.begin();dynamic.add(3,.5,2,15,0xffffff,.1f);
            for(double value:render(renderer,1,revision,dynamic,response(0,.04f,0)))assertEquals(1,value,.01,"Authored normal faces away from the emitter");
            revision=renderer.apply(SceneTransaction.builder(2).upsert(receiver(false,new float[]{0,0,1,0,0,1,0,0,1,0,0,1})).build()).acceptedSceneRevision();
            assertTrue(render(renderer,2,revision,dynamic,response(0,.04f,0))[0]>5);
            dynamic.begin();dynamic.add(0,0,.2,15,0xffffff,.1f);
            double[] night=render(renderer,3,revision,dynamic,response(0,.04f,0));assertTrue(night[0]>16,"The full native dark response must exceed the old 15.65x ceiling");
            for(double value:render(renderer,4,revision,dynamic,response(0,0,0)))assertEquals(1,value,.01,"A zero host denominator must remain finite and neutral");
            double[] vision=render(renderer,5,revision,dynamic,response(0,.04f,.6f));assertTrue(vision[0]<night[0]);
            revision=renderer.apply(SceneTransaction.builder(3).upsert(receiver(true,new float[0])).build()).acceptedSceneRevision();
            for(double value:render(renderer,6,revision,dynamic,response(1,.04f,0)))assertEquals(1,value,.01,"Saturated daylight has no extra local highlight budget");
            System.out.println("V4_VISUAL_AUTHORED_NORMAL_NATIVE_DAY_NIGHT_VISION_BLACK_OK");
        }
    }
}
