package top.ceroxe.mcvulkanrt.renderer;

import java.util.Objects;
import java.util.Optional;
import com.mojang.blaze3d.textures.GpuTextureView;
import top.ceroxe.rt.renderer.api.FrameCompositionEvidence;
import top.ceroxe.rt.renderer.api.FramePresentationEvidence;

/**
 * Host-owned consumer boundary for the composed RT image.
 *
 * <p>The implementation owns the native import, synchronization, and copy/blit into Minecraft's
 * main target.  It must return the provider's consumer-backed evidence; GPU completion alone is
 * not a visible frame.</p>
 */
@FunctionalInterface
public interface RendererApiFrameConsumer extends AutoCloseable {
    /**
     * Imports the provider-owned image into the host world target.  This method is allowed to
     * return only CONSUMER_ACCEPTED: the image has not reached the display until the host's real
     * surface-present boundary calls {@link #onHostPresented()}.
     */
    FramePresentationEvidence consume(RenderApiSessionView session, FrameCompositionEvidence composition,
            HostFrameTarget target);

    /**
     * Publishes visibility after the host has actually presented its swapchain image.  An empty
     * result means that no accepted frame was waiting for that present; it is never interpreted as
     * visible evidence.
     */
    default Optional<FramePresentationEvidence> onHostPresented() {
        return Optional.empty();
    }

    @Override
    default void close() {
    }

    /** Narrow view prevents a consumer from replacing the renderer or capture ownership. */
    interface RenderApiSessionView {
        top.ceroxe.rt.renderer.api.Renderer renderer();
    }

    /**
     * Borrowed host target view for one synchronous import.  The consumer must not retain it after
     * {@link #consume(RenderApiSessionView, FrameCompositionEvidence, HostFrameTarget)} returns.
     */
    record HostFrameTarget(GpuTextureView colorView, int width, int height) {
        public HostFrameTarget {
            colorView = Objects.requireNonNull(colorView, "colorView");
            if (width <= 0 || height <= 0) throw new IllegalArgumentException("host target extent must be positive");
            if (colorView.getWidth(0) != width || colorView.getHeight(0) != height) {
                throw new IllegalArgumentException("host target view extent differs from its declared extent");
            }
        }
    }

    static FramePresentationEvidence requireConsumerAccepted(FramePresentationEvidence evidence) {
        Objects.requireNonNull(evidence, "presentation evidence");
        if (evidence.outcome() != FramePresentationEvidence.Outcome.CONSUMER_ACCEPTED
                || evidence.consumerSequence().isEmpty()) {
            throw new IllegalStateException("frame lacks consumer-accepted evidence: " + evidence);
        }
        return evidence;
    }

    static FramePresentationEvidence requireVisible(FramePresentationEvidence evidence) {
        Objects.requireNonNull(evidence, "presentation evidence");
        RendererApiPresentationGate.requireVisible(evidence);
        return evidence;
    }
}
