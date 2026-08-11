package top.ceroxe.mcvulkanrt.integration.lifecycle;

import top.ceroxe.rt.renderer.api.RayTracingRenderer;
import top.ceroxe.rt.renderer.api.RayTracingRendererConfig;
import top.ceroxe.rt.renderer.api.RenderFrameRequest;
import top.ceroxe.rt.renderer.api.RendererHealth;
import top.ceroxe.rt.renderer.api.RendererDiagnostics;
import top.ceroxe.rt.renderer.api.SceneTransaction;
import top.ceroxe.rt.renderer.api.interop.vulkan.VulkanFrameInterop;

import java.util.Objects;

/**
 * Worker-confined adapter that validates every public RTRenderer handoff.
 *
 * <p>This type deliberately exposes no renderer or Vulkan handle. Its instance is
 * created, called, and closed only by the lifecycle submission thread.</p>
 */
final class RtProviderSession {
    private final RayTracingRenderer renderer;
    private final VulkanFrameInterop vulkanInterop;
    private final ProviderEvidence initialEvidence;

    private RtProviderSession(
            RayTracingRenderer renderer,
            VulkanFrameInterop vulkanInterop,
            ProviderEvidence initialEvidence
    ) {
        this.renderer = renderer;
        this.vulkanInterop = vulkanInterop;
        this.initialEvidence = initialEvidence;
    }

    static RtProviderSession open(
            RendererFactory factory,
            RayTracingRendererConfig config,
            boolean requireVulkanInterop
    ) {
        RayTracingRenderer opened = null;
        try {
            opened = factory.open(config);
            if (opened == null) {
                throw new OpenReturnedNullException();
            }
            VulkanFrameInterop interop = opened.extension(VulkanFrameInterop.class).orElse(null);
            if (requireVulkanInterop && interop == null) {
                throw new MissingVulkanInteropException();
            }
            // Capabilities are resolved before the one authoritative health sample. This avoids a
            // second observation after ownership transfer, which could otherwise leak an opened
            // renderer if it failed or publish READY from stale/inconsistent evidence.
            ProviderEvidence evidence = observe(opened);
            if (!evidence.readyAndConsistent()) {
                throw new ProviderHealthException("provider status/health is not READY after open");
            }
            return new RtProviderSession(opened, interop, evidence);
        } catch (Throwable openFailure) {
            if (opened != null) {
                verifyOpenFailureCleanup(opened, openFailure);
            }
            throw openFailure;
        }
    }

    RayTracingRenderer.SceneUpdateResult apply(SceneTransaction transaction) {
        RayTracingRenderer.SceneUpdateResult result = renderer.apply(transaction);
        if (result == null) {
            throw new ProviderContractException("renderer returned null scene update evidence");
        }
        if (result.acceptedSceneRevision() != transaction.revision()) {
            throw new ProviderContractException(
                    "accepted scene revision does not match submitted transaction"
            );
        }
        return result;
    }

    RayTracingRenderer.FrameSubmissionAttempt trySubmit(RenderFrameRequest request) {
        RayTracingRenderer.FrameSubmissionAttempt attempt = renderer.trySubmit(request);
        if (attempt == null) {
            throw new ProviderContractException("renderer returned null frame admission evidence");
        }
        if (attempt instanceof RayTracingRenderer.FrameSubmitted submitted) {
            RayTracingRenderer.FrameSubmissionResult result = submitted.submission();
            if (result.frameSequence() != request.sequence()
                    || result.scheduledSceneRevision() < request.minimumSceneRevision()) {
                throw new ProviderContractException(
                        "scheduled frame evidence does not satisfy the request"
                );
            }
        }
        return attempt;
    }

    VulkanFrameInterop.FramePollResult pollLatestFrame() {
        if (vulkanInterop == null) throw new MissingVulkanInteropException();
        VulkanFrameInterop.FramePollResult result = vulkanInterop.pollLatestFrame();
        if (result == null) {
            throw new ProviderContractException("renderer returned null Vulkan frame poll evidence");
        }
        return result;
    }

    ProviderEvidence observe() {
        return observe(renderer);
    }

    /** Reads the immutable public diagnostics object on the Provider owner thread only. */
    RendererDiagnostics diagnostics() {
        return Objects.requireNonNull(renderer.diagnostics(), "renderer diagnostics");
    }

    CloseEvidence closeAndObserve() {
        ProviderEvidence before = null;
        Throwable beforeObservationFailure = null;
        try {
            before = observe();
        } catch (Throwable failure) {
            beforeObservationFailure = failure;
        }

        Throwable closeFailure = null;
        try {
            renderer.close();
        } catch (Throwable failure) {
            closeFailure = failure;
        }

        ProviderEvidence after = null;
        Throwable afterObservationFailure = null;
        try {
            after = observe();
        } catch (Throwable failure) {
            afterObservationFailure = failure;
        }
        return new CloseEvidence(
                before,
                beforeObservationFailure,
                closeFailure,
                after,
                afterObservationFailure
        );
    }

    boolean vulkanInteropAvailable() {
        return vulkanInterop != null;
    }

    ProviderEvidence initialEvidence() {
        return initialEvidence;
    }

    private static ProviderEvidence observe(RayTracingRenderer renderer) {
        RayTracingRenderer.Status status = Objects.requireNonNull(renderer.status(), "renderer status");
        RendererHealth health = Objects.requireNonNull(renderer.health(), "renderer health");
        RendererHealth.ResourceObligations obligations =
                Objects.requireNonNull(health.obligations(), "renderer obligations");
        boolean consistent = health.status() == status
                && (status != RayTracingRenderer.Status.READY || health.activeFailure().isEmpty());
        return new ProviderEvidence(
                RtProviderStatus.from(status),
                obligations.outstandingGpuFrameLeases(),
                obligations.nativeCleanupPending(),
                obligations.deviceRecoveryPending(),
                health.activeFailure().isPresent(),
                consistent
        );
    }

    private static void verifyOpenFailureCleanup(
            RayTracingRenderer renderer,
            Throwable openFailure
    ) {
        Throwable cleanupFailure = null;
        try {
            renderer.close();
        } catch (Throwable failure) {
            cleanupFailure = failure;
        }

        try {
            ProviderEvidence closed = observe(renderer);
            if (!closed.cleanlyClosed()) {
                IllegalStateException debt = new IllegalStateException(
                        "renderer open failure cleanup left lifecycle or resource debt"
                );
                if (cleanupFailure != null) debt.addSuppressed(cleanupFailure);
                cleanupFailure = debt;
            }
        } catch (Throwable observationFailure) {
            if (cleanupFailure != null) observationFailure.addSuppressed(cleanupFailure);
            cleanupFailure = observationFailure;
        }

        if (cleanupFailure != null) {
            openFailure.addSuppressed(cleanupFailure);
            throw new OpenCleanupException(openFailure);
        }
    }

    @FunctionalInterface
    interface RendererFactory {
        RayTracingRenderer open(RayTracingRendererConfig config);
    }

    record ProviderEvidence(
            RtProviderStatus status,
            int outstandingGpuFrameLeases,
            boolean nativeCleanupPending,
            boolean deviceRecoveryPending,
            boolean activeFailurePresent,
            boolean consistent
    ) {
        boolean readyAndConsistent() {
            return status == RtProviderStatus.READY && consistent;
        }

        boolean cleanlyClosed() {
            return status == RtProviderStatus.CLOSED
                    && consistent
                    && outstandingGpuFrameLeases == 0
                    && !nativeCleanupPending
                    && !deviceRecoveryPending
                    && !activeFailurePresent;
        }
    }

    record CloseEvidence(
            ProviderEvidence before,
            Throwable beforeObservationFailure,
            Throwable closeFailure,
            ProviderEvidence after,
            Throwable afterObservationFailure
    ) {
    }

    static final class OpenReturnedNullException extends RuntimeException {
        @java.io.Serial
        private static final long serialVersionUID = 1L;

        private OpenReturnedNullException() {
            super("renderer factory returned null");
        }
    }

    static final class OpenCleanupException extends RuntimeException {
        @java.io.Serial
        private static final long serialVersionUID = 1L;

        private OpenCleanupException(Throwable cause) {
            super("renderer open failure cleanup also failed", cause);
        }
    }

    static final class MissingVulkanInteropException extends RuntimeException {
        @java.io.Serial
        private static final long serialVersionUID = 1L;

        private MissingVulkanInteropException() {
            super("published renderer does not expose VulkanFrameInterop");
        }
    }

    static final class ProviderHealthException extends RuntimeException {
        @java.io.Serial
        private static final long serialVersionUID = 1L;

        private ProviderHealthException(String message) {
            super(message);
        }
    }

    static final class ProviderContractException extends RuntimeException {
        @java.io.Serial
        private static final long serialVersionUID = 1L;

        private ProviderContractException(String message) {
            super(message);
        }
    }

}
