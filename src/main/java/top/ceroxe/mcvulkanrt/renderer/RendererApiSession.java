package top.ceroxe.mcvulkanrt.renderer;

import java.util.Objects;
import java.util.Optional;
import java.util.List;
import top.ceroxe.mcvulkanrt.semantic.OwnedSemanticAssets;
import top.ceroxe.mcvulkanrt.semantic.SemanticFramePackage;
import top.ceroxe.mcvulkanrt.bridge.SemanticSubmissionAdapter;
import top.ceroxe.rt.renderer.api.CommandExecutionEvidence;
import top.ceroxe.rt.renderer.api.DenoisingOptions;
import top.ceroxe.rt.renderer.api.FrameGenerationOptions;
import top.ceroxe.rt.renderer.api.FrameCompositionEvidence;
import top.ceroxe.rt.renderer.api.FrameCompositionProvider;
import top.ceroxe.rt.renderer.api.FrameCompositionRequest;
import top.ceroxe.rt.renderer.api.FrameReconstructionOptions;
import top.ceroxe.rt.renderer.api.LowLatencyOptions;
import top.ceroxe.rt.renderer.api.Renderer;
import top.ceroxe.rt.renderer.api.RendererDiagnostics;
import top.ceroxe.rt.renderer.api.RendererConfig;
import top.ceroxe.rt.renderer.api.RendererPreset;
import top.ceroxe.rt.renderer.api.RayTracingOptimizationOptions;
import top.ceroxe.rt.renderer.api.RendererBootstrap;
import top.ceroxe.rt.renderer.api.RenderResourceTransaction;
import top.ceroxe.rt.renderer.api.ResourceTransactionEvidence;
import top.ceroxe.rt.renderer.api.ResourceResidencyEvidence;

/**
 * Owns the one RendererAPI runtime and its synchronous semantic projector.
 *
 * <p>Opening is explicit so host startup cannot accidentally initialize a provider during a
 * unit test or a baseline run. Capability admission happens immediately after bootstrap and the
 * renderer is closed again if the provider cannot execute the generic command subset.</p>
 */
public final class RendererApiSession implements AutoCloseable {
    private final Renderer renderer;
    private final RendererCommandProjector projector;
    private final RendererApiSubmissionClock submissionClock;
    private boolean closed;

    private RendererApiSession(Renderer renderer, RendererCommandProjector projector,
            RendererApiSubmissionClock submissionClock) {
        this.renderer = renderer;
        this.projector = projector;
        this.submissionClock = submissionClock;
    }

    /**
     * Opens a caller-selected API preset. The preset is deliberately explicit because the
     * managed Vulkan presenter owns a separate swapchain and is not Minecraft presentation.
     */
    public static RendererApiSession open(RendererPreset preset, OwnedSemanticAssets assets, int maximumResources,
            RendererApiShaderProvider shaderProvider) {
        return attach(RendererBootstrap.open(Objects.requireNonNull(preset, "preset")), assets, maximumResources,
                shaderProvider, false);
    }

    /** Opens a session that projects resource/lifetime facts without mirroring vanilla draws. */
    public static RendererApiSession openResourceOnly(RendererPreset preset, OwnedSemanticAssets assets,
            int maximumResources) {
        Objects.requireNonNull(preset, "preset");
        // The renderer path submits the captured generic command lane directly. Optional vendor feature lanes
        // (denoising, reconstruction, frame generation and low latency) have no corresponding
        // retained-frame submission in this path; enabling them would make their completion
        // ledger observe a generic command sequence that was never committed to that lane.
        // Disable those independent policies explicitly while keeping hardware RT, composition,
        // external-memory export and the provider-owned frame ring enabled.
        RendererConfig configuration = preset.configuration().copyBuilder()
                .frameReconstruction(FrameReconstructionOptions.disabled())
                .frameGeneration(FrameGenerationOptions.disabled())
                .denoising(DenoisingOptions.disabled())
                .rayTracingOptimizations(RayTracingOptimizationOptions.disabled())
                .lowLatency(LowLatencyOptions.disabled())
                .cpuFrameReadbackEnabled(false)
                .build();
        // The resource-only construction mode is a host-side policy, not a RendererAPI
        // provider id.  The API's executable Vulkan provider is named "vulkan-rt"; using a
        // project-local name here makes the real Minecraft path fail before capability
        // admission, even though the same configuration succeeds in the hardware integration.
        return attach(RendererBootstrap.open("vulkan-rt", configuration), assets,
                maximumResources, null, true);
    }

    /**
     * Attaches to a caller-created renderer after generic command capabilities are verified.
     * This is the only construction path for a future OpenGL/Vulkan frame consumer integration.
     */
    public static RendererApiSession attach(Renderer renderer, OwnedSemanticAssets assets, int maximumResources,
            RendererApiShaderProvider shaderProvider) {
        return attach(renderer, assets, maximumResources, shaderProvider, false);
    }

    /** Attaches a resource-only projector for providers that assemble the RT command stream. */
    public static RendererApiSession attachResourceOnly(Renderer renderer, OwnedSemanticAssets assets,
            int maximumResources) {
        return attach(renderer, assets, maximumResources, null, true);
    }

    private static RendererApiSession attach(Renderer renderer, OwnedSemanticAssets assets,
            int maximumResources, RendererApiShaderProvider shaderProvider, boolean resourceOnly) {
        Objects.requireNonNull(renderer, "renderer");
        Objects.requireNonNull(assets, "assets");
        if (!resourceOnly) Objects.requireNonNull(shaderProvider, "shaderProvider");
        try {
            if (resourceOnly) {
                RendererApiCapabilityGate.requireResourceProjection(renderer.renderingSemanticCapabilities());
            } else {
                RendererApiCapabilityGate.requireExecutable(renderer.renderingSemanticCapabilities());
            }
            RendererApiShaderProvider effectiveShaders = shaderProvider != null
                    ? shaderProvider : ignored -> Optional.empty();
            RendererApiSubmissionClock submissionClock = new RendererApiSubmissionClock();
            return new RendererApiSession(renderer,
                    new RendererCommandProjector(renderer, assets, maximumResources, effectiveShaders,
                            new RtProjectionLedger(), resourceOnly, submissionClock), submissionClock);
        } catch (RuntimeException failure) {
            renderer.close();
            throw failure;
        }
    }

    public RendererCommandProjector projector() {
        if (closed) throw new IllegalStateException("RendererAPI session is closed");
        return projector;
    }

    public RendererDiagnostics diagnostics() {
        if (closed) throw new IllegalStateException("RendererAPI session is closed");
        return renderer.diagnostics();
    }

    public Renderer renderer() {
        if (closed) throw new IllegalStateException("RendererAPI session is closed");
        return renderer;
    }

    /** Returns true only when the provider has all RT and visible-consumer capabilities. */
    public boolean rtTakeoverCapable() {
        if (closed) return false;
        return RendererApiCapabilityGate.assessRtTakeover(renderer.renderingSemanticCapabilities()).executable();
    }

    /**
     * Submits one explicit BLAS/TLAS/pipeline/SBT/trace transaction. No managed presenter is
     * implied: visible takeover still requires an accepted external-frame consumer contract.
     */
    public CommandExecutionEvidence submitRayTracing(RendererApiRtSubmission submission) {
        if (closed) throw new IllegalStateException("RendererAPI session is closed");
        Objects.requireNonNull(submission, "submission");
        RendererApiCapabilityGate.requireRayTracingExecution(renderer.renderingSemanticCapabilities());
        return submissionClock.submitCommands(renderer, submission.commands());
    }

    /**
     * Takes the projector's already sealed backend batch at the backend boundary.  The execution
     * worker receives only the immutable boundary value and never reaches into projector state.
     */
    RendererApiExecutionBatch pendingExecutionBatch(SemanticFramePackage frame) {
        Objects.requireNonNull(frame, "frame");
        projector.project(frame);
        return projector.pendingCommandBatch();
    }

    /** Submits an owned generic projection batch on the serialized execution lane. */
    CommandExecutionEvidence submitProjectedCommands(RendererApiExecutionBatch batch) {
        if (closed) throw new IllegalStateException("RendererAPI session is closed");
        Objects.requireNonNull(batch, "batch");
        return submissionClock.submitCommands(renderer,
                new top.ceroxe.rt.renderer.api.RenderCommandTransaction(batch.submitIndex(), batch.commands()));
    }

    /** Submits one projected resource command so dependency failures cannot poison a whole aggregate. */
    CommandExecutionEvidence submitProjectedCommand(top.ceroxe.rt.renderer.api.RenderCommand command) {
        if (closed) throw new IllegalStateException("RendererAPI session is closed");
        Objects.requireNonNull(command, "command");
        return submissionClock.submitCommands(renderer,
                new top.ceroxe.rt.renderer.api.RenderCommandTransaction(0L, List.of(command)));
    }

    /** Submits provider-owned RT output/resources before their first command use. */
    public ResourceTransactionEvidence submitProviderResources(RenderResourceTransaction transaction) {
        if (closed) throw new IllegalStateException("RendererAPI session is closed");
        Objects.requireNonNull(transaction, "transaction");
        RendererApiCapabilityGate.requireResourceProjection(renderer.renderingSemanticCapabilities());
        return submissionClock.submitResources(renderer, transaction);
    }

    /**
     * Checks only the generations that the prepared RT transaction will read. A resource
     * publication is not content readiness; the API's authoritative residency evidence is the
     * sole admission source. The caller must retry the captured frame after the GPU fence advances.
     */
    public Optional<String> firstUnreadableGeneration(RendererApiRtSubmission submission) {
        if (closed) throw new IllegalStateException("RendererAPI session is closed");
        Objects.requireNonNull(submission, "submission");
        for (top.ceroxe.rt.renderer.api.ResourceGenerationKey generation
                : submission.requiredReadableGenerations()) {
            Optional<ResourceResidencyEvidence> evidence = renderer.resourceResidencyEvidence(generation);
            if (evidence.isEmpty()) return Optional.of("resource residency evidence is missing: " + generation);
            ResourceResidencyEvidence current = evidence.orElseThrow();
            if (current.outcome() != ResourceResidencyEvidence.Outcome.GPU_READY) {
                return Optional.of("resource generation is not GPU-ready for RT read: " + generation
                        + " outcome=" + current.outcome());
            }
        }
        return Optional.empty();
    }

    /**
     * Executes the 3.1.4 provider-owned composition path. The provider chooses the writable
     * frame slot; this host never aliases a generic resource id to an external image.
     */
    public FrameCompositionEvidence composeFrame(FrameCompositionRequest request) {
        if (closed) throw new IllegalStateException("RendererAPI session is closed");
        Objects.requireNonNull(request, "request");
        if (!renderer.renderingSemanticCapabilities().feature(
                top.ceroxe.rt.renderer.api.RenderingSemanticCapabilities.Feature.FRAME_COMPOSITION).executable()) {
            throw new IllegalStateException("renderer lacks executable frame-composition capability");
        }
        FrameCompositionProvider composer = renderer.extension(FrameCompositionProvider.class).orElseThrow(
                () -> new IllegalStateException("renderer exposes no frame-composition provider extension"));
        return Objects.requireNonNull(composer.compose(request), "composition evidence");
    }

    /** Returns the provider's authoritative state for a previously submitted composition. */
    public FrameCompositionEvidence compositionEvidence(long frameSequence) {
        if (closed) throw new IllegalStateException("RendererAPI session is closed");
        if (frameSequence < 0L) throw new IllegalArgumentException("frame sequence must not be negative");
        FrameCompositionProvider composer = renderer.extension(FrameCompositionProvider.class).orElseThrow(
                () -> new IllegalStateException("renderer exposes no frame-composition provider extension"));
        return composer.compositionEvidence(frameSequence).orElseThrow(
                () -> new IllegalStateException("composition evidence is unavailable: " + frameSequence));
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        projector.close();
    }
}
