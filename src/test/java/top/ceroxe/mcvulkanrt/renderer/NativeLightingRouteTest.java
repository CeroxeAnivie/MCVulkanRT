package top.ceroxe.mcvulkanrt.renderer;

import java.nio.LongBuffer;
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
class NativeLightingRouteTest {
    @Test void compactDirectPlanProducesFreshSinglePlaneWithoutGiOrRr() {
        var plan=TerrainRenderer.directPlan(49,33,null);
        try(var renderer=RtxptRenderers.openNativeLighting(TerrainRenderer.configuration(),plan)) {
            var lighting=renderer.extension(NativeLightingControl.class).orElseThrow();
            var access=renderer.extension(RtxptAccess.class).orElseThrow();
            access.diagnosticLevel(RtxptDiagnostics.Level.DEEP);
            lighting.lightingWorkStatisticsEnabled(true);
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
            var work=lighting.lightingWorkStatistics();
            assertTrue(work.available());assertEquals(0,work.bounceRays());
            System.out.println("MC_DIRECT_LIGHTING_ROUTE_OK freshFrames=6 singlePlane=true compact=true bounceRays=0 rrFrames=0 beauty=0");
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
            assertEquals(1280,output.width());assertEquals(800,output.height());
            assertEquals(2,output.planes().size());assertNotEquals(0,output.fenceHandle());
            for(var plane:output.planes()) {
                assertEquals(LightingFrameLease.Format.RGBA16_FLOAT,plane.format());
                assertNotEquals(0,plane.memoryHandle());assertTrue(plane.allocationBytes()>=1280L*800*8);
            }
            // No consumer imports or reads these resources; closing abandons the unimported packet.
        }
        assertEquals(0,lighting.nativeLightingExecution().fullBeautyFrames());
    }
    private static SparseLightSource source(long id,double x,float red,float green,float blue) {
        return new SparseLightSource(id,SparseLightSource.Shape.BOX,x,0,1,.2f,.2f,.2f,0,-1,0,
                red,green,blue,3,8,2,1,-1,SparseLightSource.Composition.PHYSICAL_SUM,0,true,SparseLightSource.Layer.DYNAMIC);
    }
    @Test void publishedRrGridAndLocalUpdatesWorkWithMinecraftRuntime() {
        try(var renderer=RtxptRenderers.openNativeLighting(TerrainRenderer.configuration(),NativeLightingPlan.defaults(1280,800))) {
            var lighting=renderer.extension(NativeLightingControl.class).orElseThrow();
            var sparse=renderer.extension(SparseLightingControl.class).orElseThrow();
            var access=renderer.extension(RtxptAccess.class).orElseThrow();
            access.diagnosticLevel(RtxptDiagnostics.Level.DEEP);
            var cpuMonitor=access.diagnosticMonitor();
            assertNotNull(cpuMonitor.snapshot());
            lighting.lightingWorkStatisticsEnabled(true);
            lighting.lightingReconstruction(NativeLightingReconstruction.DLSS_RR);
            var mesh=MeshAsset.builder(1,new float[]{-4,-4,0,4,-4,0,4,4,0,-4,4,0},
                    new int[]{0,1,2,0,2,3},new long[]{1,1})
                    .lightmapCoordinates(new float[]{0,1,0,1,0,1,0,1}).build();
            var other=MeshAsset.builder(2,new float[]{10,-4,0,18,-4,0,18,4,0,10,4,0},
                    new int[]{0,1,2,0,2,3},new long[]{1,1}).build();
            var texture=TextureAsset.builder(7,1,1).pixelsRgba8(new byte[]{(byte)255,(byte)255,(byte)255,(byte)255}).build();
            sparse.apply(SceneTransaction.builder(1).resetScene()
                    .upsert(texture).upsert(MaterialAsset.builder(1).baseColorTextureId(7).doubleSided(true).build()).upsert(mesh).upsert(other)
                    .upsert(SceneInstance.builder(1,1).build()).upsert(SceneInstance.builder(2,2).build()).build(),
                    List.of(source(1,-1,1,0,0),source(2,0,0,1,0),source(3,1,0,0,1)),LongBuffer.allocate(0));
            lighting.publishLightingAttributes(new NativeLightingPublication(1,
                    List.of(NativeLightingPublication.Instance.receiver(1)),List.of(),null,null));
            submit(renderer,lighting,access,1,1,0);
            var monitor=access.protocolMonitor();
            try {
                var nativeObserved=java.util.concurrent.CompletableFuture.supplyAsync(cpuMonitor::snapshot).get(2,java.util.concurrent.TimeUnit.SECONDS);
                assertFalse(nativeObserved.events().isEmpty());
                assertTrue(nativeObserved.events().stream().anyMatch(e->e.stage()==RtxptDiagnostics.Stage.DEVICE_INITIALIZE));
                var observed=java.util.concurrent.CompletableFuture.supplyAsync(monitor::snapshot).get(2,java.util.concurrent.TimeUnit.SECONDS);
                assertTrue(observed.token()>0);assertFalse(observed.events().isEmpty());
            }catch(Exception failure){throw new AssertionError("Independent protocol observer failed",failure);}
            var rr=lighting.lightingReconstruction();
            assertEquals(NativeLightingReconstruction.DLSS_RR,rr.actual());assertTrue(rr.guidesValid());
            assertEquals(1280,rr.width());assertEquals(800,rr.height());assertTrue(rr.evaluatedFrames()>0);
            var stable=access.preparationStatistics();
            submit(renderer,lighting,access,2,1,.1);
            assertEquals(stable.itemReads(),access.preparationStatistics().itemReads());
            assertEquals(stable.transformItems(),access.preparationStatistics().transformItems());
            assertEquals(stable.modelExports(),access.preparationStatistics().modelExports());
            renderer.apply(SceneTransaction.builder(2).upsert(SceneInstance.builder(1,1)
                    .transform(new AffineTransform(new float[]{1,0,0,.1f,0,1,0,0,0,0,1,0})).build()).build());
            submit(renderer,lighting,access,3,2,.1);
            assertEquals(1,access.preparationStatistics().transformItems()-stable.transformItems());
            var local=access.nativePreparationStatistics();
            renderer.apply(SceneTransaction.builder(3).upsert(MaterialAsset.builder(1).baseColorTextureId(7).doubleSided(true).roughness(.7f).build()).build());
            submit(renderer,lighting,access,4,3,.1);
            var changed=access.nativePreparationStatistics();
            assertEquals(1,changed.materialVisits()-local.materialVisits());
            assertEquals(local.meshVisits(),changed.meshVisits());assertEquals(local.indexBuilds(),changed.indexBuilds());
            var beforeGeometry=access.dynamicResourceStatistics();
            var beforeAttributes=lighting.lightingAttributeUpdateStatistics();
            var beforePreparation=access.preparationStatistics();
            var beforeAs=access.resourceMaintenance();
            renderer.apply(SceneTransaction.builder(4).upsert(MeshAsset.builder(1,
                    new float[]{-4,-4,.1f,4,-4,.1f,4,4,.1f,-4,4,.1f},new int[]{0,1,2,0,2,3},new long[]{1,1})
                    .lightmapCoordinates(new float[]{0,1,0,1,0,1,0,1}).build()).build());
            submit(renderer,lighting,access,5,4,.1);
            var afterGeometry=access.dynamicResourceStatistics();
            var afterAttributes=lighting.lightingAttributeUpdateStatistics();
            var afterAs=access.resourceMaintenance();
            assertEquals(beforeAs.blasBuilds(),afterAs.blasBuilds());
            assertTrue(afterAs.blasRefits()>beforeAs.blasRefits());
            assertEquals(beforeGeometry.attributeClears(),afterGeometry.attributeClears());
            assertEquals(1,afterGeometry.attributeBatches()-beforeGeometry.attributeBatches());
            assertEquals(1,afterGeometry.geometryVisits()-beforeGeometry.geometryVisits());
            assertEquals(6,afterAttributes.baselineCorners()-beforeAttributes.baselineCorners());
            assertEquals(6,afterAttributes.colorCorners()-beforeAttributes.colorCorners());
            assertEquals(beforePreparation.modelExports(),access.preparationStatistics().modelExports());
            assertEquals(beforePreparation.attributeInstanceVisits(),access.preparationStatistics().attributeInstanceVisits());
            texture=texture.patched(new TexturePatch(7,0,0,0,1,1,4,java.nio.ByteBuffer.wrap(new byte[]{(byte)255,0,0,(byte)255})));
            renderer.apply(SceneTransaction.builder(5).upsert(texture).build());
            submit(renderer,lighting,access,6,5,.1);
            var afterTexture=access.dynamicResourceStatistics();
            assertEquals(afterGeometry.geometryUploadBytes(),afterTexture.geometryUploadBytes());
            assertEquals(afterGeometry.attributeClears(),afterTexture.attributeClears());
            assertTrue(afterTexture.textureUploadBytes()>afterGeometry.textureUploadBytes());
            assertEquals(beforeGeometry.deviceDrains(),afterTexture.deviceDrains());
            assertEquals(beforePreparation.modelExports(),access.preparationStatistics().modelExports());
            assertEquals(NativeLightingReconstruction.DLSS_RR,lighting.lightingReconstruction().actual());
            var coverageAs=access.resourceMaintenance();
            texture=texture.patched(new TexturePatch(7,0,0,0,1,1,4,java.nio.ByteBuffer.wrap(new byte[]{(byte)255,0,0,0})));
            renderer.apply(SceneTransaction.builder(6).upsert(texture).build());
            submit(renderer,lighting,access,7,6,.1);
            texture=texture.patched(new TexturePatch(7,0,0,0,1,1,4,java.nio.ByteBuffer.wrap(new byte[]{(byte)255,0,0,(byte)255})));
            renderer.apply(SceneTransaction.builder(7).upsert(texture).build());
            submit(renderer,lighting,access,8,7,.1);
            var coverageAfter=access.resourceMaintenance();
            assertEquals(coverageAs.blasBuilds(),coverageAfter.blasBuilds());
            assertEquals(coverageAs.blasRefits(),coverageAfter.blasRefits());
            // F01 permits one static-to-dynamic candidate classification transition.
            assertTrue(coverageAfter.tlasBuilds()<=coverageAs.tlasBuilds()+1);
            for(int i=0;i<2;i++){
                texture=texture.patched(new TexturePatch(7,0,0,0,1,1,4,java.nio.ByteBuffer.wrap(new byte[]{(byte)255,0,0,(byte)(i==0?0:255)})));
                renderer.apply(SceneTransaction.builder(8+i).upsert(texture).build());
                submit(renderer,lighting,access,9+i,8+i,.1);
            }
            var animatedAs=access.resourceMaintenance();
            assertEquals(coverageAfter.blasBuilds(),animatedAs.blasBuilds());
            assertEquals(coverageAfter.blasRefits(),animatedAs.blasRefits());
            assertEquals(coverageAfter.tlasBuilds(),animatedAs.tlasBuilds());
            lighting.lightingReconstruction(NativeLightingReconstruction.NONE);
            submit(renderer,lighting,access,11,9,.1);
            assertEquals(NativeLightingReconstruction.NONE,lighting.lightingReconstruction().actual());
            var frozen=access.preparationStatistics();var nativeFrozen=access.nativePreparationStatistics();var resourceFrozen=access.dynamicResourceStatistics();
            access.diagnosticLevel(RtxptDiagnostics.Level.OFF);
            var protocolOff=monitor.snapshot();
            submit(renderer,lighting,access,12,9,.1);
            assertEquals(protocolOff.events(),monitor.snapshot().events());
            var off=access.preparationStatistics();var nativeOff=access.nativePreparationStatistics();
            assertFalse(off.collecting());assertEquals(frozen.submissions(),off.submissions());
            assertEquals(frozen.submitJavaAllocatedBytes(),off.submitJavaAllocatedBytes());
            assertFalse(nativeOff.collecting());assertEquals(nativeFrozen.indexBuilds(),nativeOff.indexBuilds());
            var resourceOff=access.dynamicResourceStatistics();
            assertFalse(resourceOff.collecting());assertEquals(resourceFrozen.validationRecords(),resourceOff.validationRecords());
            assertEquals(resourceFrozen.attributeBatches(),resourceOff.attributeBatches());
            assertFalse(lighting.lightingStatisticsCollection().effective());
            System.out.println("MC_NATIVE_LIGHTING_ROUTE_OK viewport=2560x1600 grid=1280x800 rr=true raw=true freshFrames=12 coloredSources=3 beauty=0 localUpdates=true meshRefit=true texturePatch=true coverageZeroASAfterClassification=true independentProtocol=true noGlobalAttributeClear=true noDynamicDeviceDrain=true offFrozen=true");
        }
    }
}
