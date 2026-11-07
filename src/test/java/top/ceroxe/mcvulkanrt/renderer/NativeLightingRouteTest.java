package top.ceroxe.mcvulkanrt.renderer;

import java.util.List;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import top.ceroxe.mcvulkanrt.bridge.CameraFrame;
import top.ceroxe.rt.renderer.api.*;
import top.ceroxe.rt.renderer.rtxpt.*;
import static org.junit.jupiter.api.Assertions.*;

/** Real published renderer execution using the mod configuration and MC projection conversion. */
@Tag("native")
public class NativeLightingRouteTest {
    public static void main(String[] args) {
        var probe = new NativeLightingRouteTest();
        probe.compactDirectPlanProducesFreshSinglePlaneWithoutGiOrRr();
        probe.localUpdatesKeepFreshIdentityAndPublicBoundaryEvidence();
        System.out.println("MC_NATIVE_LIGHTING_HOST_PROBE_OK checks=2");
    }
    @Test void compactDirectPlanProducesFreshSinglePlaneWithoutGiOrRr() {
        var plan=TerrainRenderer.directPlan(49,33,null);
        try(var renderer=RtxptRenderers.openNativeLighting(TerrainRenderer.configuration(),plan)) {
            var lighting=renderer.extension(NativeLightingControl.class).orElseThrow();
            var access=renderer.extension(RtxptAccess.class).orElseThrow();
            access.diagnosticLevel(RtxptDiagnostics.Level.DEEP);
            lighting.lightingReconstruction(NativeLightingReconstruction.NONE);
            renderer.apply(SceneTransaction.builder(1).resetScene()
                    .upsert(MaterialAsset.builder(1).doubleSided(true).build())
                    .upsert(MeshAsset.builder(1,new float[]{-4,-4,0,4,-4,0,4,4,0,-4,4,0},
                            new int[]{0,1,2,0,2,3},new long[]{1,1}).build())
                    .upsert(SceneInstance.builder(1,1).build()).build());
            lighting.publishLightingAttributes(new NativeLightingPublication(1,
                    List.of(NativeLightingPublication.Instance.receiver(1)),List.of(),null,null,neutralResponse()));
            for(int index=1;index<=6;index++) {
                renderer.submit(frame(index,1,index*.01));access.awaitIdle();
                try(var lease=lighting.acquireLightingFrame().orElseThrow()) {
                    var packet=lease.frame();
                    assertEquals(index,packet.sequence());assertEquals(1,packet.sceneRevision());
                    assertEquals(49,packet.width());assertEquals(33,packet.height());
                    assertEquals(NativeLightingPlan.Encoding.COMPACT_RESPONSE_UNORM8,packet.encoding());
                    assertEquals(1,packet.planes().size());
                    assertEquals(NativeLightingPlan.Signal.DIRECT_GAIN,packet.planes().getFirst().signal());
                    assertEquals(LightingFrameLease.Format.RGBA8_UNORM,packet.planes().getFirst().format());
                }
            }
            var rr=lighting.lightingReconstruction();
            assertEquals(NativeLightingReconstruction.NONE,rr.actual());assertEquals(0,rr.evaluatedFrames());
            assertEquals(1,lighting.nativeLightingExecution().actualSignalMask());
            assertEquals(0,lighting.nativeLightingExecution().fullBeautyFrames());
            System.out.println("MC_DIRECT_LIGHTING_ROUTE_OK freshFrames=6 singlePlane=true compact=true rrFrames=0 beauty=0");
        }
    }
    private static NativeLightingHostResponse neutralResponse() {
        float[] values=new float[16*16*3];java.util.Arrays.fill(values,1);
        return new NativeLightingHostResponse(values);
    }
    private static RenderFrameRequest frame(long sequence,long revision,double cameraX) {
        var captured=CameraFrame.create(sequence,2560,1600,
                new Matrix4f().setPerspective((float)Math.toRadians(65),1.6f,1000,.05f,true),
                new Matrix4f(),cameraX,0,3);
        var exact=ExactProjectionState.builder(captured.width,captured.height)
                .matrixLayout(ExactProjectionState.MatrixLayout.ROW_MAJOR)
                .coordinateSystem(ExactProjectionState.CoordinateSystem.RIGHT_HANDED_NEGATIVE_Z_FORWARD)
                .depthConvention(ExactProjectionState.DepthConvention.ZERO_TO_ONE)
                .cameraToWorld(captured.cameraToWorld()).clipFromView(captured.projection()).build();
        return RenderFrameRequest.builder(sequence,captured.width,captured.height,CameraState.exactProjection(exact))
                .minimumSceneRevision(revision).environment(EnvironmentState.neutral())
                .clock(FrameClock.of(sequence*16_666_667L,sequence==1?0:16_666_667L)).build();
    }
    private static void submit(Renderer renderer,NativeLightingControl lighting,RtxptAccess access,
                               long sequence,long revision,double cameraX) {
        var request=frame(sequence,revision,cameraX);
        renderer.submit(request);
        access.awaitIdle();
        try(var lease=lighting.acquireLightingFrame().orElseThrow()) {
            var output=lease.frame();
            assertEquals(sequence,output.sequence());assertEquals(revision,output.sceneRevision());
            assertEquals(request.clock(),output.clock());assertEquals(1,output.attributeGeneration());
            assertEquals(49,output.width());assertEquals(33,output.height());
            assertEquals(NativeLightingPlan.Encoding.COMPACT_RESPONSE_UNORM8,output.encoding());
            assertEquals(1,output.planes().size());assertNotEquals(0,output.fenceHandle());
            var plane=output.planes().getFirst();
            assertEquals(LightingFrameLease.Format.RGBA8_UNORM,plane.format());
            assertNotEquals(0,plane.memoryHandle());assertTrue(plane.allocationBytes()>=49L*33*4);
            // No consumer imports or reads these resources; closing abandons the unimported packet.
        }
        assertEquals(0,lighting.nativeLightingExecution().fullBeautyFrames());
    }
    @Test void localUpdatesKeepFreshIdentityAndPublicBoundaryEvidence() {
        var plan=TerrainRenderer.directPlan(49,33,null);
        try(var renderer=RtxptRenderers.openNativeLighting(TerrainRenderer.configuration(),plan)) {
            var lighting=renderer.extension(NativeLightingControl.class).orElseThrow();
            var access=renderer.extension(RtxptAccess.class).orElseThrow();
            access.diagnosticLevel(RtxptDiagnostics.Level.DEEP);
            lighting.lightingReconstruction(NativeLightingReconstruction.NONE);
            var texture=TextureAsset.color(7,1,1,new byte[]{-1,-1,-1,-1});
            var mesh=MeshAsset.builder(1,new float[]{-4,-4,0,4,-4,0,4,4,0,-4,4,0},
                    new int[]{0,1,2,0,2,3},new long[]{1,1})
                    .lightmapCoordinates(new float[]{0,1,0,1,0,1,0,1}).build();
            renderer.apply(SceneTransaction.builder(1).resetScene().upsert(texture)
                    .upsert(MaterialAsset.builder(1).baseColorTextureId(7).doubleSided(true).build())
                    .upsert(mesh).upsert(SceneInstance.builder(1,1).build()).build());
            lighting.publishLightingAttributes(new NativeLightingPublication(1,
                    List.of(NativeLightingPublication.Instance.receiver(1)),List.of(),null,null,neutralResponse()));
            submit(renderer,lighting,access,1,1,0);
            var first=access.diagnosticSnapshot(-1);
            assertEquals(0,first.lostEvents());assertFalse(first.upstreamInternalsExpanded());
            assertTrue(first.events().stream().anyMatch(e->e.stage()==RtxptDiagnostics.Stage.RTXPT_FRAME
                    &&e.sequence()==1&&e.sceneRevision()==1&&!e.failed()));
            long cursor=first.nextOrdinal()-1;
            renderer.apply(SceneTransaction.builder(2).upsert(SceneInstance.builder(1,1)
                    .transform(new AffineTransform(new float[]{1,0,0,.1f,0,1,0,0,0,0,1,0})).build()).build());
            submit(renderer,lighting,access,2,2,.1);
            texture=texture.patched(new TexturePatch(7,0,0,0,1,1,4,
                    java.nio.ByteBuffer.wrap(new byte[]{-1,0,0,-1})));
            renderer.apply(SceneTransaction.builder(3).upsert(texture).build());
            submit(renderer,lighting,access,3,3,.1);
            renderer.apply(SceneTransaction.builder(4).upsert(MeshAsset.builder(1,
                    new float[]{-4,-4,.1f,4,-4,.1f,4,4,.1f,-4,4,.1f},
                    new int[]{0,1,2,0,2,3},new long[]{1,1})
                    .lightmapCoordinates(new float[]{0,1,0,1,0,1,0,1}).build()).build());
            submit(renderer,lighting,access,4,4,.1);
            var changed=access.diagnosticSnapshot(cursor);
            assertEquals(0,changed.lostEvents());assertFalse(changed.upstreamInternalsExpanded());
            for(long sequence=2;sequence<=4;sequence++) {
                final long expected=sequence;
                assertTrue(changed.events().stream().anyMatch(e->e.stage()==RtxptDiagnostics.Stage.RTXPT_FRAME
                        &&e.sequence()==expected&&e.sceneRevision()==expected&&!e.failed()));
            }
            cursor=changed.nextOrdinal()-1;
            access.diagnosticLevel(RtxptDiagnostics.Level.OFF);
            submit(renderer,lighting,access,5,4,.1);
            var off=access.diagnosticSnapshot(cursor);
            assertEquals(RtxptDiagnostics.Level.OFF,off.level());assertTrue(off.events().isEmpty());
            assertEquals(0,off.lostEvents());assertEquals(changed.nextOrdinal(),off.nextOrdinal());
            System.out.println("MC_NATIVE_LIGHTING_ROUTE_OK freshFrames=5 localUpdates=true publicBoundaryIdentity=true noLoss=true offFrozen=true");
        }
    }
}
