package top.ceroxe.mcvulkanrt.renderer;

import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.List;
import top.ceroxe.mcvulkanrt.semantic.SemanticFramePackage;
import top.ceroxe.rt.renderer.api.BufferResource;
import top.ceroxe.rt.renderer.api.CommandExecutionEvidence;
import top.ceroxe.rt.renderer.api.RenderCommandTransaction;
import top.ceroxe.rt.renderer.api.RenderResourceTransaction;
import top.ceroxe.rt.renderer.api.Renderer;
import top.ceroxe.rt.renderer.api.RendererBootstrap;
import top.ceroxe.rt.renderer.api.RendererPreset;
import top.ceroxe.rt.renderer.api.ResourceData;
import top.ceroxe.rt.renderer.api.ResourceSlice;
import top.ceroxe.rt.renderer.api.RenderResourceId;
import top.ceroxe.rt.renderer.api.WriteBufferCommand;

/** Optional hardware gate for the first stage-6 bounded full-draw batch. */
public final class G3FullDrawBatchNativeSelfTest {
    private G3FullDrawBatchNativeSelfTest() {
    }

    public static void main(String[] args) throws Exception {
        SemanticFramePackage source = G3FullDrawPackageAdmissionSelfTest.packageValue(true);
        G3FullDrawPackageAdmission.Admission admission = G3FullDrawPackageAdmission.admit(source);
        if (!admission.accepted()) throw new IllegalStateException("stage-6 admission rejected fixture: "
                + admission.rejection());
        G3FullDrawPackageAdmission.DrawPlan plan = admission.draws().get(0);
        BufferResource vertices = admission.resources().buffer(plan.geometry().key().vertexBuffer());
        ResourceSlice.BufferSlice destination = new ResourceSlice.BufferSlice(vertices,
                new top.ceroxe.rt.renderer.api.ByteRange(plan.geometry().shaderGeometry().vertices().range().offsetBytes(),
                        plan.geometry().shaderGeometry().vertices().range().lengthBytes()));
        ByteBuffer bytes = ByteBuffer.allocateDirect(Math.toIntExact(destination.range().lengthBytes()));
        admission.assets().readKnown(new top.ceroxe.mcvulkanrt.semantic.SemanticContentSlice(
                plan.geometry().key().vertexBuffer(), 0, plan.geometry().shaderGeometry().vertices().range().offsetBytes(),
                destination.range().lengthBytes()), bytes);
        bytes.flip();
        try (Renderer renderer = RendererBootstrap.open("vulkan-rt", RendererPreset.CPU_READBACK.configuration())) {
            if (renderer.status() != Renderer.Status.READY) throw new IllegalStateException("RTAPI renderer is not ready: "
                    + renderer.health());
            requireAccepted(renderer.submitResources(new RenderResourceTransaction(0L,
                    List.of(vertices), List.of(), List.of())));
            CommandExecutionEvidence recorded = renderer.submitCommands(new RenderCommandTransaction(0L,
                    List.of(new WriteBufferCommand(destination, new ResourceData(bytes)), plan.build().orElseThrow())));
            if (recorded.outcome() != CommandExecutionEvidence.Outcome.RECORDED
                    && recorded.outcome() != CommandExecutionEvidence.Outcome.GPU_COMPLETED) {
                throw new IllegalStateException("stage-6 native batch was rejected: " + recorded);
            }
            CommandExecutionEvidence completed = await(renderer, 0L);
            if (completed.outcome() != CommandExecutionEvidence.Outcome.GPU_COMPLETED
                    && completed.outcome() != CommandExecutionEvidence.Outcome.OUTPUT_PRODUCED) {
                throw new IllegalStateException("stage-6 native batch did not complete: " + completed);
            }
            System.out.println("G3_FULL_DRAW_BATCH_NATIVE_OK draws=" + admission.draws().size()
                    + " geometries=" + admission.draws().size() + " evidence=" + completed.outcome()
                    + " deviceLost=false");
        }
    }

    private static CommandExecutionEvidence await(Renderer renderer, long sequence) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        CommandExecutionEvidence latest;
        do {
            latest = renderer.commandExecutionEvidence(sequence).orElseThrow();
            if (latest.outcome() == CommandExecutionEvidence.Outcome.GPU_COMPLETED
                    || latest.outcome() == CommandExecutionEvidence.Outcome.OUTPUT_PRODUCED) return latest;
            if (latest.outcome() != CommandExecutionEvidence.Outcome.RECORDED) {
                throw new IllegalStateException("stage-6 native batch failed: " + latest);
            }
            Thread.sleep(1L);
        } while (System.nanoTime() < deadline);
        throw new IllegalStateException("stage-6 native batch timed out: " + latest);
    }

    private static void requireAccepted(top.ceroxe.rt.renderer.api.ResourceTransactionEvidence evidence) {
        if (evidence.outcome() != top.ceroxe.rt.renderer.api.ResourceTransactionEvidence.Outcome.ACCEPTED) {
            throw new IllegalStateException("resource transaction rejected: " + evidence);
        }
    }
}
