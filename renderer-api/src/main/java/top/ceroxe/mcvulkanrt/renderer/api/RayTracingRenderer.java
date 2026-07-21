package top.ceroxe.mcvulkanrt.renderer.api;

/**
 * Complete host boundary for one independently owned renderer instance.
 *
 * <p>Scene and frame submission are single-writer operations. Observation may
 * occur from another thread, but {@link #close()} must be serialized with all
 * submissions. Implementations may process work asynchronously; accepted input
 * ownership never implies immediate GPU completion.</p>
 */
public interface RayTracingRenderer extends AutoCloseable {
    Status status();

    /** Atomically publishes one ordered set of persistent scene mutations. */
    SceneReceipt apply(SceneTransaction transaction);

    /** Requests one frame from the latest scene revision allowed by the request. */
    FrameReceipt submit(RenderFrameRequest request);

    /**
     * Acquires the newest completed external GPU image, or {@code null} when no
     * newer frame is available. The returned lease must always be closed.
     */
    GpuFrameLease acquireLatestFrame();

    /** Typed, immutable diagnostics; implementations must not expose internal owners. */
    RendererDiagnostics diagnostics();

    @Override
    void close();

    enum Status {
        READY,
        FAILED,
        CLOSED
    }

    record SceneReceipt(long acceptedRevision, boolean replacedPendingTransaction) {
        public SceneReceipt {
            if (acceptedRevision < 0L) {
                throw new IllegalArgumentException("acceptedRevision must not be negative");
            }
        }
    }

    record FrameReceipt(long frameSequence, long acceptedSceneRevision) {
        public FrameReceipt {
            if (frameSequence < 0L || acceptedSceneRevision < 0L) {
                throw new IllegalArgumentException("frame receipt revisions must not be negative");
            }
        }
    }
}
