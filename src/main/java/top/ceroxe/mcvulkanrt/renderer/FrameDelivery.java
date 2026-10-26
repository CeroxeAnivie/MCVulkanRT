package top.ceroxe.mcvulkanrt.renderer;

import java.time.Duration;
import top.ceroxe.rt.renderer.api.*;

/** One bounded deadline covers scene convergence, admission and GPU readback. */
public final class FrameDelivery {
    private FrameDelivery() {}
    public static CpuFrame render(Renderer renderer, RenderFrameRequest request, Duration timeout) throws InterruptedException {
        long deadline = System.nanoTime() + timeout.toNanos();
        var accepted = submit(renderer, request, deadline);
        while (System.nanoTime() < deadline) {
            var result = renderer.pollLatestCpuFrame();
            if (result.isEmpty()) { pause(); continue; }
            CpuFrame frame = result.get();
            if (frame.frameSequence() != accepted.frameSequence()) { pause(); continue; }
            if (frame.renderedSceneRevision() != accepted.scheduledSceneRevision()
                    || frame.width() != request.width() || frame.height() != request.height()) {
                throw new IllegalStateException("RT frame provenance mismatch");
            }
            return frame;
        }
        throw new IllegalStateException("RT frame timed out; preserving original terrain");
    }

    public static boolean present(Renderer renderer, RenderFrameRequest request, Duration timeout,
            ScopedFrameReadback.Consumer consumer) throws InterruptedException {
        long deadline = System.nanoTime() + timeout.toNanos();
        var accepted = submit(renderer, request, deadline);
        while (System.nanoTime() < deadline) {
            var result = ScopedFrameReadback.poll(renderer, accepted, request, consumer);
            if (result != ScopedFrameReadback.Result.NOT_READY) return result == ScopedFrameReadback.Result.PRESENTED;
            pause();
        }
        throw new IllegalStateException("RT frame timed out; preserving original terrain");
    }

    private static Renderer.FrameSubmissionResult submit(Renderer renderer, RenderFrameRequest request,
            long deadline) throws InterruptedException {
        while (true) {
            var attempt = renderer.trySubmit(request);
            if (attempt instanceof Renderer.FrameSubmitted submitted) return submitted.submission();
            if (System.nanoTime() >= deadline) throw new IllegalStateException("RT scene/admission timed out");
            pause();
        }
    }
    private static void pause() throws InterruptedException {
        if (Thread.interrupted()) throw new InterruptedException("RT delivery interrupted");
        java.util.concurrent.locks.LockSupport.parkNanos(50_000L);
    }
}
