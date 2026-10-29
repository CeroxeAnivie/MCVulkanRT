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
class TraversalEquivalenceTest {
    @Test void hardwareOpaqueAndExactLightBoundsMatchReferenceAcrossColorsGiAndRetirement() throws Exception {
        byte[][][] fullImages=new byte[4][2][];
        for(boolean media:new boolean[]{true,false}) {
        try(var renderer=Renderer.open(TerrainRenderer.configuration(media))) {
            int[] indices={0,1,2,2,3,0};
            long revision=renderer.apply(SceneTransaction.builder(1)
                    .upsert(MaterialAsset.builder(1).doubleSided(true).build())
                    .upsert(MaterialAsset.builder(2).doubleSided(true).baseColorRgba8(0xff0000ff).build())
                    .upsert(MeshAsset.triangles(1,new float[]{-20,-20,0,20,-20,0,20,20,0,-20,20,0},indices,1))
                    .upsert(MeshAsset.triangles(2,new float[]{-20,-20,2,20,-20,2,20,20,2,-20,20,2},indices,2))
                    .upsert(MeshAsset.triangles(3,new float[]{-1,-2,.5f,1,-2,.5f,1,2,.5f,-1,2,.5f},indices,1))
                    .upsert(SceneInstance.builder(1,1).visibilityMask(5).build())
                    .upsert(SceneInstance.builder(2,2).visibilityMask(4).build())
                    .upsert(SceneInstance.builder(3,3).visibilityMask(4).build()).build()).acceptedSceneRevision();
            var camera=CameraFrame.create(1,32,32,new Matrix4f().setPerspective((float)Math.toRadians(65),1,1000,.05f,true),new Matrix4f(),0,0,4);
            var projection=ExactProjectionState.builder(64,32).matrixLayout(ExactProjectionState.MatrixLayout.ROW_MAJOR)
                    .coordinateSystem(ExactProjectionState.CoordinateSystem.RIGHT_HANDED_NEGATIVE_Z_FORWARD)
                    .depthConvention(ExactProjectionState.DepthConvention.ZERO_TO_ONE)
                    .cameraToWorld(camera.cameraToWorld()).clipFromView(camera.projection()).build();
            var block=new BlockLightIndex();block.set(-2,0,1,15,0xff8800);
            var staticData=new ResourceData(ByteBuffer.wrap(block.pack(null,System.nanoTime(),true).bytes()).order(ByteOrder.LITTLE_ENDIAN));
            var dynamic=new DynamicLightBuffer();long sequence=0;
            for(int state=0;state<4;state++) {
                if(state==1) revision=renderer.apply(SceneTransaction.builder(2).removeInstance(3).build()).acceptedSceneRevision();
                if(state==2) revision=renderer.apply(SceneTransaction.builder(3).removeInstance(2).build()).acceptedSceneRevision();
                dynamic.begin();
                if(state<3) {
                    dynamic.add(-.25,.125,1,15,0x00bbff,.03f);
                    for(int i=0;i<128;i++) dynamic.add(-.25+i*.01,.125,1,15,0x00bbff,.03f);
                    dynamic.add(-16.001,-.001,1,15,0xff00ff,.5f);
                }
                byte[][] images=new byte[2][];
                for(int reference=0;reference<2;reference++) {
                    var options=LightingOptions.create(true,2,6,.35f).bytes();
                    var copy=ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN);copy.put(options.duplicate());copy.putInt(0,reference==1?3:1);copy.rewind();
                    var frame=FrameDelivery.render(renderer,RenderFrameRequest.builder(++sequence,64,32,CameraState.exactProjection(projection))
                            .minimumSceneRevision(revision).shaderData(List.of(staticData,SurfaceVisibility.defaults(),dynamic.finish(null),new ResourceData(copy))).build(),Duration.ofSeconds(30));
                    images[reference]=new byte[frame.pixels().remaining()];frame.pixels().duplicate().get(images[reference]);
                    if(media) fullImages[state][reference]=images[reference];
                    else assertArrayEquals(fullImages[state][reference],images[reference],"Surface specialization changed lighting at state "+state);
                }
                assertArrayEquals(images[1],images[0],"Both lighting panels must be byte-identical at state "+state);
            }
            System.out.println("EXACT_TRAVERSAL_EQUIVALENCE_OK: mediaVariant="+media+", opaqueShadows,RGB,GI,denseParticles,negativeSections,retirement");
        }
        }
        FrameWait.closeCurrentThread();
    }
}
