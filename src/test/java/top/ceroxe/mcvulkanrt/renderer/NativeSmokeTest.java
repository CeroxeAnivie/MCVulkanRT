package top.ceroxe.mcvulkanrt.renderer;

import java.time.Duration;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import top.ceroxe.rt.renderer.api.*;
import static org.junit.jupiter.api.Assertions.*;

@Tag("native")
class NativeSmokeTest {
    private static SceneTransaction scene(long revision) {
        return SceneTransaction.builder(revision).resetScene()
            .upsert(MaterialAsset.builder(1).doubleSided(true).build())
            .upsert(MeshAsset.triangles(1,new float[]{-5,-5,0,5,-5,0,0,5,0},new int[]{0,1,2},1))
            .upsert(SceneInstance.builder(1,1).visibilityMask(1).build()).build();
    }
    private static void neutral(FrameSnapshot frame,long sequence,long revision,int width,int height) {
        assertEquals(sequence,frame.frameSequence());assertEquals(revision,frame.renderedSceneRevision());
        assertTrue(frame.pixels().isDirect());assertTrue(frame.pixels().isReadOnly());assertEquals(width*height*4,frame.pixels().remaining());
        int center=((height/2)*width+width/2)*4;
        for(int channel=0;channel<3;channel++)assertEquals(128,Byte.toUnsignedInt(frame.pixels().get(center+channel)),"No correction must have exact neutral code");
        assertEquals(255,Byte.toUnsignedInt(frame.pixels().get(center+3)),"A real receiver must have ordinary coverage metadata");
    }
    @Test void sharedNativeLightingSlotsImportThroughMinecraftLwjgl() throws Exception {
        try(var renderer=NativeTestRenderer.open(TerrainRenderer.configuration())) {
            long revision=renderer.apply(scene(1)).acceptedSceneRevision();
            for(long sequence=1;sequence<=5;sequence++) {
                var request=RenderFrameRequest.builder(sequence,32,32,CameraState.lookAt(0,0,4,0,0,0).build())
                    .minimumSceneRevision(revision).build();
                var frame=FrameDelivery.render(renderer,request,Duration.ofSeconds(30));
                neutral(frame,sequence,revision,32,32);
            }
            System.out.println("API8_NATIVE_LIGHTING_SHARED_D3D12_GL_SLOTS_OK frames=5");
        }
    }
    @Test void resizedSharedImportsAndSceneResetUseTheFirstRequestedGeneration() throws Exception {
        try(var renderer=NativeTestRenderer.open(TerrainRenderer.configuration())) {
            long revision=renderer.apply(scene(1)).acceptedSceneRevision();long sequence=0;
            for(int[] extent:new int[][]{{32,32},{48,24},{24,48},{64,48},{32,32}}) {
                int width=extent[0],height=extent[1];
                var request=RenderFrameRequest.builder(++sequence,width,height,CameraState.lookAt(0,0,4,0,0,0).build())
                    .minimumSceneRevision(revision).build();
                neutral(FrameDelivery.render(renderer,request,Duration.ofSeconds(30)),sequence,revision,width,height);
            }
            revision=renderer.apply(scene(2)).acceptedSceneRevision();
            var first=RenderFrameRequest.builder(++sequence,48,32,CameraState.lookAt(0,0,4,0,0,0).build())
                .minimumSceneRevision(revision).build();
            neutral(FrameDelivery.render(renderer,first,Duration.ofSeconds(30)),sequence,revision,48,32);
            System.out.println("API8_NATIVE_LIGHTING_RESIZE_RESET_FIRST_FRAME_OK extents=5 resetWarmupFrames=0");
        }
    }
}
