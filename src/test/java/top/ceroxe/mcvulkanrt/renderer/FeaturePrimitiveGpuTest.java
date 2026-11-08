package top.ceroxe.mcvulkanrt.renderer;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import top.ceroxe.mcvulkanrt.bridge.MinecraftLighting;
import top.ceroxe.mcvulkanrt.lighting.BlockLightIndex;
import top.ceroxe.mcvulkanrt.lighting.DynamicLightBuffer;
import top.ceroxe.rt.renderer.api.*;
import static org.junit.jupiter.api.Assertions.*;

@Tag("native")
class FeaturePrimitiveGpuTest {
    @Test void exactPosesAndRetirementMatchPersistentCastersForEveryPixel()throws Exception{
        try(var renderer=Renderer.open(TerrainRenderer.configuration())){
            var receiver=MeshAsset.builder(1,new float[]{-5,-5,0,5,-5,0,5,5,0,-5,5,0},new int[]{0,1,2,2,3,0},new long[]{1,1})
                    .lightmapCoordinates(new float[]{1,0,1,0,1,0,1,0}).build();
            var blocker=MeshAsset.triangles(2,new float[]{-1.8f,-2,1,-.4f,-2,1,-.4f,2,1,-1.8f,2,1},new int[]{0,1,2,2,3,0},1);
            long revision=renderer.apply(SceneTransaction.builder(1).upsert(MaterialAsset.builder(1).doubleSided(false).build())
                    .upsert(receiver).upsert(blocker).upsert(SceneInstance.builder(1,1).visibilityMask(1).build()).build()).acceptedSceneRevision();
            var lights=new BlockLightIndex();lights.set(-3,0,2,15);
            var data=List.of(new ResourceData(ByteBuffer.wrap(lights.pack().bytes()).order(ByteOrder.LITTLE_ENDIAN)),
                    SurfaceVisibility.defaults(),DynamicLightBuffer.empty(),MinecraftLighting.response());
            var camera=CameraState.lookAt(0,0,4,0,0,0).build();
            var poses=new AffineTransform[]{AffineTransform.identity(),
                    new AffineTransform(new float[]{1,0,0,10,0,1,0,0,0,0,1,0}),
                    new AffineTransform(new float[]{1,0,0,0,0,1,0,.25f,0,0,1,0}),
                    new AffineTransform(new float[]{1,0,0,Math.ulp(1f),0,1,0,0,0,0,1,0})};
            var references=new ArrayList<byte[]>();long sequence=0;
            // A second scene publication is not admissible until the initial generation converges.
            FrameDelivery.render(renderer,RenderFrameRequest.builder(++sequence,32,32,camera)
                    .minimumSceneRevision(revision).shaderData(data).build(),Duration.ofSeconds(30));
            for(var pose:poses){
                revision=renderer.apply(SceneTransaction.builder(revision+1).upsert(SceneInstance.builder(2,2).visibilityMask(2).transform(pose).build()).build()).acceptedSceneRevision();
                var frame=FrameDelivery.render(renderer,RenderFrameRequest.builder(++sequence,32,32,camera).minimumSceneRevision(revision).shaderData(data).build(),Duration.ofSeconds(30));
                byte[] bytes=new byte[frame.pixels().remaining()];frame.pixels().duplicate().get(bytes);references.add(bytes);
            }
            assertFalse(java.util.Arrays.equals(references.get(0),references.get(1)),"Fixture must distinguish blocked and translated casters");
            revision=renderer.apply(SceneTransaction.builder(revision+1).removeInstance(2).build()).acceptedSceneRevision();
            for(int i=0;i<poses.length;i++){
                var primitive=PrimitiveInstance.builder(2).visibilityMask(2).transform(poses[i]).previousTransform(poses[i]).build();
                var batch=FramePrimitiveBatch.builder().add(primitive).build();
                var frame=FrameDelivery.render(renderer,RenderFrameRequest.builder(++sequence,32,32,camera).minimumSceneRevision(revision).shaderData(data).primitiveBatch(batch).build(),Duration.ofSeconds(30));
                byte[] bytes=new byte[frame.pixels().remaining()];frame.pixels().duplicate().get(bytes);
                assertArrayEquals(references.get(i),bytes,"Transient pose must preserve exact shadow pixels: "+i);
                assertEquals(revision,frame.renderedSceneRevision());
            }
            var empty=FrameDelivery.render(renderer,RenderFrameRequest.builder(++sequence,32,32,camera).minimumSceneRevision(revision).shaderData(data).primitiveBatch(FramePrimitiveBatch.empty()).build(),Duration.ofSeconds(30));
            byte[] bytes=new byte[empty.pixels().remaining()];empty.pixels().duplicate().get(bytes);assertArrayEquals(references.get(1),bytes,"Retired caster must not remain in the TLAS");
            // The whole terrain receiver and caster can share this frame lane; no persistent TLAS members.
            revision=renderer.apply(SceneTransaction.builder(revision+1).removeInstance(1).build()).acceptedSceneRevision();
            for(int i=0;i<poses.length;i++){
                var batch=FramePrimitiveBatch.builder().add(PrimitiveInstance.builder(1).visibilityMask(1).build())
                        .add(PrimitiveInstance.builder(2).visibilityMask(2).transform(poses[i]).previousTransform(poses[i]).build()).build();
                var frame=FrameDelivery.render(renderer,RenderFrameRequest.builder(++sequence,32,32,camera).minimumSceneRevision(revision).shaderData(data).primitiveBatch(batch).build(),Duration.ofSeconds(30));
                byte[] actual=new byte[frame.pixels().remaining()];frame.pixels().duplicate().get(actual);
                assertArrayEquals(references.get(i),actual,"All-transient terrain must match persistent pixels: "+i);
            }
            var hidden=FramePrimitiveBatch.builder().add(PrimitiveInstance.builder(1).visibilityMask(2).build()).build();
            var hiddenFrame=FrameDelivery.render(renderer,RenderFrameRequest.builder(++sequence,32,32,camera).minimumSceneRevision(revision).shaderData(data).primitiveBatch(hidden).build(),Duration.ofSeconds(30));
            assertEquals(128,Byte.toUnsignedInt(hiddenFrame.pixels().get((16*32+16)*4)),"Shadow-only terrain must not receive primary rays");
            System.out.println("FRAME_PRIMITIVE_CASTER_EXACT_PIXELS_OK poses=4 retired=1 allTransient=4 hidden=1 comparedPixels=9216");
        }
    }
}
