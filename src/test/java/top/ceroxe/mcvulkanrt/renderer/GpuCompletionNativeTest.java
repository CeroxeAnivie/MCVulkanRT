package top.ceroxe.mcvulkanrt.renderer;

import java.time.Duration;
import java.util.List;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import top.ceroxe.mcvulkanrt.bridge.CameraFrame;
import top.ceroxe.rt.renderer.api.*;
import top.ceroxe.rt.renderer.api.interop.vulkan.VulkanFrameInterop;
import static org.junit.jupiter.api.Assertions.*;

@Tag("native")
class GpuCompletionNativeTest {
    @Test void workerDeliversExactFramesAndAbandonedHandoffsReleaseTheirLeases() throws Exception {
        try(var renderer=Renderer.open(RendererConfig.builder().cpuFrameReadbackEnabled(false)
                .temporalRendering(TemporalRenderingOptions.disabled()).build())) {
            var interop=renderer.extension(VulkanFrameInterop.class).orElseThrow();
            long revision=renderer.apply(SceneTransaction.builder(1)
                    .upsert(MaterialAsset.builder(1).doubleSided(true).shadingModel(MaterialAsset.ShadingModel.UNLIT).build())
                    .upsert(MeshAsset.triangles(1,new float[]{-5,-5,0,5,-5,0,0,5,0},new int[]{0,1,2},1)).build()).acceptedSceneRevision();
            var camera=CameraFrame.create(1,32,32,new Matrix4f().setPerspective(1,1,1000,.05f,true),new Matrix4f(),0,0,2);
            var projection=ExactProjectionState.builder(32,32).matrixLayout(ExactProjectionState.MatrixLayout.ROW_MAJOR)
                    .coordinateSystem(ExactProjectionState.CoordinateSystem.RIGHT_HANDED_NEGATIVE_Z_FORWARD)
                    .depthConvention(ExactProjectionState.DepthConvention.ZERO_TO_ONE)
                    .cameraToWorld(camera.cameraToWorld()).clipFromView(camera.projection()).build();
            for(long sequence=1;sequence<=16;sequence++) {
                long expected=sequence;
                var request=RenderFrameRequest.builder(sequence,32,32,CameraState.exactProjection(projection))
                        .minimumSceneRevision(revision).primitiveBatch(FramePrimitiveBatch.of(List.of(PrimitiveInstance.builder(1).build()))).build();
                var submitted=FrameDelivery.submitGpu(renderer,interop,request,Duration.ofSeconds(10),()->{});
                assertTrue(FrameDelivery.presentGpu(interop,submitted,lease->{
                    try(lease) {
                        assertEquals(expected,lease.descriptor().frameSequence());
                        assertEquals(revision,lease.descriptor().renderedSceneRevision());
                        assertEquals(32,lease.descriptor().width());return true;
                    }
                },()->{}));
                assertEquals(0,renderer.health().obligations().outstandingGpuFrameLeases());
            }
            var finalRequest=RenderFrameRequest.builder(17,32,32,CameraState.exactProjection(projection))
                    .minimumSceneRevision(revision).primitiveBatch(FramePrimitiveBatch.of(List.of(PrimitiveInstance.builder(1).build()))).build();
            var pending=FrameDelivery.submitGpu(renderer,interop,finalRequest,Duration.ofSeconds(10),()->{});
            FrameDelivery.abandon(pending);
            // Join the abandoned handoff so both "already ready" and "still polling" lifetimes end before checking ownership.
            assertThrows(IllegalStateException.class,()->FrameDelivery.presentGpu(interop,pending,lease->{lease.close();return true;},()->{}));
            assertEquals(0,renderer.health().obligations().outstandingGpuFrameLeases());
            System.out.println("GPU_COMPLETION_HANDOFF_OK: 16 exact frames, no outstanding leases, abandoned handoff drained");
        } finally {FrameWait.closeCurrentThread();}
    }
}
