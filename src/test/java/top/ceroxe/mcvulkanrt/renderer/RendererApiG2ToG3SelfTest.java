package top.ceroxe.mcvulkanrt.renderer;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import top.ceroxe.mcvulkanrt.semantic.BorrowedByteWindow;
import top.ceroxe.mcvulkanrt.semantic.ContentPromotion;
import top.ceroxe.mcvulkanrt.semantic.OwnedSemanticAssets;
import top.ceroxe.mcvulkanrt.semantic.SemanticContentSlice;
import top.ceroxe.mcvulkanrt.semantic.SemanticResourceDescriptor;
import top.ceroxe.mcvulkanrt.semantic.SemanticResourceId;
import top.ceroxe.rt.renderer.api.AccelerationStructureBuildMode;
import top.ceroxe.rt.renderer.api.AccelerationStructureInstance;
import top.ceroxe.rt.renderer.api.AccelerationStructureKind;
import top.ceroxe.rt.renderer.api.AccelerationStructureResource;
import top.ceroxe.rt.renderer.api.AccelerationStructureTriangleGeometry;
import top.ceroxe.rt.renderer.api.AffineTransform3x4;
import top.ceroxe.rt.renderer.api.BindingKey;
import top.ceroxe.rt.renderer.api.BindingLayout;
import top.ceroxe.rt.renderer.api.BindingLayoutEntry;
import top.ceroxe.rt.renderer.api.BindingSet;
import top.ceroxe.rt.renderer.api.BindingType;
import top.ceroxe.rt.renderer.api.BuildBottomLevelAccelerationStructureCommand;
import top.ceroxe.rt.renderer.api.ClearColorCommand;
import top.ceroxe.rt.renderer.api.CommandExecutionEvidence;
import top.ceroxe.rt.renderer.api.FrameOutputFormat;
import top.ceroxe.rt.renderer.api.RayTracingPipelineState;
import top.ceroxe.rt.renderer.api.RayTracingShaderGroup;
import top.ceroxe.rt.renderer.api.RenderCommand;
import top.ceroxe.rt.renderer.api.RenderCommandTransaction;
import top.ceroxe.rt.renderer.api.RenderResourceId;
import top.ceroxe.rt.renderer.api.RenderResourceTransaction;
import top.ceroxe.rt.renderer.api.Renderer;
import top.ceroxe.rt.renderer.api.RenderingSemanticCapabilities;
import top.ceroxe.rt.renderer.api.ResourceData;
import top.ceroxe.rt.renderer.api.ResourceGenerationKey;
import top.ceroxe.rt.renderer.api.ResourceResidencyEvidence;
import top.ceroxe.rt.renderer.api.ResourceSlice;
import top.ceroxe.rt.renderer.api.ResourceTransactionEvidence;
import top.ceroxe.rt.renderer.api.ResourceVersion;
import top.ceroxe.rt.renderer.api.ShaderModule;
import top.ceroxe.rt.renderer.api.ShaderProgram;
import top.ceroxe.rt.renderer.api.ShaderReflection;
import top.ceroxe.rt.renderer.api.ShaderStage;
import top.ceroxe.rt.renderer.api.TraceRaysCommand;
import top.ceroxe.rt.renderer.api.WriteBufferCommand;
import top.ceroxe.rt.renderer.api.WriteTextureCommand;

/**
 * End-to-end contract test for the G2-to-G3 hand-off.
 *
 * <p>It starts with a G2-owned buffer, feeds the normal synchronous projector, publishes the
 * resulting generic resource, observes its explicit upload fence, and then submits one full RT
 * command bundle. The simulated backend never fabricates readiness: newly published generations
 * stay {@code ACCEPTED}, writes become {@code UPLOAD_RECORDED}, and only {@link #completeAll}
 * produces {@code GPU_READY}. This catches the class of integration failures that formerly only
 * appeared in a Minecraft smoke run while leaving real Vulkan and host-presentation validation to
 * smoke.</p>
 */
public final class RendererApiG2ToG3SelfTest {
    private RendererApiG2ToG3SelfTest() {
    }

    public static void main(String[] args) {
        verifyOwnedG2BytesReachOrderedG3Trace();
        System.out.println("RENDERER_API_G2_TO_G3_OK");
    }

    private static void verifyOwnedG2BytesReachOrderedG3Trace() {
        SimulatedRenderer backend = new SimulatedRenderer();
        OwnedSemanticAssets assets = new OwnedSemanticAssets(8, 4096);
        SemanticResourceId positionsId = new SemanticResourceId(41L);
        SemanticResourceDescriptor.Buffer descriptor = new SemanticResourceDescriptor.Buffer(32L, 36L);
        assets.register(positionsId, descriptor);

        try (RendererApiSession session = RendererApiSession.attachResourceOnly(backend.renderer(), assets, 8)) {
            RendererCommandProjector projector = session.projector();
            projector.beginFrame();
            projector.resourceRegistered(positionsId, descriptor);
            ByteBuffer source = ByteBuffer.allocate(36).order(ByteOrder.LITTLE_ENDIAN)
                    .putFloat(0.0f).putFloat(0.0f).putFloat(0.0f)
                    .putFloat(1.0f).putFloat(0.0f).putFloat(0.0f)
                    .putFloat(0.0f).putFloat(1.0f).putFloat(0.0f);
            source.flip();
            byte[] expectedOwnedBytes = bytes(source);
            SemanticContentSlice sourceSlice = new SemanticContentSlice(positionsId, 0, 0L, 36L);
            try (BorrowedByteWindow borrowed = BorrowedByteWindow.open(source)) {
                ContentPromotion promotion = assets.promote(sourceSlice, borrowed);
                projector.resourceContentPromoted(sourceSlice, promotion, borrowed);
            }
            projector.submitted(1L, 1L);
            RendererApiExecutionBatch pending = projector.pendingCommandBatch();
            require(pending != null, "projector did not publish its owned generic upload batch");
            ResourceTransactionEvidence publication = session.submitProviderResources(
                    pending.resourceTransaction());
            require(publication.outcome() == ResourceTransactionEvidence.Outcome.ACCEPTED,
                    "owned generic resource publication was not accepted");
            projector.acknowledgeChangedResources(pending.changedResources());
            CommandExecutionEvidence upload = session.submitProjectedCommands(pending);
            require(upload.outcome().accepted(), "owned generic upload batch was not accepted");
            projector.acknowledgeCommandBatch(pending, upload.transactionSequence());

            require(Arrays.equals(backend.writeBytes(positionsId.value()), expectedOwnedBytes),
                    "G2-owned vertex bytes did not reach the G3 upload exactly");
            int uploadCommandCount = backend.commandNames().size();
            require(uploadCommandCount == 1
                            && backend.commandNames().getFirst().equals(WriteBufferCommand.class.getSimpleName()),
                    "G2 upload transaction was not isolated from the later RT transaction");
            RayTracingPipelineState pipeline = pipeline();
            RendererApiRtOutputResource.Output output = RendererApiRtOutputResource.create(
                    200L, 1, 1, FrameOutputFormat.SDR_RGBA8, 0L);
            ResourceTransactionEvidence outputPublication = session.submitProviderResources(output.transaction());
            require(outputPublication.outcome() == ResourceTransactionEvidence.Outcome.ACCEPTED,
                    "G3 output resource was not published");

            RendererApiRtSubmission submission = submission(projector.resources().buffer(positionsId), pipeline,
                    output);
            require(session.firstUnreadableGeneration(submission).isPresent(),
                    "G3 accepted G2 storage before its upload fence completed");
            backend.completeAll();
            require(session.firstUnreadableGeneration(submission).isEmpty(),
                    "completed G2 storage did not become readable by G3");

            CommandExecutionEvidence trace = session.submitRayTracing(submission);
            require(trace.outcome().accepted(), "G3 trace transaction was not accepted");
            require(backend.commandNames().subList(uploadCommandCount, backend.commandNames().size()).equals(List.of(
                    ClearColorCommand.class.getSimpleName(),
                    BuildBottomLevelAccelerationStructureCommand.class.getSimpleName(),
                    "BuildTopLevelAccelerationStructureCommand",
                    "BindRayTracingPipelineCommand",
                    "BindBindingSetCommand",
                    TraceRaysCommand.class.getSimpleName())),
                    "G3 command order lost output initialization, AS build, binding, or trace");
            backend.completeAll();
            require(backend.residency(ResourceGenerationKey.of(output.texture())).outcome()
                            == ResourceResidencyEvidence.Outcome.GPU_READY,
                    "trace output never reached GPU_READY after its simulated fence completion");
        }
    }

    private static RendererApiRtSubmission submission(top.ceroxe.rt.renderer.api.BufferResource positions,
            RayTracingPipelineState pipeline, RendererApiRtOutputResource.Output output) {
        ResourceSlice.BufferSlice positionSlice = new ResourceSlice.BufferSlice(positions,
                new top.ceroxe.rt.renderer.api.ByteRange(0L, 36L));
        AccelerationStructureResource blas = new AccelerationStructureResource(new RenderResourceId(201L),
                ResourceVersion.initial(), AccelerationStructureKind.BOTTOM_LEVEL, false);
        AccelerationStructureResource tlas = new AccelerationStructureResource(new RenderResourceId(202L),
                ResourceVersion.initial(), AccelerationStructureKind.TOP_LEVEL, false);
        BuildBottomLevelAccelerationStructureCommand build = new BuildBottomLevelAccelerationStructureCommand(blas,
                AccelerationStructureBuildMode.BUILD,
                List.of(new AccelerationStructureTriangleGeometry(positionSlice, 12, 3, null, null, 0)));
        BindingKey input = new BindingKey(0, 2);
        return new RendererApiRtSubmission(7L, pipeline, pipeline.program().bindingLayout(),
                new BindingKey(0, 0), new BindingKey(0, 1), output.view(), tlas,
                Optional.of(new top.ceroxe.rt.renderer.api.BuildTopLevelAccelerationStructureCommand(tlas,
                        AccelerationStructureBuildMode.BUILD,
                        List.of(new AccelerationStructureInstance(blas, AffineTransform3x4.identity(), 0, 0xff, 0,
                                true, false)))),
                List.of(build),
                List.of(new AccelerationStructureInstance(blas, AffineTransform3x4.identity(), 0, 0xff, 0,
                        true, false)),
                Map.of(input, List.of(new BindingSet.BufferValue(positions,
                        new top.ceroxe.rt.renderer.api.ByteRange(0L, 36L), BindingType.READ_ONLY_STORAGE_BUFFER))),
                1, 1, 1, List.of(), List.of(new ClearColorCommand(new ResourceSlice.TextureSlice(
                        output.view().texture(), output.view().range()),
                        new top.ceroxe.rt.renderer.api.ClearColorValue(0.0f, 0.0f, 0.0f, 1.0f))));
    }

    private static RayTracingPipelineState pipeline() {
        BindingLayout layout = new BindingLayout(List.of(
                entry(0, BindingType.READ_WRITE_STORAGE_TEXTURE, ShaderStage.RAY_GENERATION),
                entry(1, BindingType.ACCELERATION_STRUCTURE, ShaderStage.RAY_GENERATION),
                entry(2, BindingType.READ_ONLY_STORAGE_BUFFER, ShaderStage.RAY_CLOSEST_HIT)));
        ShaderModule raygen = module(301L, ShaderStage.RAY_GENERATION, layout);
        ShaderModule miss = module(302L, ShaderStage.RAY_MISS, layout);
        ShaderModule hit = module(303L, ShaderStage.RAY_CLOSEST_HIT, layout);
        ShaderProgram program = new ShaderProgram(new RenderResourceId(304L), ResourceVersion.initial(),
                ShaderProgram.Kind.RAY_TRACING, List.of(raygen, miss, hit), layout, 0);
        return new RayTracingPipelineState(program, List.of(
                RayTracingShaderGroup.general(raygen), RayTracingShaderGroup.general(miss),
                RayTracingShaderGroup.triangles(hit, null)), 1);
    }

    private static BindingLayoutEntry entry(int binding, BindingType type, ShaderStage stage) {
        return new BindingLayoutEntry(new BindingKey(0, binding), type, 1, java.util.Set.of(stage), false);
    }

    private static ShaderModule module(long id, ShaderStage stage, BindingLayout layout) {
        ByteBuffer bytes = ByteBuffer.allocateDirect(20).order(ByteOrder.LITTLE_ENDIAN);
        bytes.putInt(RendererApiSpirvModuleLoader.SPIRV_MAGIC).putInt(0).putInt(0).putInt(0).putInt(0).flip();
        List<BindingLayoutEntry> reflection = layout.entries().stream()
                .filter(entry -> entry.visibleStages().contains(stage)).toList();
        return new ShaderModule(new RenderResourceId(id), ResourceVersion.initial(), stage, "main", bytes,
                new ShaderReflection(reflection, 0));
    }

    private static byte[] bytes(ByteBuffer source) {
        ByteBuffer copy = source.duplicate();
        byte[] result = new byte[copy.remaining()];
        copy.get(result);
        return result;
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    /** Deterministic generic-backend model with explicit, caller-driven fence completion. */
    private static final class SimulatedRenderer implements InvocationHandler {
        private final Map<ResourceGenerationKey, ResourceResidencyEvidence> residency = new HashMap<>();
        private final Map<Long, CommandExecutionEvidence> commands = new HashMap<>();
        private final Map<Long, byte[]> writesByResourceId = new HashMap<>();
        private final List<String> commandNames = new ArrayList<>();
        private final Map<Long, RenderResourceId> traceOutputs = new HashMap<>();
        private final RenderingSemanticCapabilities capabilities = executableCapabilities();
        private boolean closed;

        Renderer renderer() {
            return (Renderer) Proxy.newProxyInstance(Renderer.class.getClassLoader(), new Class<?>[]{Renderer.class}, this);
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] arguments) {
            Object[] args = arguments == null ? new Object[0] : arguments;
            return switch (method.getName()) {
                case "renderingSemanticCapabilities" -> capabilities;
                case "submitResources" -> submitResources((RenderResourceTransaction) args[0]);
                case "resourceResidencyEvidence" -> Optional.ofNullable(residency.get(args[0]));
                case "submitCommands" -> submitCommands((RenderCommandTransaction) args[0]);
                case "commandExecutionEvidence" -> Optional.ofNullable(commands.get(args[0]));
                case "status" -> closed ? Renderer.Status.CLOSED : Renderer.Status.READY;
                case "close" -> {
                    closed = true;
                    yield null;
                }
                case "toString" -> "RendererApiG2ToG3SelfTest.SimulatedRenderer";
                default -> throw new UnsupportedOperationException("unexpected G3 test renderer method: "
                        + method.getName());
            };
        }

        private ResourceTransactionEvidence submitResources(RenderResourceTransaction transaction) {
            ArrayList<ResourceResidencyEvidence> accepted = new ArrayList<>();
            transaction.buffers().forEach(resource -> accepted.add(accept(ResourceGenerationKey.of(resource),
                    transaction.revision())));
            transaction.textures().forEach(resource -> accepted.add(accept(ResourceGenerationKey.of(resource),
                    transaction.revision())));
            return new ResourceTransactionEvidence(transaction.revision(), ResourceTransactionEvidence.Outcome.ACCEPTED,
                    accepted, "G3 self-test resource admission");
        }

        private ResourceResidencyEvidence accept(ResourceGenerationKey key, long revision) {
            if (residency.putIfAbsent(key, ResourceResidencyEvidence.accepted(key, revision,
                    "G3 self-test storage accepted")) != null) {
                throw new AssertionError("G3 re-published one exact resource generation: " + key);
            }
            return residency.get(key);
        }

        private CommandExecutionEvidence submitCommands(RenderCommandTransaction transaction) {
            for (RenderCommand command : transaction.commands()) {
                commandNames.add(command.getClass().getSimpleName());
                switch (command) {
                    case WriteBufferCommand write -> {
                        markRecorded(ResourceGenerationKey.of(write.destination().resource()), transaction.sequence());
                        writesByResourceId.put(write.destination().resource().id().value(), bytes(write.data().bytes()));
                    }
                    case WriteTextureCommand write -> markRecorded(
                            ResourceGenerationKey.of(write.destination().resource()), transaction.sequence());
                    case ClearColorCommand clear -> markRecorded(
                            ResourceGenerationKey.of(clear.destination().resource()), transaction.sequence());
                    case TraceRaysCommand trace -> traceOutputs.put(transaction.sequence(), trace.output().texture().id());
                    default -> {
                        // AS build and bindings are asserted through the ordered command sequence.
                    }
                }
            }
            CommandExecutionEvidence evidence = new CommandExecutionEvidence(transaction.sequence(),
                    CommandExecutionEvidence.Outcome.RECORDED, CommandExecutionEvidence.Reason.NONE,
                    OptionalLong.of(transaction.sequence()), Optional.empty(), 0L,
                    "G3 self-test commands recorded");
            commands.put(transaction.sequence(), evidence);
            return evidence;
        }

        private void markRecorded(ResourceGenerationKey key, long sequence) {
            ResourceResidencyEvidence current = residency.get(key);
            if (current == null) throw new AssertionError("G3 wrote an unpublished generation: " + key);
            if (current.outcome() == ResourceResidencyEvidence.Outcome.UPLOAD_RECORDED) return;
            ResourceResidencyEvidence next = new ResourceResidencyEvidence(key,
                    ResourceResidencyEvidence.Outcome.UPLOAD_RECORDED, current.transactionRevision(),
                    OptionalLong.of(sequence), OptionalLong.empty(), "G3 self-test upload recorded");
            current.requireNext(next);
            residency.put(key, next);
        }

        void completeAll() {
            for (Map.Entry<ResourceGenerationKey, ResourceResidencyEvidence> entry : List.copyOf(residency.entrySet())) {
                ResourceResidencyEvidence current = entry.getValue();
                if (current.outcome() != ResourceResidencyEvidence.Outcome.UPLOAD_RECORDED) continue;
                ResourceResidencyEvidence ready = new ResourceResidencyEvidence(entry.getKey(),
                        ResourceResidencyEvidence.Outcome.GPU_READY, current.transactionRevision(),
                        current.submissionSequence(), OptionalLong.empty(), "G3 self-test fence complete");
                current.requireNext(ready);
                residency.put(entry.getKey(), ready);
            }
            for (Map.Entry<Long, CommandExecutionEvidence> entry : List.copyOf(commands.entrySet())) {
                CommandExecutionEvidence current = entry.getValue();
                if (!current.outcome().recorded()) continue;
                RenderResourceId output = traceOutputs.get(entry.getKey());
                commands.put(entry.getKey(), new CommandExecutionEvidence(entry.getKey(),
                        output == null ? CommandExecutionEvidence.Outcome.GPU_COMPLETED
                                : CommandExecutionEvidence.Outcome.OUTPUT_PRODUCED,
                        CommandExecutionEvidence.Reason.NONE, OptionalLong.of(entry.getKey()),
                        output == null ? Optional.empty() : Optional.of(output), 0L,
                        "G3 self-test fence complete"));
            }
        }

        ResourceResidencyEvidence residency(ResourceGenerationKey key) {
            return Optional.ofNullable(residency.get(key)).orElseThrow(() -> new AssertionError(
                    "G3 test queried an unpublished generation: " + key));
        }

        byte[] writeBytes(long resourceId) {
            byte[] bytes = writesByResourceId.get(resourceId);
            if (bytes == null) throw new AssertionError("G3 test has no uploaded bytes for resource " + resourceId);
            return bytes;
        }

        List<String> commandNames() {
            return List.copyOf(commandNames);
        }

        private static RenderingSemanticCapabilities executableCapabilities() {
            RenderingSemanticCapabilities.Builder result = RenderingSemanticCapabilities.builder();
            for (RenderingSemanticCapabilities.Feature feature : RenderingSemanticCapabilities.Feature.values()) {
                result.feature(feature, new RenderingSemanticCapabilities.Entry(
                        RenderingSemanticCapabilities.Status.EXECUTABLE, "G3 self-test executable"));
            }
            return result.build();
        }
    }
}
