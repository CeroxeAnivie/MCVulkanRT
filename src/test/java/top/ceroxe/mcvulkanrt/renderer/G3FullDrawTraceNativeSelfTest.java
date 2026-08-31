package top.ceroxe.mcvulkanrt.renderer;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import top.ceroxe.mcvulkanrt.semantic.SemanticFramePackage;
import top.ceroxe.rt.renderer.api.AccelerationStructureBuildMode;
import top.ceroxe.rt.renderer.api.AccelerationStructureInstance;
import top.ceroxe.rt.renderer.api.AccelerationStructureResource;
import top.ceroxe.rt.renderer.api.BindBindingSetCommand;
import top.ceroxe.rt.renderer.api.BindRayTracingPipelineCommand;
import top.ceroxe.rt.renderer.api.BindingKey;
import top.ceroxe.rt.renderer.api.BindingSet;
import top.ceroxe.rt.renderer.api.BindingType;
import top.ceroxe.rt.renderer.api.ByteRange;
import top.ceroxe.rt.renderer.api.BuildTopLevelAccelerationStructureCommand;
import top.ceroxe.rt.renderer.api.CommandExecutionEvidence;
import top.ceroxe.rt.renderer.api.ClearColorCommand;
import top.ceroxe.rt.renderer.api.ClearColorValue;
import top.ceroxe.rt.renderer.api.RenderCommandTransaction;
import top.ceroxe.rt.renderer.api.RenderResourceTransaction;
import top.ceroxe.rt.renderer.api.RenderResourceId;
import top.ceroxe.rt.renderer.api.Renderer;
import top.ceroxe.rt.renderer.api.RendererBootstrap;
import top.ceroxe.rt.renderer.api.RendererPreset;
import top.ceroxe.rt.renderer.api.ResourceData;
import top.ceroxe.rt.renderer.api.ResourceSlice;
import top.ceroxe.rt.renderer.api.ResourceVersion;
import top.ceroxe.rt.renderer.api.RayTracingPipelineState;
import top.ceroxe.rt.renderer.api.TraceRaysCommand;
import top.ceroxe.rt.renderer.api.WriteBufferCommand;
import top.ceroxe.rt.renderer.api.AccelerationStructureKind;
import top.ceroxe.rt.renderer.api.AffineTransform3x4;
import top.ceroxe.rt.renderer.api.ShaderStage;

/** Stage-6 native gate: admitted package -> BLAS -> TLAS -> trace -> exact presented output. */
public final class G3FullDrawTraceNativeSelfTest {
    private G3FullDrawTraceNativeSelfTest() {
    }

    public static void main(String[] args) throws Exception {
        SemanticFramePackage source = G3FullDrawPackageAdmissionSelfTest.packageValue(true, 2);
        G3FullDrawPackageAdmission.Admission admission = G3FullDrawPackageAdmission.admit(source);
        if (!admission.accepted()) throw new IllegalStateException("stage-6 admission rejected fixture: "
                + admission.rejection());
        G3FullDrawPackageAdmission.DrawPlan draw = admission.draws().get(0);
        var output = admission.output();
        var vertices = admission.resources().buffer(draw.geometry().key().vertexBuffer());
        ResourceSlice.BufferSlice vertexSlice = new ResourceSlice.BufferSlice(vertices, new ByteRange(0L, 36L));
        AccelerationStructureResource tlas = new AccelerationStructureResource(new RenderResourceId(0x7603L),
                ResourceVersion.initial(), AccelerationStructureKind.TOP_LEVEL, false);
        BuildTopLevelAccelerationStructureCommand tlasBuild = new BuildTopLevelAccelerationStructureCommand(tlas,
                AccelerationStructureBuildMode.BUILD, List.of(
                        new AccelerationStructureInstance(draw.blas().resource(), AffineTransform3x4.identity(),
                                0, 0xff, 0, true, false),
                        new AccelerationStructureInstance(draw.blas().resource(),
                                new AffineTransform3x4(1, 0, 0, 0.25f, 0, 1, 0, 0, 0, 0, 1, 0),
                                1, 0xff, 0, true, false)));
        RayTracingPipelineState pipeline = G3MultiGeometryApiNativeSelfTest.pipeline();
        BindingSet bindings = new BindingSet(pipeline.program().bindingLayout(), Map.of(
                new BindingKey(0, 0), List.of(new BindingSet.TextureValue(output,
                        BindingType.READ_WRITE_STORAGE_TEXTURE)),
                new BindingKey(0, 1), List.of(new BindingSet.AccelerationStructureValue(tlas))));

        try (Renderer renderer = RendererBootstrap.open("vulkan-rt", RendererPreset.CPU_READBACK.configuration())) {
            if (renderer.status() != Renderer.Status.READY) throw new IllegalStateException("RTAPI renderer is not ready: "
                    + renderer.health());
            requireAccepted(renderer.submitResources(new RenderResourceTransaction(0L,
                    List.of(vertices), List.of(output.texture()), List.of())));
            CommandExecutionEvidence blas = renderer.submitCommands(new RenderCommandTransaction(0L,
                    List.of(new ClearColorCommand(new ResourceSlice.TextureSlice(output.texture(), output.range()),
                            new ClearColorValue(0.0f, 0.0f, 0.0f, 1.0f)),
                            new WriteBufferCommand(vertexSlice, new ResourceData(verticesBytes())), draw.build().orElseThrow())));
            requireRecorded(blas, "BLAS");
            await(renderer, 0L);
            CommandExecutionEvidence tlasEvidence = renderer.submitCommands(new RenderCommandTransaction(1L,
                    List.of(tlasBuild)));
            requireRecorded(tlasEvidence, "TLAS");
            await(renderer, 1L);
            CommandExecutionEvidence outputEvidence = null;
            final int repeatedFrames = 8;
            for (int frame = 0; frame < repeatedFrames; frame++) {
                long clearSequence = 2L + frame * 2L;
                CommandExecutionEvidence clear = renderer.submitCommands(new RenderCommandTransaction(clearSequence,
                        List.of(new ClearColorCommand(new ResourceSlice.TextureSlice(output.texture(), output.range()),
                                new ClearColorValue(0.0f, 0.0f, 0.0f, 1.0f)))));
                requireRecorded(clear, "output clear");
                await(renderer, clearSequence);
                long traceSequence = clearSequence + 1L;
                CommandExecutionEvidence trace = renderer.submitCommands(new RenderCommandTransaction(traceSequence,
                        List.of(new BindRayTracingPipelineCommand(pipeline), BindBindingSetCommand.fixed(bindings),
                                new TraceRaysCommand(output, 1, 1, 1))));
                requireRecorded(trace, "trace");
                outputEvidence = await(renderer, traceSequence);
                if (outputEvidence.outcome() != CommandExecutionEvidence.Outcome.OUTPUT_PRODUCED
                        || outputEvidence.outputResource().isEmpty()
                        || !outputEvidence.outputResource().orElseThrow().equals(output.texture().id())) {
                    throw new IllegalStateException("stage-6 trace did not produce exact presented output: " + outputEvidence);
                }
            }
            System.out.println("G3_FULL_DRAW_TRACE_NATIVE_OK draws=" + admission.draws().size()
                    + " blasUnique=1 tlasInstances=2 repeatedFrames=" + repeatedFrames
                    + " output=OUTPUT_PRODUCED deviceLost=false");
        }
    }

    private static ByteBuffer verticesBytes() {
        return ByteBuffer.allocateDirect(36).order(ByteOrder.nativeOrder())
                .putFloat(-0.75f).putFloat(-0.5f).putFloat(0.0f)
                .putFloat(0.75f).putFloat(-0.5f).putFloat(0.0f)
                .putFloat(0.0f).putFloat(0.75f).putFloat(0.0f).flip();
    }

    private static CommandExecutionEvidence await(Renderer renderer, long sequence) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        CommandExecutionEvidence latest;
        do {
            latest = renderer.commandExecutionEvidence(sequence).orElseThrow();
            if (latest.outcome() == CommandExecutionEvidence.Outcome.GPU_COMPLETED
                    || latest.outcome() == CommandExecutionEvidence.Outcome.OUTPUT_PRODUCED) return latest;
            if (latest.outcome() != CommandExecutionEvidence.Outcome.RECORDED) {
                throw new IllegalStateException("stage-6 command failed: " + latest);
            }
            Thread.sleep(1L);
        } while (System.nanoTime() < deadline);
        throw new IllegalStateException("stage-6 command timed out: " + latest);
    }

    private static void requireRecorded(CommandExecutionEvidence evidence, String label) {
        if (evidence.outcome() != CommandExecutionEvidence.Outcome.RECORDED
                && evidence.outcome() != CommandExecutionEvidence.Outcome.GPU_COMPLETED
                && evidence.outcome() != CommandExecutionEvidence.Outcome.OUTPUT_PRODUCED) {
            throw new IllegalStateException(label + " command rejected: outcome=" + evidence.outcome()
                    + " reason=" + evidence.reason() + " detail=" + evidence.detail());
        }
    }

    private static void requireAccepted(top.ceroxe.rt.renderer.api.ResourceTransactionEvidence evidence) {
        if (evidence.outcome() != top.ceroxe.rt.renderer.api.ResourceTransactionEvidence.Outcome.ACCEPTED) {
            throw new IllegalStateException("resource transaction rejected: " + evidence);
        }
    }
}
