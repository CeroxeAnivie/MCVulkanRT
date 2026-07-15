package top.ceroxe.mcvulkanrt.renderer;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.LongFunction;

/**
 * Publishes complete renderer diagnostics at explicit render boundaries.
 *
 * <p>The renderer has independent scene, RT, and presentation owners.  A
 * diagnostic consumer must therefore never infer that several live getter
 * calls describe one instant.  This publisher labels one collected view with a
 * monotonic capture sequence and atomically replaces the previous view.  It
 * does not lock or synchronize the render path; the capture sequence makes any
 * intentional one-boundary staleness visible to overlays, smoke, and JFR
 * correlation.</p>
 */
public final class RendererDiagnosticsPublisher {
    private final AtomicLong nextCaptureSequence = new AtomicLong();
    private final AtomicReference<RendererDiagnosticSnapshot> latest = new AtomicReference<>();

    public RendererDiagnosticSnapshot publish(LongFunction<RendererDiagnosticSnapshot> capture) {
        Objects.requireNonNull(capture, "capture");
        long captureSequence = nextCaptureSequence.incrementAndGet();
        RendererDiagnosticSnapshot snapshot = Objects.requireNonNull(
                capture.apply(captureSequence),
                "capture result"
        );
        if (snapshot.captureSequence() != captureSequence) {
            throw new IllegalArgumentException("diagnostic capture sequence does not match publisher sequence");
        }
        latest.set(snapshot);
        return snapshot;
    }

    /** Returns the latest complete publication, collecting only before the first boundary. */
    public RendererDiagnosticSnapshot snapshot(LongFunction<RendererDiagnosticSnapshot> initialCapture) {
        RendererDiagnosticSnapshot snapshot = latest.get();
        return snapshot == null ? publish(initialCapture) : snapshot;
    }
}
