package top.ceroxe.mcvulkanrt.renderer;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import top.ceroxe.mcvulkanrt.semantic.BorrowedByteWindow;
import top.ceroxe.mcvulkanrt.semantic.OwnedSemanticAssets;
import top.ceroxe.mcvulkanrt.semantic.PipelineState;
import top.ceroxe.mcvulkanrt.semantic.RenderPassState;
import top.ceroxe.mcvulkanrt.semantic.SemanticCommandFanout;
import top.ceroxe.mcvulkanrt.semantic.SemanticContentSlice;
import top.ceroxe.mcvulkanrt.semantic.SemanticDrawState;
import top.ceroxe.mcvulkanrt.semantic.SemanticFormat;
import top.ceroxe.mcvulkanrt.semantic.SemanticFramePackage;
import top.ceroxe.mcvulkanrt.semantic.SemanticResourceDescriptor;
import top.ceroxe.mcvulkanrt.semantic.SemanticResourceId;
import top.ceroxe.mcvulkanrt.semantic.SemanticStateCatalog;
import top.ceroxe.mcvulkanrt.semantic.SemanticTextureAspect;
import top.ceroxe.mcvulkanrt.semantic.SemanticTextureDimension;
import top.ceroxe.mcvulkanrt.semantic.SemanticTextureViewDimension;
import top.ceroxe.mcvulkanrt.semantic.SynchronousSemanticStream;
import top.ceroxe.mcvulkanrt.semantic.VertexLayout;
import top.ceroxe.mcvulkanrt.semantic.SemanticViewState;
import top.ceroxe.mcvulkanrt.semantic.SemanticWorldFrame;
import top.ceroxe.rt.diagnostics.VulkanRtCapabilityProbe;
import top.ceroxe.rt.renderer.api.BufferResource;
import top.ceroxe.rt.renderer.api.CommandExecutionEvidence;
import top.ceroxe.rt.renderer.api.DenoisingOptions;
import top.ceroxe.rt.renderer.api.FrameCompositionEvidence;
import top.ceroxe.rt.renderer.api.FrameCompositionRequest;
import top.ceroxe.rt.renderer.api.FrameGenerationOptions;
import top.ceroxe.rt.renderer.api.FrameReconstructionOptions;
import top.ceroxe.rt.renderer.api.LowLatencyOptions;
import top.ceroxe.rt.renderer.api.RayTracingOptimizationOptions;
import top.ceroxe.rt.renderer.api.RenderResourceTransaction;
import top.ceroxe.rt.renderer.api.Renderer;
import top.ceroxe.rt.renderer.api.RendererBootstrap;
import top.ceroxe.rt.renderer.api.RendererConfig;
import top.ceroxe.rt.renderer.api.RendererDiagnostics;
import top.ceroxe.rt.renderer.api.RendererPreset;
import top.ceroxe.rt.renderer.api.ResourceGenerationKey;
import top.ceroxe.rt.renderer.api.ResourceTransactionEvidence;
import top.ceroxe.rt.renderer.api.interop.vulkan.VulkanFramePresenter;
import top.ceroxe.rt.renderer.api.interop.vulkan.VulkanFramePresenterConfig;

/**
 * Real-window acceptance for the production G2-to-G3 path.
 *
 * <p>This is intentionally not a small hand-authored RT demo. The fixture emits the same
 * platform-neutral registration, ownership, pass, binding, indexed-draw, and terminal-submit
 * callbacks as the Minecraft adapter. Those callbacks synchronously feed both the production
 * resource projector and world-frame coordinator. The resulting {@link SemanticWorldFrame}
 * is then consumed by the built-in production provider, including its captured resolvers,
 * geometry arenas, BLAS/TLAS planners, six-binding shader ABI, composition, and managed Vulkan
 * presenter.</p>
 *
 * <p>The fourth frame deliberately reuses the first slot with twice as much distinct geometry.
 * This forces metadata, vertex-arena, and index-arena replacement. The seventh frame reuses that
 * expanded slot again and proves that the accepted successor, rather than its predecessor, is
 * retained by the resolver. The assertions inspect the API transaction and presentation evidence
 * rather than recomputing the resolver's decision.</p>
 */
public final class RendererApiG2ToG3HardwareIntegration {
    private static final int WIDTH = 320;
    private static final int HEIGHT = 240;
    private static final int OUTPUT_RING_SIZE = 3;
    // Twelve frames only cover a few milliseconds on the reference GPU and can never expose a
    // multi-second render-thread stall. Keep this as a real temporal observation, not a smoke-sized
    // sample: the oracle below also requires the run to span several seconds.
    private static final int TOTAL_FRAMES = 600;
    private static final int STEADY_DRAW_COUNT = 128;
    private static final int EXPANDED_DRAW_COUNT = 256;
    private static final int PERFORMANCE_WARMUP_FRAMES = 30;
    private static final long MIN_OBSERVATION_NANOS = Duration.ofSeconds(5).toNanos();
    private static final long MAX_PRESENTATION_INTERVAL_NANOS = Duration.ofMillis(750).toNanos();
    private static final long TIMEOUT_NANOS = Duration.ofSeconds(15).toNanos();

    private static final long LEFT_VERTEX_ID = 0x5f47_3201L;
    private static final long LEFT_INDEX_ID = 0x5f47_3202L;
    private static final long RIGHT_VERTEX_ID = 0x5f47_3203L;
    private static final long RIGHT_INDEX_ID = 0x5f47_3204L;
    private static final long TRANSFORM_ID = 0x5f47_3205L;
    private static final long COLOR_TEXTURE_ID = 0x5f47_3206L;
    private static final long COLOR_VIEW_ID = 0x5f47_3207L;

    // Stable ring identities declared by RendererApiBuiltinRuntimeProvider.
    private static final long OUTPUT_BASE_ID = 0x7ffd_0000L;
    private static final long METADATA_BASE_ID = 0x7ffe_0000L;
    private static final long INDEX_ARENA_BASE_ID = 0x7ffa_0000L;
    private static final long VERTEX_ARENA_BASE_ID = 0x7ffb_0000L;

    private RendererApiG2ToG3HardwareIntegration() {
    }

    public static void main(String[] arguments) throws Exception {
        VulkanRtCapabilityProbe.Result capability = VulkanRtCapabilityProbe.capture();
        require(capability.hardwareRayTracingReady(),
                "real G2-to-G3 integration requires hardware RT: " + capability.summary());

        RendererConfig configuration = RendererPreset.MANAGED_GPU_PRESENTATION.configuration().copyBuilder()
                .frameReconstruction(FrameReconstructionOptions.disabled())
                .frameGeneration(FrameGenerationOptions.disabled())
                .denoising(DenoisingOptions.disabled())
                .rayTracingOptimizations(RayTracingOptimizationOptions.disabled())
                .lowLatency(LowLatencyOptions.disabled())
                .maxFramesInFlight(2)
                .validationEnabled(true)
                .gpuTimingsEnabled(true)
                .build();

        Renderer renderer = null;
        RendererApiSession session = null;
        RendererApiRuntimeProvider.RuntimePlan runtimePlan = null;
        VulkanFramePresenter presenter = null;
        RendererApiExecutionPath executionPath = null;
        RtCaptureCoordinator coordinator = new RtCaptureCoordinator(1_024);
        OwnedSemanticAssets assets = new OwnedSemanticAssets(16, 1L << 20);
        String stage = "bootstrap";
        Throwable primaryFailure = null;
        try {
            renderer = RendererBootstrap.open("vulkan-rt", configuration);
            runtimePlan = new RendererApiBuiltinRuntimeProvider().create();
            session = RendererApiSession.attachResourceOnly(renderer, assets, 64);
            require(session.rtTakeoverCapable(), "real provider does not expose the complete RT takeover contract");
            executionPath = new RendererApiExecutionPath(session, runtimePlan.frames());
            ProductionCaptureFixture capture = new ProductionCaptureFixture(session, coordinator, assets);

            stage = "open managed Vulkan presenter window";
            presenter = VulkanFramePresenter.open(renderer, VulkanFramePresenterConfig.builder()
                    .title("MCVulkanRT production-chain G2-G3 integration")
                    .initialExtent(WIDTH, HEIGHT)
                    .resizable(false)
                    .presentMode(VulkanFramePresenterConfig.PresentMode.UNCAPPED)
                    .maximumFramesQueuedAhead(1)
                    .build());
            presenter.setOverlayText("Production G2->G3 chain\nframe 0/7");

            ExpansionBaseline expansion = null;
            ReversePerformanceOracle performance = new ReversePerformanceOracle(TOTAL_FRAMES,
                    PERFORMANCE_WARMUP_FRAMES);
            for (long expectedSequence = 1L; expectedSequence <= TOTAL_FRAMES; ++expectedSequence) {
                int drawCount = expectedSequence == 1L ? 1
                        : expectedSequence == 4L || expectedSequence == 7L
                                ? 2 : STEADY_DRAW_COUNT;
                stage = "capture production-shaped frame " + expectedSequence;
                SemanticFramePackage world = capture.capture(expectedSequence, drawCount);
                require(world.sequence() == expectedSequence, "captured world sequence diverged from its terminal submit");
                require(world.complete() && world.world().draws().size() == drawCount,
                        "world capture did not preserve every physical indexed draw");

                stage = "publish immutable production G2 frame " + expectedSequence;
                // The production terminal callback publishes the projector's owned upload batch
                // together with the captured frame. Omitting it here leaves the original G2
                // vertex/index generations at ACCEPTED forever, so the readiness gate correctly
                // refuses the first RT read and the integration test would exercise a different
                // chain from Minecraft.
                executionPath.offer(world);

                stage = "await asynchronous production G3 frame " + expectedSequence;
                RendererApiExecutionWorker.Result result = awaitWorker(executionPath, presenter);
                if (result.state() != RendererApiExecutionWorker.State.COMPLETED) {
                    throw new IllegalStateException("production provider rejected frame: " + result.failure());
                }
                RendererApiExecutionWorker.Continuation continuation = result.continuation();
                RendererApiFrameProvider.PreparedFrame prepared = continuation.prepared();
                require(prepared.submission().sequence() == expectedSequence,
                        "provider changed the captured frame sequence");
                require(prepared.submission().output().texture().id().value()
                                == OUTPUT_BASE_ID + expectedSequence % OUTPUT_RING_SIZE,
                        "provider did not use the production three-slot output ring");

                RenderResourceTransaction resources = prepared.resources().orElse(null);
                if (expectedSequence == 1L) {
                    require(resources != null, "first production frame did not publish its owned ring resources");
                    expansion = ExpansionBaseline.capture(resources, 1);
                } else if (expectedSequence == 4L) {
                    require(resources != null, "expanded slot reuse produced no replacement transaction");
                    require(expansion != null, "replacement frame has no independently captured predecessor evidence");
                    expansion.verifyReplacement(resources);
                } else if (expectedSequence == 7L) {
                    require(resources == null,
                            "reusing an expanded slot republished an already accepted geometry generation");
                }

                CommandExecutionEvidence produced = continuation.trace();
                FrameCompositionRequest compositionRequest = continuation.compositionRequest();
                FrameCompositionEvidence composed = result.composition();
                require(produced.outcome().outputProduced(),
                        "worker returned a frame without OUTPUT_PRODUCED evidence");
                require(produced.outputResource().orElseThrow().equals(prepared.submission().output().texture().id()),
                        "GPU output evidence names a different resource than the prepared frame");
                require(compositionRequest.layers().getFirst().source().commandSequence()
                                == produced.transactionSequence(),
                        "composition did not use the API-assigned output mutation sequence");
                require(composed.frameSequence() == expectedSequence,
                        "composition evidence names a different captured frame");

                stage = "present production frame " + expectedSequence;
                presenter.setOverlayText("Production G2->G3 chain\nframe " + expectedSequence + "/"
                        + TOTAL_FRAMES);
                VulkanFramePresenter.PresentationResult presented = awaitPresentation(presenter);
                require(presented.outcome() == VulkanFramePresenter.Outcome.PRESENTED,
                        "managed window did not present the RT frame: " + presented);
                require(presented.frameSequence() == expectedSequence,
                        "managed window presented a different frame sequence");
                performance.observe(expectedSequence, presented, produced, composed, renderer.diagnostics());
                executionPath.acknowledge(result);
            }

            performance.verify();

            System.out.println("RendererApiG2ToG3HardwareIntegration passed: device="
                    + capability.preferredDevice().name()
                    + "; productionFrames=" + TOTAL_FRAMES + "; indexedDraws="
                    + STEADY_DRAW_COUNT + "/" + EXPANDED_DRAW_COUNT + "; outputRing=3; "
                    + "forcedExpansion=true; reusedExpandedSlot=true; presented=" + TOTAL_FRAMES
                    + "; reversePerformance=" + performance.summary());
        } catch (Throwable failure) {
            primaryFailure = failure;
            System.err.println("RendererApiG2ToG3HardwareIntegration failed during " + stage + ": " + failure);
            throw failure;
        } finally {
            // Keep the renderer alive until its projector/provider have released logical state;
            // always retire the native window and swapchain first.
            Throwable cleanupFailure = null;
            cleanupFailure = close("presenter", presenter, cleanupFailure);
            cleanupFailure = close("renderer execution path", executionPath, cleanupFailure);
            if (runtimePlan != null) {
                cleanupFailure = close("frame provider", runtimePlan.frames(), cleanupFailure);
                cleanupFailure = close("frame consumer", runtimePlan.consumer(), cleanupFailure);
            }
            cleanupFailure = close("capture coordinator", coordinator, cleanupFailure);
            cleanupFailure = close("renderer session", session, cleanupFailure);
            cleanupFailure = close("renderer", renderer, cleanupFailure);
            if (cleanupFailure != null) {
                if (primaryFailure != null) primaryFailure.addSuppressed(cleanupFailure);
                else if (cleanupFailure instanceof Exception exception) throw exception;
                else throw (Error) cleanupFailure;
            }
        }
    }

    /** Emits the same synchronous semantic stream consumed by the production Minecraft path. */
    private static final class ProductionCaptureFixture {
        private final RendererApiSession session;
        private final RtCaptureCoordinator coordinator;
        private final SynchronousSemanticStream stream;
        private final SemanticFramePackage.Builder packageBuilder;
        private final PipelineState pipeline;
        private boolean resourcesRegistered;

        private ProductionCaptureFixture(RendererApiSession session, RtCaptureCoordinator coordinator,
                OwnedSemanticAssets assets) {
            this.session = session;
            this.coordinator = coordinator;
            coordinator.attachAssets(assets);
            packageBuilder = new SemanticFramePackage.Builder();
            coordinator.attachPackageBuilder(packageBuilder);
            stream = new SynchronousSemanticStream(assets, new SemanticStateCatalog(8),
                    new SemanticCommandFanout(new SemanticCommandFanout(session.projector(), packageBuilder), coordinator), 8);
            pipeline = capturedPipeline();
        }

        private SemanticFramePackage capture(long submitIndex, int drawCount) {
            if (drawCount < 1 || drawCount > EXPANDED_DRAW_COUNT) {
                throw new IllegalArgumentException("fixture draw count is out of range");
            }
            session.projector().beginFrame();
            if (!resourcesRegistered) registerResources();

            coordinator.beginWorldFrame(capturedView());
            stream.beginRenderPass(capturedPass());
            stream.bindPipeline(pipeline);
            for (int draw = 0; draw < drawCount; ++draw) {
                if ((draw & 1) == 0) {
                    emitIndexedDraw(new SemanticResourceId(LEFT_VERTEX_ID), new SemanticResourceId(LEFT_INDEX_ID));
                } else {
                    emitIndexedDraw(new SemanticResourceId(RIGHT_VERTEX_ID), new SemanticResourceId(RIGHT_INDEX_ID));
                }
            }
            stream.endRenderPass();
            coordinator.endWorldFrame(WIDTH, HEIGHT);

            // LevelRenderer closes the world interval before GlCommandEncoder's terminal submit.
            stream.submit(submitIndex);
            session.projector().projectionFrameSnapshot().requireComplete();
            SemanticFramePackage result = coordinator.pollLatestSemanticFramePackage().orElseThrow();
            require(result.world().resources().containsKey(new SemanticResourceId(TRANSFORM_ID)),
                    "captured frame omitted the dynamic transform resource");
            return result;
        }

        private void emitIndexedDraw(SemanticResourceId vertex, SemanticResourceId index) {
            stream.bindVertexBuffer(0, vertex, 0L, 36L);
            stream.bindIndexBuffer(index, SemanticDrawState.IndexEncoding.UINT16);
            // executeDrawMultiple uploads this binding immediately before each physical draw;
            // the stream clears it at callback return, so the second draw must bind it again.
            stream.bindDynamicUniform("ChunkSection", new SemanticResourceId(TRANSFORM_ID), 0L, 96L);
            stream.draw(0, 0, 3, 1, 0, true, SemanticDrawState.IndexEncoding.UINT16);
        }

        private void registerResources() {
            registerBuffer(LEFT_VERTEX_ID, 32L, triangle(-0.90f, -0.05f));
            registerBuffer(LEFT_INDEX_ID, 64L, triangleIndices());
            registerBuffer(RIGHT_VERTEX_ID, 32L, triangle(0.05f, 0.90f));
            registerBuffer(RIGHT_INDEX_ID, 64L, triangleIndices());
            registerBuffer(TRANSFORM_ID, 128L, chunkTransform());

            SemanticResourceId color = new SemanticResourceId(COLOR_TEXTURE_ID);
            stream.registerResource(color, new SemanticResourceDescriptor.Texture(8L,
                    SemanticFormat.RGBA8_UNORM, WIDTH, HEIGHT, 1, 1, false,
                    SemanticTextureDimension.TEXTURE_2D, 1, 1));
            stream.registerResource(new SemanticResourceId(COLOR_VIEW_ID),
                    new SemanticResourceDescriptor.TextureView(color, 0, 1, 0, 1,
                            SemanticTextureViewDimension.TEXTURE_2D, SemanticTextureAspect.COLOR));
            resourcesRegistered = true;
        }

        private void registerBuffer(long idValue, long usage, ByteBuffer data) {
            SemanticResourceId id = new SemanticResourceId(idValue);
            ByteBuffer bytes = data.slice();
            stream.registerResource(id, new SemanticResourceDescriptor.Buffer(usage, bytes.remaining()));
            try (BorrowedByteWindow borrowed = BorrowedByteWindow.open(bytes)) {
                stream.promote(new SemanticContentSlice(id, 0, 0L, bytes.remaining()), borrowed);
            }
        }
    }

    /**
     * Independent, evidence-only acceptance oracle. It intentionally has no access to the
     * provider, assembler, cache signatures, or scene planners. A frame is considered healthy only
     * when the outside world observed a presented frame, a produced RT output, completed
     * composition, bounded residency, and a reasonable wall-clock interval.
     */
    private static final class ReversePerformanceOracle {
        private final int totalFrames;
        private final int warmupFrames;
        private final ArrayList<Long> presentationIntervalsNanos = new ArrayList<>();
        private long previousPresentationNanos = -1L;
        private long lastSequence;
        private long maxResidentInstances;
        private long maxResidentMeshes;
        private long maxGpuTotalNanos;
        private long failedGpuSamples;
        private int observations;
        private long firstPresentationNanos = -1L;
        private long lastPresentationNanos = -1L;

        private ReversePerformanceOracle(int totalFrames, int warmupFrames) {
            this.totalFrames = totalFrames;
            this.warmupFrames = warmupFrames;
        }

        private void observe(long expectedSequence, VulkanFramePresenter.PresentationResult presented,
                CommandExecutionEvidence produced, FrameCompositionEvidence composed,
                RendererDiagnostics diagnostics) {
            require(presented.outcome() == VulkanFramePresenter.Outcome.PRESENTED,
                    "reverse oracle observed a non-presented frame");
            require(produced.outcome().outputProduced(),
                    "reverse oracle observed a frame without OUTPUT_PRODUCED evidence");
            require(composed.outcome() != FrameCompositionEvidence.Outcome.REJECTED,
                    "reverse oracle observed rejected composition: " + composed.detail());
            require(presented.frameSequence() == expectedSequence,
                    "presentation evidence does not identify the expected RT frame");
            require(presented.frameSequence() == composed.frameSequence(),
                    "presentation evidence does not identify the composed frame");
            require(presented.frameSequence() > lastSequence,
                    "presented frame sequence did not advance monotonically");
            lastSequence = presented.frameSequence();

            long now = System.nanoTime();
            if (firstPresentationNanos < 0L) firstPresentationNanos = now;
            if (previousPresentationNanos >= 0L && observations >= warmupFrames) {
                presentationIntervalsNanos.add(Math.subtractExact(now, previousPresentationNanos));
            }
            previousPresentationNanos = now;
            lastPresentationNanos = now;
            observations++;

            maxResidentInstances = Math.max(maxResidentInstances, diagnostics.residentInstances());
            maxResidentMeshes = Math.max(maxResidentMeshes, diagnostics.residentMeshes());
            RendererDiagnostics.FrameGpuTiming timing = diagnostics.frameGpuTiming();
            if (timing.enabled()) {
                maxGpuTotalNanos = Math.max(maxGpuTotalNanos, timing.maxTotalNanos());
                failedGpuSamples = Math.max(failedGpuSamples, timing.failedSamples());
            }
        }

        private void verify() {
            require(observations == totalFrames,
                    "reverse oracle observed " + observations + " of " + totalFrames + " frames");
            require(!presentationIntervalsNanos.isEmpty(), "reverse oracle has no steady-state frame intervals");
            require(firstPresentationNanos >= 0L && lastPresentationNanos - firstPresentationNanos >= MIN_OBSERVATION_NANOS,
                    "reverse oracle observation was shorter than 5s: "
                            + ((lastPresentationNanos - firstPresentationNanos) / 1_000_000.0) + "ms");
            ArrayList<Long> sorted = new ArrayList<>(presentationIntervalsNanos);
            sorted.sort(Long::compareTo);
            long median = sorted.get(sorted.size() / 2);
            long maximum = sorted.getLast();
            // This is a diagnostic gate, not a claim about Minecraft's final frame budget. It
            // rejects a frozen/deferred window while leaving ordinary GPU variance observable.
            require(median <= Duration.ofSeconds(2).toNanos(),
                    "reverse oracle median presented interval exceeded 2s: " + median + "ns");
            require(maximum <= MAX_PRESENTATION_INTERVAL_NANOS,
                    "reverse oracle presented interval exceeded 750ms: " + maximum + "ns");
            require(maxResidentInstances <= 8,
                    "reverse oracle detected unbounded resident instances: " + maxResidentInstances);
            require(maxResidentMeshes <= 8,
                    "reverse oracle detected unbounded resident meshes: " + maxResidentMeshes);
            require(failedGpuSamples == 0,
                    "reverse oracle detected failed GPU timing samples: " + failedGpuSamples);
        }

        private String summary() {
            if (presentationIntervalsNanos.isEmpty()) return "no-steady-state-samples";
            ArrayList<Long> sorted = new ArrayList<>(presentationIntervalsNanos);
            sorted.sort(Long::compareTo);
            return "medianIntervalMs=" + (sorted.get(sorted.size() / 2) / 1_000_000.0)
                    + ";maxIntervalMs=" + (sorted.getLast() / 1_000_000.0)
                    + ";maxResidentInstances=" + maxResidentInstances
                    + ";maxResidentMeshes=" + maxResidentMeshes
                    + ";maxGpuTotalMs=" + (maxGpuTotalNanos / 1_000_000.0);
        }
    }

    /** Independently retained evidence from the first slot allocation. */
    private record ExpansionBaseline(BufferResource metadata, BufferResource vertices, BufferResource indices) {
        private static ExpansionBaseline capture(RenderResourceTransaction transaction, int slot) {
            require(transaction.retiredGenerations().isEmpty(),
                    "first use of a production ring slot unexpectedly retired a predecessor");
            return new ExpansionBaseline(
                    requireBuffer(transaction, METADATA_BASE_ID + slot),
                    requireBuffer(transaction, VERTEX_ARENA_BASE_ID + slot),
                    requireBuffer(transaction, INDEX_ARENA_BASE_ID + slot));
        }

        private void verifyReplacement(RenderResourceTransaction transaction) {
            BufferResource nextMetadata = requireBuffer(transaction, metadata.id().value());
            BufferResource nextVertices = requireBuffer(transaction, vertices.id().value());
            BufferResource nextIndices = requireBuffer(transaction, indices.id().value());

            requireSuccessor(metadata, nextMetadata, "geometry metadata");
            requireSuccessor(vertices, nextVertices, "vertex arena");
            requireSuccessor(indices, nextIndices, "index arena");
            require(transaction.retiredGenerations().contains(ResourceGenerationKey.of(metadata)),
                    "replacement transaction omitted the predecessor metadata generation");
            require(transaction.retiredGenerations().contains(ResourceGenerationKey.of(vertices)),
                    "replacement transaction omitted the predecessor vertex-arena generation");
            require(transaction.retiredGenerations().contains(ResourceGenerationKey.of(indices)),
                    "replacement transaction omitted the predecessor index-arena generation");

            Set<ResourceGenerationKey> intersection = new HashSet<>(transaction.upsertGenerationKeys());
            intersection.retainAll(transaction.retiredGenerations());
            require(intersection.isEmpty(),
                    "replacement transaction upserted and retired the same generation: " + intersection);
        }

        private static void requireSuccessor(BufferResource previous, BufferResource replacement, String label) {
            require(previous.id().equals(replacement.id()), label + " replacement changed its stable identity");
            require(replacement.version().value() == Math.addExact(previous.version().value(), 1L),
                    label + " replacement did not advance exactly one generation");
            require(replacement.byteSize() > previous.byteSize(), label + " replacement did not expand capacity");
        }
    }

    private static PipelineState capturedPipeline() {
        PipelineState.ShaderProgram shaders = new PipelineState.ShaderProgram(
                "integration/captured_vertex", "integration/captured_fragment", "main", "main",
                Optional.of("#version 150\nin vec3 Position;\n"
                        + "layout(std140) uniform ChunkSection { mat4 Transform; vec4 Reserved; ivec4 Translation; };\n"
                        + "void main(){ gl_Position=Transform*vec4(Position,1.0); }"),
                Optional.of("#version 150\nout vec4 fragColor;\n"
                        + "void main(){ fragColor=vec4(1.0); }"),
                Map.of(), Set.of(),
                List.of(new PipelineState.BindGroup(
                        List.of(),
                        List.of(new PipelineState.UniformBinding(
                                "ChunkSection", PipelineState.UniformKind.UNIFORM_BUFFER, Optional.empty())))),
                Optional.empty());
        VertexLayout positions = new VertexLayout(12, 0,
                List.of(new VertexLayout.Attribute("Position", 0, 0, SemanticFormat.RGB32_FLOAT)));
        return new PipelineState("integration/cfr-indexed", shaders,
                List.of(new PipelineState.VertexBinding(0, positions)), PipelineState.PrimitiveTopology.TRIANGLES,
                new PipelineState.RasterState(PipelineState.PolygonMode.FILL, false,
                        PipelineState.FrontFace.COUNTER_CLOCKWISE, Optional.empty(),
                        new PipelineState.MultisampleState(1, false, false)),
                List.of(new PipelineState.ColorTarget(Optional.of(SemanticFormat.RGBA8_UNORM), 0xf,
                        Optional.empty())), Optional.empty());
    }

    private static RenderPassState capturedPass() {
        return new RenderPassState("integration/world-pass",
                List.of(new RenderPassState.ColorAttachment(Optional.of(new SemanticResourceId(COLOR_VIEW_ID)),
                        Optional.of(RenderPassState.AttachmentLifecycle.singleSampledStored(true)),
                        0.0f, 0.0f, 0.0f, 1.0f)), Optional.empty(),
                new RenderPassState.RenderArea(0, 0, WIDTH, HEIGHT),
                new RenderPassState.Viewport(0, 0, WIDTH, HEIGHT, 0.0, 1.0));
    }

    private static SemanticViewState capturedView() {
        float[] identity = identityMatrix();
        return new SemanticViewState(0.0, 0.0, 0.0, 0.0f, 0.0f, 70.0f, 1024.0f,
                "AIR", false, identity, SemanticViewState.MatrixLayout.COLUMN_MAJOR,
                identity, identity, identityMatrix(),
                SemanticViewState.DepthConvention.NEGATIVE_ONE_TO_ONE,
                SemanticViewState.FramebufferOrigin.LOWER_LEFT,
                new SemanticViewState.Viewport(0, 0, WIDTH, HEIGHT, 0.0, 1.0),
                new top.ceroxe.mcvulkanrt.semantic.SemanticEnvironmentState("NONE", 0f, 0f, 0f, 1f,
                        0f, 1f, 0f, 1f, 1f, 1f));
    }

    private static ByteBuffer triangle(float minimumX, float maximumX) {
        float center = (minimumX + maximumX) * 0.5f;
        return ByteBuffer.allocateDirect(36).order(ByteOrder.LITTLE_ENDIAN)
                .putFloat(minimumX).putFloat(-0.70f).putFloat(-2.0f)
                .putFloat(maximumX).putFloat(-0.70f).putFloat(-2.0f)
                .putFloat(center).putFloat(0.70f).putFloat(-2.0f)
                .flip();
    }

    private static ByteBuffer triangleIndices() {
        return ByteBuffer.allocateDirect(6).order(ByteOrder.LITTLE_ENDIAN)
                .putShort((short) 0).putShort((short) 1).putShort((short) 2).flip();
    }

    private static ByteBuffer chunkTransform() {
        ByteBuffer value = ByteBuffer.allocateDirect(96).order(ByteOrder.LITTLE_ENDIAN);
        for (float component : identityMatrix()) value.putFloat(component);
        while (value.position() < 80) value.put((byte) 0);
        value.putInt(0).putInt(0).putInt(0).putInt(0);
        return value.flip();
    }

    private static float[] identityMatrix() {
        return new float[]{1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1};
    }

    private static BufferResource requireBuffer(RenderResourceTransaction transaction, long id) {
        return transaction.buffers().stream().filter(buffer -> buffer.id().value() == id).findFirst()
                .orElseThrow(() -> new IllegalStateException("resource transaction omitted buffer id " + id));
    }

    private static void awaitReadable(RendererApiSession session, RendererApiRtSubmission submission,
            VulkanFramePresenter presenter) throws Exception {
        long deadline = System.nanoTime() + TIMEOUT_NANOS;
        Optional<String> unreadable;
        do {
            pump(presenter);
            unreadable = session.firstUnreadableGeneration(submission);
            if (unreadable.isEmpty()) return;
            Thread.sleep(1L);
        } while (System.nanoTime() < deadline);
        throw new IllegalStateException("RT inputs did not become GPU-readable: " + unreadable.orElse("unknown"));
    }

    /** External-window oracle for the same bounded worker used by the client runtime. */
    private static RendererApiExecutionWorker.Result awaitWorker(RendererApiExecutionPath path,
            VulkanFramePresenter presenter) throws Exception {
        long deadline = System.nanoTime() + TIMEOUT_NANOS;
        do {
            pump(presenter);
            RendererApiExecutionWorker.Result result = path.completed();
            if (result != null) return result;
            Thread.sleep(1L);
        } while (System.nanoTime() < deadline);
        throw new IllegalStateException("G3 worker did not complete within the integration timeout");
    }

    private static CommandExecutionEvidence awaitOutput(Renderer renderer, long sequence,
            VulkanFramePresenter presenter) throws Exception {
        long deadline = System.nanoTime() + TIMEOUT_NANOS;
        CommandExecutionEvidence evidence;
        do {
            pump(presenter);
            evidence = renderer.commandExecutionEvidence(sequence).orElseThrow();
            if (evidence.outcome().outputProduced()) return evidence;
            if (!evidence.outcome().accepted()) {
                throw new IllegalStateException("RT command failed: " + evidence.detail());
            }
            Thread.sleep(1L);
        } while (System.nanoTime() < deadline);
        throw new IllegalStateException("RT command did not produce output: " + evidence.detail());
    }

    private static FrameCompositionEvidence awaitComposition(RendererApiSession session, long sequence,
            VulkanFramePresenter presenter) throws Exception {
        long deadline = System.nanoTime() + TIMEOUT_NANOS;
        FrameCompositionEvidence evidence;
        do {
            pump(presenter);
            evidence = session.compositionEvidence(sequence);
            if (evidence.outcome() == FrameCompositionEvidence.Outcome.GPU_COMPLETED
                    || evidence.outcome() == FrameCompositionEvidence.Outcome.CONSUMER_ACCEPTED
                    || evidence.outcome() == FrameCompositionEvidence.Outcome.VISIBLE) return evidence;
            if (evidence.outcome() == FrameCompositionEvidence.Outcome.REJECTED) {
                throw new IllegalStateException("composition failed: " + evidence.detail());
            }
            Thread.sleep(1L);
        } while (System.nanoTime() < deadline);
        throw new IllegalStateException("composition did not complete: " + evidence.detail());
    }

    private static VulkanFramePresenter.PresentationResult awaitPresentation(VulkanFramePresenter presenter)
            throws Exception {
        long deadline = System.nanoTime() + TIMEOUT_NANOS;
        do {
            pump(presenter);
            Optional<VulkanFramePresenter.PresentationResult> result = presenter.presentLatestFrame();
            if (result.isPresent()) return result.orElseThrow();
            Thread.sleep(1L);
        } while (System.nanoTime() < deadline);
        throw new IllegalStateException("managed presenter did not consume a composed frame");
    }

    private static void pump(VulkanFramePresenter presenter) {
        presenter.pollEvents();
        if (presenter.windowState().closeRequested()) {
            throw new IllegalStateException("integration window was closed before verification completed");
        }
    }

    private static Throwable close(String owner, Object value, Throwable accumulated) {
        if (!(value instanceof AutoCloseable closeable)) return accumulated;
        try {
            closeable.close();
        } catch (Throwable failure) {
            IllegalStateException wrapped = new IllegalStateException("failed to close " + owner, failure);
            if (accumulated == null) return wrapped;
            accumulated.addSuppressed(wrapped);
        }
        return accumulated;
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalStateException(message);
    }
}
