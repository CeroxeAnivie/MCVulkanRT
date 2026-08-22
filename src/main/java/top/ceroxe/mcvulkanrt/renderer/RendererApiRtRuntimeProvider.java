package top.ceroxe.mcvulkanrt.renderer;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;
import top.ceroxe.mcvulkanrt.semantic.SemanticFramePackage;
import top.ceroxe.rt.renderer.api.CommandExecutionEvidence;
import top.ceroxe.rt.renderer.api.Renderer;
import top.ceroxe.rt.renderer.api.RendererPreset;
import top.ceroxe.rt.renderer.api.ResourceTransactionEvidence;

/**
 * Reusable runtime-provider implementation for an explicitly supplied RT shader pack.
 *
 * <p>The frame assembler is created lazily after the renderer session has created its resource
 * table.  This avoids a second resource table and keeps provider construction free of any
 * render-thread or Minecraft object.  A host-specific service provider can instantiate this
 * class with its pack and resolvers from its own configuration.</p>
 */
public final class RendererApiRtRuntimeProvider implements RendererApiRuntimeProvider {
    private final RendererPreset preset;
    private final RendererApiRtShaderProvider shaders;
    private final RendererApiRtFrameAssembler.DrawInputResolver drawInputs;
    private final RendererApiRtFrameAssembler.FrameInputResolver frameInputs;
    private final RendererApiRtFrameAssembler.GeometryResolver geometryResolver;
    private final RendererApiFrameConsumer consumer;
    private final int maximumResources;
    private final int maximumBlasEntries;
    private final long tlasResourceId;
    private final RendererApiRtCompletionTracker completionTracker;

    public RendererApiRtRuntimeProvider(RendererPreset preset, RendererApiRtShaderProvider shaders,
            RendererApiRtFrameAssembler.DrawInputResolver drawInputs,
            RendererApiRtFrameAssembler.FrameInputResolver frameInputs,
            RendererApiFrameConsumer consumer, int maximumResources, int maximumBlasEntries,
            long tlasResourceId) {
        this(preset, shaders, drawInputs, frameInputs, consumer, maximumResources, maximumBlasEntries,
                tlasResourceId, null);
    }

    /** Creates a provider with an optional render-thread completion probe for bounded ring reuse. */
    public RendererApiRtRuntimeProvider(RendererPreset preset, RendererApiRtShaderProvider shaders,
            RendererApiRtFrameAssembler.DrawInputResolver drawInputs,
            RendererApiRtFrameAssembler.FrameInputResolver frameInputs,
            RendererApiFrameConsumer consumer, int maximumResources, int maximumBlasEntries,
            long tlasResourceId, RendererApiRtCompletionTracker completionTracker) {
        this(preset, shaders, drawInputs, frameInputs, RendererApiRtFrameAssembler.GeometryResolver.none(),
                consumer, maximumResources, maximumBlasEntries, tlasResourceId, completionTracker);
    }

    public RendererApiRtRuntimeProvider(RendererPreset preset, RendererApiRtShaderProvider shaders,
            RendererApiRtFrameAssembler.DrawInputResolver drawInputs,
            RendererApiRtFrameAssembler.FrameInputResolver frameInputs,
            RendererApiRtFrameAssembler.GeometryResolver geometryResolver,
            RendererApiFrameConsumer consumer, int maximumResources, int maximumBlasEntries,
            long tlasResourceId, RendererApiRtCompletionTracker completionTracker) {
        this.preset = Objects.requireNonNull(preset, "preset");
        this.shaders = Objects.requireNonNull(shaders, "shaders");
        this.drawInputs = Objects.requireNonNull(drawInputs, "drawInputs");
        this.frameInputs = Objects.requireNonNull(frameInputs, "frameInputs");
        this.geometryResolver = Objects.requireNonNull(geometryResolver, "geometryResolver");
        this.consumer = Objects.requireNonNull(consumer, "consumer");
        if (maximumResources <= 0 || maximumBlasEntries <= 0 || tlasResourceId < 0L) {
            throw new IllegalArgumentException("invalid provider resource limits");
        }
        this.maximumResources = maximumResources;
        this.maximumBlasEntries = maximumBlasEntries;
        this.tlasResourceId = tlasResourceId;
        this.completionTracker = completionTracker;
    }

    /**
     * Constructs the capture-backed provider from a validated external shader-pack manifest.
     *
     * <p>The host still supplies transform and frame-completion contracts explicitly.  This
     * prevents a convenience factory from inventing camera matrices or assuming that an accepted
     * command is already GPU-idle.</p>
     */
    public static RendererApiRtRuntimeProvider fromManifest(Path manifest, RendererPreset preset,
            RendererApiRtCapturedResolvers.TransformSpec transform,
            RendererApiRtCapturedResolvers.FrameSpec frame,
            RendererApiFrameConsumer consumer, int maximumResources, int maximumBlasEntries,
            long tlasResourceId) throws IOException {
        RendererApiRtShaderPack pack = RendererApiRtShaderPackLoader.load(manifest);
        RendererApiRtCompletionTracker completion = new RendererApiRtCompletionTracker();
        RendererApiRtCapturedResolvers.FrameSpec trackedFrame = frame.withPreviousTraceComplete(completion);
        return new RendererApiRtRuntimeProvider(preset, pack,
                RendererApiRtCapturedResolvers.drawInputs(transform),
                RendererApiRtCapturedResolvers.frameInputs(trackedFrame), consumer,
                maximumResources, maximumBlasEntries, tlasResourceId, completion);
    }

    @Override
    public RuntimePlan create() {
        return new RuntimePlan(preset,
                new LazyFrameProvider(shaders, drawInputs, frameInputs, geometryResolver,
                        maximumResources, maximumBlasEntries, tlasResourceId,
                        completionTracker),
                consumer);
    }

    public int maximumResources() {
        return maximumResources;
    }

    private static final class LazyFrameProvider implements RendererApiFrameProvider, AutoCloseable {
        private final RendererApiRtShaderProvider shaders;
        private final RendererApiRtFrameAssembler.DrawInputResolver drawInputs;
        private final RendererApiRtFrameAssembler.FrameInputResolver frameInputs;
        private final RendererApiRtFrameAssembler.GeometryResolver geometryResolver;
        private final int maximumResources;
        private final int maximumBlasEntries;
        private final long tlasResourceId;
        private final RendererApiRtCompletionTracker completionTracker;
        private final AtomicReference<RendererApiRtFrameAssembler> current = new AtomicReference<>();

        private LazyFrameProvider(RendererApiRtShaderProvider shaders,
                RendererApiRtFrameAssembler.DrawInputResolver drawInputs,
                RendererApiRtFrameAssembler.FrameInputResolver frameInputs,
                RendererApiRtFrameAssembler.GeometryResolver geometryResolver,
                int maximumResources, int maximumBlasEntries, long tlasResourceId,
                RendererApiRtCompletionTracker completionTracker) {
            this.shaders = shaders;
            this.drawInputs = drawInputs;
            this.frameInputs = frameInputs;
            this.geometryResolver = geometryResolver;
            this.maximumResources = maximumResources;
            this.maximumBlasEntries = maximumBlasEntries;
            this.tlasResourceId = tlasResourceId;
            this.completionTracker = completionTracker;
        }

        @Override
        public java.util.Optional<PreparedFrame> prepare(SemanticFramePackage packageFrame) {
            RendererApiResourceTable resources = RendererApiResourceTable.fromSemanticSnapshots(
                    packageFrame.world().resources(), this.maximumResources);
            RendererApiRtFrameAssembler assembler = current.get();
            if (assembler == null) {
                RendererApiRtFrameAssembler created = new RendererApiRtFrameAssembler(resources, shaders,
                        drawInputs, frameInputs, geometryResolver, maximumBlasEntries, tlasResourceId);
                if (!current.compareAndSet(null, created)) {
                    created.close();
                    assembler = current.get();
                } else {
                    assembler = created;
                }
            }
            return assembler.prepare(packageFrame);
        }

        @Override
        public String lastFailure() {
            RendererApiRtFrameAssembler assembler = current.get();
            return assembler == null ? null : assembler.lastFailure();
        }

        @Override
        public void close() {
            RendererApiRtFrameAssembler assembler = current.getAndSet(null);
            if (assembler != null) assembler.close();
        }

        @Override
        public void beforePrepare(Renderer renderer) {
            frameInputs.synchronizeRenderer(Objects.requireNonNull(renderer, "renderer").diagnostics());
            if (completionTracker != null) completionTracker.refresh(renderer);
        }

        @Override
        public void onResourcesAccepted(RendererApiFrameProvider.PreparedFrame frame,
                ResourceTransactionEvidence evidence) {
            RendererApiRtFrameAssembler assembler = current.get();
            if (assembler == null) throw new IllegalStateException("RT assembler disappeared before resource acceptance");
            assembler.onResourcesAccepted(frame, evidence);
        }

        @Override
        public void onTraceAccepted(RendererApiFrameProvider.PreparedFrame frame,
                CommandExecutionEvidence evidence) {
            RendererApiRtFrameAssembler assembler = current.get();
            if (assembler == null) throw new IllegalStateException("RT assembler disappeared before trace acceptance");
            if (completionTracker != null) completionTracker.observeSubmission(evidence);
            assembler.onTraceAccepted(frame, evidence);
        }

        @Override
        public void onFrameRejected(RendererApiFrameProvider.PreparedFrame frame, String reason) {
            RendererApiRtFrameAssembler assembler = current.get();
            if (assembler == null) return;
            assembler.onFrameRejected(frame, reason);
        }
    }
}
