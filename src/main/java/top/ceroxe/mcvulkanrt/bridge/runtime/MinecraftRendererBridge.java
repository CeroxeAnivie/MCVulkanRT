package top.ceroxe.mcvulkanrt.bridge.runtime;

import top.ceroxe.mcvulkanrt.renderer.api.GpuFrameLease;
import top.ceroxe.mcvulkanrt.renderer.api.RayTracingRenderer;
import top.ceroxe.mcvulkanrt.renderer.api.RenderFrameRequest;
import top.ceroxe.mcvulkanrt.renderer.api.SceneTransaction;
import top.ceroxe.mcvulkanrt.renderer.api.SubmissionRejectedException;

import java.util.Objects;

/**
 * Single-writer lifecycle and ordering authority between Minecraft and renderer-api.
 *
 * <p>This owner deliberately knows nothing about blocks, chunks, Fabric, mixins, or Vulkan
 * implementation classes. Minecraft-specific extractors may construct immutable API values, but
 * every accepted scene revision, frame sequence, and external-image lease crosses this one
 * boundary. Keeping those three clocks together prevents an observation hook from publishing a
 * revision that the renderer never accepted.</p>
 *
 * <p>{@link SubmissionRejectedException} is capacity backpressure and leaves this bridge READY so
 * the caller may retry the exact immutable submission. Every other backend failure is terminal:
 * continuing after an ordering or native-resource violation would create two competing scene
 * authorities and make subsequent visual evidence untrustworthy.</p>
 */
public final class MinecraftRendererBridge implements AutoCloseable {
    private final RayTracingRenderer renderer;

    private State state = State.READY;
    private long acceptedSceneRevision = -1L;
    private long submittedFrameSequence = -1L;
    private long acquiredFrameSequence = -1L;
    private int outstandingLeases;
    private Throwable terminalFailure;
    private boolean rendererClosed;

    public MinecraftRendererBridge(RayTracingRenderer renderer) {
        this.renderer = Objects.requireNonNull(renderer, "renderer");
        if (renderer.status() != RayTracingRenderer.Status.READY) {
            throw new IllegalArgumentException("renderer must be READY when the Minecraft bridge takes ownership");
        }
    }

    /**
     * Publishes exactly one already-normalized Minecraft scene generation.
     *
     * <p>The caller owns extraction/coalescing. This method owns acceptance ordering: the first
     * generation must be revision zero and every later generation must advance by one. Dense local
     * revisions make dropped or duplicated bridge publications observable immediately.</p>
     */
    public synchronized long apply(SceneTransaction transaction) {
        requireReady("apply scene transaction");
        SceneTransaction checked = Objects.requireNonNull(transaction, "transaction");
        long expectedRevision = next(acceptedSceneRevision, "scene revision");
        if (checked.revision() != expectedRevision) {
            throw new IllegalArgumentException(
                    "bridge scene revision must be contiguous: expected=" + expectedRevision
                            + ", submitted=" + checked.revision()
            );
        }

        RayTracingRenderer.SceneUpdateResult accepted;
        try {
            accepted = Objects.requireNonNull(renderer.apply(checked), "renderer scene result");
        } catch (SubmissionRejectedException backpressure) {
            throw backpressure;
        } catch (RuntimeException failure) {
            throw fail("apply scene revision " + checked.revision(), failure);
        }
        if (accepted.acceptedSceneRevision() != checked.revision()) {
            throw fail(
                    "verify accepted scene revision",
                    new IllegalStateException(
                            "renderer accepted a different scene revision: submitted=" + checked.revision()
                                    + ", accepted=" + accepted.acceptedSceneRevision()
                    )
            );
        }
        acceptedSceneRevision = checked.revision();
        return acceptedSceneRevision;
    }

    /** Assigns the next revision only after this immutable Minecraft fact batch reaches the API. */
    public synchronized long apply(SceneDelta delta) {
        Objects.requireNonNull(delta, "delta");
        requireReady("apply scene delta");
        if (!delta.hasChanges()) {
            return acceptedSceneRevision;
        }
        return apply(delta.withRevision(next(acceptedSceneRevision, "scene revision")));
    }

    /** Publishes an empty new-world generation without resetting the global revision clock. */
    public synchronized long resetScene() {
        requireReady("reset scene");
        return apply(new SceneTransaction(
                next(acceptedSceneRevision, "scene revision"),
                true,
                SceneTransaction.Upserts.empty(),
                SceneTransaction.Removals.empty()
        ));
    }

    /** Submits one frame after replacing caller-controlled ordering fields with bridge authority. */
    public synchronized long submit(FrameFacts facts) {
        requireReady("submit frame");
        FrameFacts checked = Objects.requireNonNull(facts, "facts");
        if (acceptedSceneRevision < 0L) {
            throw new IllegalStateException("a scene generation must be accepted before the first frame");
        }
        long sequence = next(submittedFrameSequence, "frame sequence");
        RenderFrameRequest request = checked.toRequest(sequence, acceptedSceneRevision);

        RayTracingRenderer.FrameSubmissionResult accepted;
        try {
            accepted = Objects.requireNonNull(renderer.submit(request), "renderer frame result");
        } catch (SubmissionRejectedException backpressure) {
            throw backpressure;
        } catch (RuntimeException failure) {
            throw fail("submit frame " + sequence, failure);
        }
        if (accepted.frameSequence() != sequence
                || accepted.scheduledSceneRevision() != acceptedSceneRevision) {
            throw fail(
                    "verify accepted frame",
                    new IllegalStateException(
                            "renderer accepted a different frame generation: submitted=" + sequence + '/'
                                    + acceptedSceneRevision + ", accepted=" + accepted.frameSequence() + '/'
                                    + accepted.scheduledSceneRevision()
                    )
            );
        }
        submittedFrameSequence = sequence;
        return sequence;
    }

    /**
     * Returns the newest completed GPU image, retaining bridge ownership until the caller closes it.
     */
    public synchronized PresentedFrame acquireLatestFrame() {
        requireReady("acquire latest frame");
        GpuFrameLease lease;
        try {
            lease = renderer.acquireLatestFrame();
        } catch (RuntimeException failure) {
            throw fail("acquire latest frame", failure);
        }
        if (lease == null) {
            return null;
        }

        try {
            long sequence = lease.descriptor().frameSequence();
            if (sequence <= acquiredFrameSequence || sequence > submittedFrameSequence) {
                throw new IllegalStateException(
                        "renderer returned an invalid frame sequence: acquired=" + acquiredFrameSequence
                                + ", returned=" + sequence + ", submitted=" + submittedFrameSequence
                );
            }
            if (lease.descriptor().renderedSceneRevision() > acceptedSceneRevision) {
                throw new IllegalStateException(
                        "renderer returned a frame for an unaccepted scene revision "
                                + lease.descriptor().renderedSceneRevision()
                );
            }
            acquiredFrameSequence = sequence;
            outstandingLeases++;
            return new PresentedFrame(lease, this::leaseClosed);
        } catch (RuntimeException invalidLease) {
            try {
                lease.close();
            } catch (RuntimeException closeFailure) {
                invalidLease.addSuppressed(closeFailure);
            }
            throw fail("validate acquired frame", invalidLease);
        }
    }

    public synchronized Snapshot snapshot() {
        return new Snapshot(
                state,
                acceptedSceneRevision,
                submittedFrameSequence,
                acquiredFrameSequence,
                outstandingLeases,
                terminalFailure
        );
    }

    @Override
    public synchronized void close() {
        if (state == State.CLOSED) {
            return;
        }
        state = State.CLOSED;
        // RayTracingRenderer owns deferred native teardown while leases remain outstanding. The
        // bridge must not manufacture CPU completion for consumer work it has not observed.
        closeRendererOnce();
    }

    private synchronized void leaseClosed() {
        if (outstandingLeases <= 0) {
            throw new IllegalStateException("bridge frame lease count underflow");
        }
        outstandingLeases--;
    }

    private IllegalStateException fail(String operation, RuntimeException failure) {
        if (state == State.READY) {
            state = State.FAILED;
            terminalFailure = failure;
            try {
                closeRendererOnce();
            } catch (RuntimeException closeFailure) {
                failure.addSuppressed(closeFailure);
            }
        }
        return new IllegalStateException("Minecraft renderer bridge failed to " + operation, failure);
    }

    private void closeRendererOnce() {
        if (rendererClosed) {
            return;
        }
        // Claim ownership before invoking user/native code. A failing close must never be retried
        // implicitly because the first attempt may already have released a prefix of resources.
        rendererClosed = true;
        renderer.close();
    }

    private void requireReady(String operation) {
        if (state != State.READY) {
            throw new IllegalStateException(
                    "cannot " + operation + " while Minecraft renderer bridge is " + state,
                    terminalFailure
            );
        }
        if (renderer.status() != RayTracingRenderer.Status.READY) {
            throw fail(
                    operation,
                    new IllegalStateException("renderer left READY state: " + renderer.status())
            );
        }
    }

    private static long next(long value, String label) {
        if (value == Long.MAX_VALUE) {
            throw new IllegalStateException(label + " exhausted");
        }
        return value + 1L;
    }

    public enum State {
        READY,
        FAILED,
        CLOSED
    }

    public record Snapshot(
            State state,
            long acceptedSceneRevision,
            long submittedFrameSequence,
            long acquiredFrameSequence,
            int outstandingLeases,
            Throwable terminalFailure
    ) {
        public Snapshot {
            state = Objects.requireNonNull(state, "state");
            if (acceptedSceneRevision < -1L || submittedFrameSequence < -1L
                    || acquiredFrameSequence < -1L || outstandingLeases < 0) {
                throw new IllegalArgumentException("bridge snapshot counters are invalid");
            }
        }
    }
}
