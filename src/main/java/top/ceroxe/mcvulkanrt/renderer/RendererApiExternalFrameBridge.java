package top.ceroxe.mcvulkanrt.renderer;

import java.util.Objects;
import top.ceroxe.rt.renderer.api.Renderer;
import top.ceroxe.rt.renderer.api.interop.ExternalFrameConsumerCapabilities;
import top.ceroxe.rt.renderer.api.interop.ExternalFrameConsumerSession;
import top.ceroxe.rt.renderer.api.interop.ExternalFrameCompletionEvidence;
import top.ceroxe.rt.renderer.api.interop.ExternalFrameInterop;
import top.ceroxe.rt.renderer.api.interop.ExternalFrameLease;
import top.ceroxe.rt.renderer.api.interop.ExternalFrameNegotiation;

/**
 * Exact external-frame negotiation boundary for the host's main target.
 *
 * <p>This class only manages provider-created leases. It does not import native handles, guess a
 * Vulkan/OpenGL interop profile, or turn GPU completion into visibility evidence. A host adapter
 * must consume each active lease and publish the advertised completion contract.</p>
 */
public final class RendererApiExternalFrameBridge implements AutoCloseable {
    private final ExternalFrameConsumerSession session;
    private boolean closed;

    private RendererApiExternalFrameBridge(ExternalFrameConsumerSession session) {
        this.session = session;
    }

    public static OpenResult open(Renderer renderer, ExternalFrameConsumerCapabilities capabilities) {
        Objects.requireNonNull(renderer, "renderer");
        Objects.requireNonNull(capabilities, "capabilities");
        ExternalFrameInterop interop = renderer.extension(ExternalFrameInterop.class).orElse(null);
        if (interop == null) return new OpenResult(null, "renderer has no external-frame interop extension");
        ExternalFrameNegotiation negotiation = interop.negotiate(capabilities);
        if (negotiation instanceof ExternalFrameNegotiation.Rejected rejected) {
            return new OpenResult(null, rejected.reason() + ": " + rejected.detail());
        }
        ExternalFrameConsumerSession accepted = ((ExternalFrameNegotiation.Accepted) negotiation).session();
        return new OpenResult(new RendererApiExternalFrameBridge(accepted), "accepted " + accepted.transport());
    }

    public ExternalFrameConsumerSession.PollResult pollLatestFrame() {
        if (closed) throw new IllegalStateException("external-frame bridge is closed");
        return session.pollLatestFrame();
    }

    /** Returns an active lease for a host adapter to import and release exactly once. */
    public ExternalFrameLease requireLease(ExternalFrameConsumerSession.PollResult result) {
        if (closed) throw new IllegalStateException("external-frame bridge is closed");
        Objects.requireNonNull(result, "poll result");
        if (!(result instanceof ExternalFrameConsumerSession.FrameAvailable available)) {
            throw new IllegalStateException("no external frame lease is available");
        }
        return available.lease();
    }

    /** Completes and closes one lease only after the host import/copy has really finished. */
    public void release(ExternalFrameLease lease, ExternalFrameCompletionEvidence completion) {
        if (closed) throw new IllegalStateException("external-frame bridge is closed");
        Objects.requireNonNull(lease, "lease");
        Objects.requireNonNull(completion, "completion");
        try {
            lease.release(completion);
        } finally {
            // A rejected completion must not strand an ACTIVE lease in the bounded provider ring.
            // The API lease itself remains authoritative about whether release was accepted.
            lease.close();
        }
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        session.close();
    }

    public record OpenResult(RendererApiExternalFrameBridge bridge, String detail) {
        public OpenResult {
            Objects.requireNonNull(detail, "detail");
            if (detail.isBlank()) throw new IllegalArgumentException("detail must not be blank");
        }

        public boolean accepted() {
            return bridge != null;
        }
    }
}
