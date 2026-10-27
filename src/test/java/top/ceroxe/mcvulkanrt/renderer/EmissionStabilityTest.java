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

/** Compare the actual hardware shader, not a CPU approximation of its lighting formula. */
@Tag("native")
class EmissionStabilityTest {
    @Test void tinyTransientEmissionCannotOverpowerAStableSourceAndStillCastsRealShadows() throws Exception {
        try(var renderer=Renderer.open(TerrainRenderer.configuration())) {
            float[] receiver={-20,-20,0,20,-20,0,20,20,0,-20,20,0};
            float[] blocker={-20,-20,.5f,20,-20,.5f,20,20,.5f,-20,20,.5f};
            int[] indices={0,1,2,2,3,0};
            long revision=renderer.apply(SceneTransaction.builder(1)
                    .upsert(MaterialAsset.builder(1).doubleSided(true).build())
                    .upsert(MeshAsset.triangles(1,receiver,indices,1))
                    .upsert(MeshAsset.triangles(2,blocker,indices,1))
                    .upsert(SceneInstance.builder(1,1).visibilityMask(3).build()).build()).acceptedSceneRevision();
            var camera=CameraFrame.create(1,32,32,new Matrix4f().setPerspective((float)Math.toRadians(65),1,1000,.05f,true),new Matrix4f(),0,0,4);
            var projection=ExactProjectionState.builder(64,32).matrixLayout(ExactProjectionState.MatrixLayout.ROW_MAJOR)
                    .coordinateSystem(ExactProjectionState.CoordinateSystem.RIGHT_HANDED_NEGATIVE_Z_FORWARD)
                    .depthConvention(ExactProjectionState.DepthConvention.ZERO_TO_ONE).cameraToWorld(camera.cameraToWorld()).clipFromView(camera.projection()).build();
            var index=new BlockLightIndex();index.set(-2,0,1,10,0x0099ff);
            var stable=data(index);var empty=data(new BlockLightIndex());
            var dynamic=new DynamicLightBuffer();long sequence=0;
            double[] swing=new double[2];
            for(int mode=0;mode<2;mode++) {
                byte[] reference=null;
                for(int phase=0;phase<8;phase++) {
                    dynamic.begin();
                    if(phase%2==1) {
                        float power=mode==0?1:ParticleEmission.power(240,.1f,1,5,40,0);
                        dynamic.addObserved(this,(phase-4)*.15,0,1,15,0x99ddff,.03f,power);
                    }
                    var frame=FrameDelivery.render(renderer,RenderFrameRequest.builder(++sequence,64,32,CameraState.exactProjection(projection))
                            .minimumSceneRevision(revision).shaderData(List.of(stable,SurfaceVisibility.defaults(),dynamic.finish(null),LightingOptions.create(true,2,6,.35f))).build(),Duration.ofSeconds(30));
                    byte[] pixels=new byte[frame.pixels().remaining()];frame.pixels().duplicate().get(pixels);
                    if(reference==null) reference=pixels;
                    else swing[mode]=Math.max(swing[mode],difference(reference,pixels));
                }
            }
            assertTrue(swing[0]>15,"Fixture must reproduce oversized transient light: "+swing[0]);
            assertTrue(swing[1]<swing[0]*.15,"Area-weighted power must remove the room-wide flash: "+swing[0]+" -> "+swing[1]);
            dynamic.begin();dynamic.addObserved(this,0,0,1,15,0x0099ff,.03f,.04f);
            byte[][] probe=new byte[3][];
            for(int phase=0;phase<3;phase++) {
                if(phase==1) revision=renderer.apply(SceneTransaction.builder(2).upsert(SceneInstance.builder(2,2).visibilityMask(2).build()).build()).acceptedSceneRevision();
                if(phase==2) {revision=renderer.apply(SceneTransaction.builder(3).removeInstance(2).build()).acceptedSceneRevision();dynamic.begin();}
                var frame=FrameDelivery.render(renderer,RenderFrameRequest.builder(++sequence,64,32,CameraState.exactProjection(projection))
                        .minimumSceneRevision(revision).shaderData(List.of(empty,SurfaceVisibility.defaults(),dynamic.finish(null),LightingOptions.create(true,2,6,.35f))).build(),Duration.ofSeconds(30));
                probe[phase]=new byte[frame.pixels().remaining()];frame.pixels().duplicate().get(probe[phase]);
            }
            assertTrue(difference(probe[0],probe[2])>1,"Standalone particles must still illuminate receivers");
            assertArrayEquals(probe[2],probe[1],"An actual hardware-traced blocker must occlude particle lighting, without history");
            System.out.println("GPU_EMISSION_STABILITY_OK: meanEncodedSwing="+swing[0]+" -> "+swing[1]+", reduction="+(100*(1-swing[1]/swing[0]))+"%, particleLightingAndOcclusion=true");
        }
    }
    private static ResourceData data(BlockLightIndex index) {
        return new ResourceData(ByteBuffer.wrap(index.pack(null,System.nanoTime(),true).bytes()).order(ByteOrder.LITTLE_ENDIAN));
    }

    @Test void gpuTimelineMatchesSampledReferenceAcrossPauseAndInterruptedFade() throws Exception {
        try(var renderer=Renderer.open(TerrainRenderer.configuration())) {
            long revision=renderer.apply(SceneTransaction.builder(1)
                    .upsert(MaterialAsset.builder(1).doubleSided(true).build())
                    .upsert(MeshAsset.triangles(1,new float[]{-20,-20,0,20,-20,0,20,20,0,-20,20,0},
                            new int[]{0,1,2,2,3,0},1))
                    .upsert(SceneInstance.builder(1,1).visibilityMask(3).build()).build()).acceptedSceneRevision();
            var camera=CameraFrame.create(1,32,32,new Matrix4f().setPerspective((float)Math.toRadians(65),1,1000,.05f,true),new Matrix4f(),0,0,4);
            var projection=ExactProjectionState.builder(64,32).matrixLayout(ExactProjectionState.MatrixLayout.ROW_MAJOR)
                    .coordinateSystem(ExactProjectionState.CoordinateSystem.RIGHT_HANDED_NEGATIVE_Z_FORWARD)
                    .depthConvention(ExactProjectionState.DepthConvention.ZERO_TO_ONE).cameraToWorld(camera.cameraToWorld()).clipFromView(camera.projection()).build();
            var index=new BlockLightIndex();index.set(-2,0,1,5,0xff0000);
            long start=1_000_000_000L, sequence=0;
            index.setSmooth(-2,0,1,15,0x0000ff,start);
            ResourceData trajectory=null;
            var timeline=new BlockLightTimeline();
            for(int phase=0;phase<8;phase++) {
                long now=start+phase*20_000_000L;
                if(phase==2) index.set(0,0,1,11,0x00ff00);
                if(phase==3) index.setSmooth(-2,0,1,0,0xffffff,now);
                if(phase==5) index.removeChunk(0,0);
                if(phase==6) {
                    byte[] levels=new byte[4096];
                    java.util.Arrays.fill(levels,0,33,(byte)12);
                    index.replaceSection(-1,0,0,levels);
                }
                if(phase==7) index.removeChunk(-1,0);
                var previous=trajectory;
                trajectory=timeline.capture(index,null,now,true).data();
                if(phase==1 || phase==4) assertSame(previous,trajectory,"GPU time must not create a CPU payload");
                var reference=new ResourceData(ByteBuffer.wrap(index.pack(null,now,true).bytes()).order(ByteOrder.LITTLE_ENDIAN));
                byte[][] images=new byte[2][];
                ResourceData[] payloads={reference,trajectory};
                for(int mode=0;mode<2;mode++) {
                    var frame=FrameDelivery.render(renderer,RenderFrameRequest.builder(++sequence,64,32,CameraState.exactProjection(projection))
                            .clock(FrameClock.of(now,0)).minimumSceneRevision(revision)
                            .shaderData(List.of(payloads[mode],SurfaceVisibility.defaults(),DynamicLightBuffer.empty(),LightingOptions.directOnly()))
                            .build(),Duration.ofSeconds(30));
                    images[mode]=new byte[frame.pixels().remaining()];frame.pixels().get(images[mode]);
                }
                for(int pixel=0;pixel<images[0].length;pixel++) assertTrue(Math.abs(Byte.toUnsignedInt(images[0][pixel])
                        -Byte.toUnsignedInt(images[1][pixel]))<=1,"CPU/GPU transition mismatch at phase "+phase+", byte "+pixel);
            }
            index.removeChunk(-1,0);
            assertEquals(0,index.packTimeline(null,start+160_000_000L,true).sources());
            System.out.println("GPU_LIGHT_TIMELINE_OK: immutableTrajectory=true, interruptedFade=true, sublevelColor=true, partialPages=true, sourceAddRemove=true, capacityGrowth=true");
        }
    }
    private static double difference(byte[] a,byte[] b) {
        long sum=0;int count=0;
        // Direct-gain panel only; the receiver is static and excludes texture/particle animation.
        for(int y=8;y<24;y++) for(int x=8;x<24;x++) for(int channel=0;channel<3;channel++) {
            int offset=(y*64+x)*4+channel;
            sum+=Math.abs(Byte.toUnsignedInt(a[offset])-Byte.toUnsignedInt(b[offset]));count++;
        }
        return sum/(double)count;
    }
}
