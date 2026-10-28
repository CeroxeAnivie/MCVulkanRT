package top.ceroxe.mcvulkanrt.renderer;

import java.nio.ByteBuffer;
import java.time.Duration;
import top.ceroxe.mcvulkanrt.RenderPhaseEvent;
import top.ceroxe.rt.renderer.api.*;
import top.ceroxe.rt.renderer.api.interop.vulkan.GpuFrameLease;
import top.ceroxe.rt.renderer.api.interop.vulkan.VulkanFrameInterop;

/** One deadline covers scene convergence, admission and exact CPU/GPU frame delivery. */
public final class FrameDelivery {
    // Windows short parks can overshoot by a full millisecond. Bound CPU spinning per phase.
    private static final long SPIN_BUDGET_NANOS = Math.clamp(
            Long.getLong("mcvulkanrt.spinWaitMicros", 1500L), 0L, 5000L) * 1000;
    private FrameDelivery() {}
    @FunctionalInterface public interface Consumer {
        boolean present(ByteBuffer rgba, int width, int height);
    }

    public static FrameSnapshot render(Renderer renderer, RenderFrameRequest request, Duration timeout) throws InterruptedException {
        long deadline = System.nanoTime() + timeout.toNanos();
        var accepted = submit(renderer, request, deadline);
        while (System.nanoTime() < deadline) {
            var result = renderer.pollFrame();
            if (result.isEmpty()) { pause(); continue; }
            var frame = result.get();
            if (frame.frameSequence() < accepted.frameSequence()) continue;
            validate(frame, accepted, request);
            return frame;
        }
        throw new IllegalStateException("RT frame timed out; preserving original terrain");
    }

    public static boolean present(Renderer renderer, RenderFrameRequest request, Duration timeout,
            Consumer consumer) throws InterruptedException {
        long deadline = System.nanoTime() + timeout.toNanos();
        Renderer.FrameSubmissionResult accepted;
        try (var phase = new RenderPhaseEvent("frame-admission")) { accepted = submit(renderer, request, deadline); }
        var upload = new Upload(accepted, request, consumer);
        try (var phase = new RenderPhaseEvent("gpu-wait-readback")) {
            while (System.nanoTime() < deadline) {
                renderer.readFrame(upload);
                if (upload.consumed) return upload.presented;
                pause();
            }
        }
        throw new IllegalStateException("RT frame timed out; preserving original terrain");
    }

    public static boolean presentGpu(Renderer renderer, VulkanFrameInterop interop, RenderFrameRequest request,
            Duration timeout, java.util.function.Predicate<GpuFrameLease> consumer, Runnable retire) throws InterruptedException {
        long deadline = System.nanoTime() + timeout.toNanos();
        Renderer.FrameSubmissionResult accepted;
        try (var phase = new RenderPhaseEvent("frame-admission")) {
            accepted = submit(renderer, request, deadline, retire);
        }
        try (var phase = new RenderPhaseEvent("gpu-wait-interop")) {
            long retryNanos = 50_000L;
            long spinUntil = System.nanoTime() + SPIN_BUDGET_NANOS;
            while (System.nanoTime() < deadline) {
                top.ceroxe.mcvulkanrt.diagnostics.RenderCosts.completionPoll();
                retire.run();
                if (interop.pollLatestFrame() instanceof VulkanFrameInterop.FrameAvailable available) {
                    var lease = available.lease();
                    var d = lease.descriptor();
                    if (d.frameSequence() < accepted.frameSequence()) { lease.close(); continue; }
                    if (d.frameSequence() != accepted.frameSequence() || d.renderedSceneRevision() != accepted.scheduledSceneRevision()
                            || d.width() != request.width() || d.height() != request.height()) {
                        lease.close(); throw new IllegalStateException("GPU frame provenance mismatch");
                    }
                    // Consumer owns both the native handle and deferred fence retirement from here.
                    try (var copy = new RenderPhaseEvent("gpu-copy-composite")) { return consumer.test(lease); }
                }
                pause(retryNanos, spinUntil);
                retryNanos = Math.min(retryNanos * 2, 250_000L);
            }
        }
        throw new IllegalStateException("RT GPU frame timed out; preserving original terrain");
    }

    private static final class Upload implements FrameConsumer {
        final Renderer.FrameSubmissionResult accepted;
        final RenderFrameRequest request;
        final Consumer consumer;
        boolean consumed, presented;
        Upload(Renderer.FrameSubmissionResult accepted, RenderFrameRequest request, Consumer consumer) {
            this.accepted = accepted; this.request = request; this.consumer = consumer;
        }
        @Override public void accept(FrameView frame) {
            if (frame.frameSequence() < accepted.frameSequence()) return;
            validate(frame, accepted, request);
            try (var phase = new RenderPhaseEvent("native-upload-composite")) {
                presented = consumer.present(frame.pixels(), frame.width(), frame.height());
            }
            consumed = true;
        }
    }

    private static void validate(FrameView frame, Renderer.FrameSubmissionResult accepted, RenderFrameRequest request) {
        if (frame.frameSequence() != accepted.frameSequence()
                || frame.renderedSceneRevision() != accepted.scheduledSceneRevision()
                || frame.width() != request.width() || frame.height() != request.height()
                || frame.format() != TextureFormat.RGBA8_UNORM || frame.origin() != FrameOrigin.TOP_LEFT
                || frame.rowBytes() != Math.multiplyExact(frame.width(), 4)
                || frame.byteCount() != Math.multiplyExact(frame.rowBytes(), frame.height())) {
            throw new IllegalStateException("RT frame provenance/format mismatch");
        }
    }

    private static Renderer.FrameSubmissionResult submit(Renderer renderer, RenderFrameRequest request,
            long deadline) throws InterruptedException {
        return submit(renderer, request, deadline, () -> {});
    }

    private static Renderer.FrameSubmissionResult submit(Renderer renderer, RenderFrameRequest request,
            long deadline, Runnable retire) throws InterruptedException {
        long retryNanos = 50_000L;
        long spinUntil = System.nanoTime() + SPIN_BUDGET_NANOS;
        while (true) {
            top.ceroxe.mcvulkanrt.diagnostics.RenderCosts.admissionPoll();
            retire.run();
            var attempt = renderer.trySubmit(request);
            if (attempt instanceof Renderer.FrameSubmitted submitted) return submitted.submission();
            if (System.nanoTime() >= deadline) throw new IllegalStateException("RT scene/admission timed out");
            pause(retryNanos, spinUntil);
            retryNanos = Math.min(retryNanos * 2, 250_000L);
        }
    }
    private static void pause() throws InterruptedException {
        pause(50_000L);
    }
    private static void pause(long nanos) throws InterruptedException {
        if (Thread.interrupted()) throw new InterruptedException("RT delivery interrupted");
        // Each provider poll also advances residency/retirement. Avoid rescanning the scene at 20kHz.
        long diagnosticStart=top.ceroxe.mcvulkanrt.diagnostics.RenderCosts.sampled()?System.nanoTime():0;
        java.util.concurrent.locks.LockSupport.parkNanos(nanos);
        if(diagnosticStart!=0) top.ceroxe.mcvulkanrt.diagnostics.RenderCosts.pause(System.nanoTime()-diagnosticStart,false);
    }
    private static void pause(long nanos, long spinUntil) throws InterruptedException {
        if (Thread.interrupted()) throw new InterruptedException("RT delivery interrupted");
        long now = System.nanoTime();
        if (now >= spinUntil) { pause(nanos); return; }
        long until = Math.min(spinUntil, now + nanos);
        do { Thread.onSpinWait(); } while (System.nanoTime() < until);
        top.ceroxe.mcvulkanrt.diagnostics.RenderCosts.pause(System.nanoTime()-now,true);
    }
}
