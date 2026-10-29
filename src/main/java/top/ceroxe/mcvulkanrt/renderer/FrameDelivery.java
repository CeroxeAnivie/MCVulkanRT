package top.ceroxe.mcvulkanrt.renderer;

import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import top.ceroxe.mcvulkanrt.RenderPhaseEvent;
import top.ceroxe.rt.renderer.api.*;
import top.ceroxe.rt.renderer.api.interop.vulkan.GpuFrameLease;
import top.ceroxe.rt.renderer.api.interop.vulkan.VulkanFrameInterop;

/** One deadline covers scene convergence, admission and exact CPU/GPU frame delivery. */
public final class FrameDelivery {
    // Windows short parks can overshoot by a full millisecond. Bound CPU spinning per phase.
    private static final long SPIN_BUDGET_NANOS = Math.clamp(
            Long.getLong("mcvulkanrt.spinWaitMicros", 1500L), 0L, 5000L) * 1000;
    private static final java.util.concurrent.ExecutorService COMPLETIONS=Executors.newSingleThreadExecutor(task->{
        var thread=new Thread(()->{try {task.run();} finally {FrameWait.closeCurrentThread();}},"MCVulkanRT-gpu-completion");
        thread.setDaemon(true);return thread;
    });
    private static final java.util.Map<Renderer, top.ceroxe.rt.renderer.api.interop.vulkan.VulkanQueuedFrameInterop> QUEUED =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());
    private FrameDelivery() {}
    public static void enableQueuedDelivery(Renderer renderer) {
        renderer.extension(top.ceroxe.rt.renderer.api.interop.vulkan.VulkanQueuedFrameInterop.class).ifPresent(queued -> {
            queued.enableBinarySemaphoreDelivery();
            QUEUED.put(renderer, queued);
        });
    }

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
        return presentGpu(interop, submitGpu(renderer,request,timeout,retire),consumer,retire);
    }

    public static final class SubmittedGpuFrame {
        private final RenderFrameRequest request;
        private volatile Renderer.FrameSubmissionResult accepted;
        private final long deadline;
        private Completion completion;
        private top.ceroxe.rt.renderer.api.interop.vulkan.VulkanQueuedFrameInterop queuedInterop;
        public SubmittedGpuFrame(RenderFrameRequest request,Renderer.FrameSubmissionResult accepted,long deadline) {
            this.request=request;this.accepted=accepted;this.deadline=deadline;
        }
        public RenderFrameRequest request() {return request;}
        public Renderer.FrameSubmissionResult accepted() {return accepted;}
        public long deadline() {return deadline;}
    }

    /** Poll the producer while Minecraft records the rest of this same frame. GL stays on its owning thread. */
    public static SubmittedGpuFrame submitGpu(Renderer renderer,VulkanFrameInterop interop,RenderFrameRequest request,
            Duration timeout,Runnable retire) throws InterruptedException {
        var queued = QUEUED.get(renderer);
        if (queued != null && !Boolean.getBoolean("mcvulkanrt.completedFrameDelivery")) {
            var submitted = submitGpu(renderer, request, timeout, retire);
            submitted.queuedInterop = queued;
            return submitted;
        }
        if(Boolean.getBoolean("mcvulkanrt.renderThreadCompletion")) return submitGpu(renderer,request,timeout,retire);
        retire.run();
        var submitted=new SubmittedGpuFrame(request,null,System.nanoTime()+timeout.toNanos());
        submitted.completion=new Completion();
        COMPLETIONS.execute(()->{
            try {
                try(var phase=new RenderPhaseEvent("frame-admission")) {
                    submitted.accepted=submit(renderer,request,submitted.deadline,()->{
                        if(submitted.completion.ownership.get()==2) throw new IllegalStateException("RT submission abandoned");
                    });
                }
                submitted.completion.poll(interop,submitted);
            } catch(Throwable failure) {submitted.completion.ready.completeExceptionally(failure);}
        });
        return submitted;
    }

    private static final class Completion {
        private final CompletableFuture<GpuFrameLease> ready=new CompletableFuture<>();
        // 0 owned by this handoff, 1 transferred to consumer, 2 abandoned.
        private final AtomicInteger ownership=new AtomicInteger();
        void poll(VulkanFrameInterop interop,SubmittedGpuFrame submitted) {
            try {
                while(ownership.get()==0&&System.nanoTime()<submitted.deadline) {
                    var result=interop.pollLatestFrame();
                    if(result instanceof VulkanFrameInterop.FrameAvailable available) {
                        var lease=available.lease();
                        if(lease.descriptor().frameSequence()<submitted.accepted.frameSequence()) {lease.close();continue;}
                        ready.complete(lease);return;
                    }
                    FrameWait.pause(25_000L);
                }
                ready.completeExceptionally(new IllegalStateException("RT GPU frame timed out or abandoned"));
            } catch(Throwable failure) {ready.completeExceptionally(failure);}
        }
        GpuFrameLease take(long deadline,Runnable retire) throws InterruptedException {
            try {
                GpuFrameLease lease;
                while(true) {
                    retire.run();
                    long remaining=deadline-System.nanoTime();
                    if(remaining<=0) throw new TimeoutException();
                    try {lease=ready.get(Math.min(remaining,1_000_000L),TimeUnit.NANOSECONDS);break;}
                    catch(TimeoutException retry) {if(System.nanoTime()>=deadline) throw retry;}
                }
                if(!ownership.compareAndSet(0,1)) throw new IllegalStateException("GPU completion already consumed");
                return lease;
            } catch(ExecutionException failure) {
                abandon();
                if(failure.getCause() instanceof RuntimeException runtime) throw runtime;
                if(failure.getCause() instanceof Error error) throw error;
                throw new IllegalStateException("RT GPU completion failed",failure.getCause());
            } catch(TimeoutException failure) {
                abandon();throw new IllegalStateException("RT GPU frame timed out",failure);
            } catch(InterruptedException failure) {abandon();throw failure;}
        }
        void abandon() {
            if(ownership.compareAndSet(0,2)) {
                // Closing the renderer may check outstanding leases immediately. Join the
                // cleanup handoff, rather than racing a callback against renderer.close().
                ready.handle((lease,failure)->{if(lease!=null) lease.close();return null;}).join();
            }
        }
    }

    public static void abandon(SubmittedGpuFrame submitted) {
        if(submitted!=null&&submitted.completion!=null) submitted.completion.abandon();
    }

    public static void shutdownCompletions() {COMPLETIONS.shutdown();}

    public static SubmittedGpuFrame submitGpu(Renderer renderer,RenderFrameRequest request,Duration timeout,Runnable retire) throws InterruptedException {
        long deadline = System.nanoTime() + timeout.toNanos();
        Renderer.FrameSubmissionResult accepted;
        try (var phase = new RenderPhaseEvent("frame-admission")) {
            accepted = submit(renderer, request, deadline, retire);
        }
        return new SubmittedGpuFrame(request,accepted,deadline);
    }

    public static boolean presentGpu(VulkanFrameInterop interop,SubmittedGpuFrame submitted,
            java.util.function.Predicate<GpuFrameLease> consumer,Runnable retire) throws InterruptedException {
        var request=submitted.request();long deadline=submitted.deadline();
        try (var phase = new RenderPhaseEvent("gpu-wait-interop")) {
            if(submitted.completion!=null) {
                var lease=submitted.completion.take(deadline,retire);
                var accepted=submitted.accepted();
                var d=lease.descriptor();
                if(d.frameSequence()!=accepted.frameSequence()||d.renderedSceneRevision()!=accepted.scheduledSceneRevision()
                        ||d.width()!=request.width()||d.height()!=request.height()) {
                    lease.close();throw new IllegalStateException("GPU frame provenance mismatch");
                }
                try(var copy=new RenderPhaseEvent("gpu-copy-composite")) {return consumer.test(lease);}
            }
            var accepted=submitted.accepted();
            long retryNanos = 50_000L;
            long spinUntil = System.nanoTime() + SPIN_BUDGET_NANOS;
            while (System.nanoTime() < deadline) {
                top.ceroxe.mcvulkanrt.diagnostics.RenderCosts.completionPoll();
                retire.run();
                GpuFrameLease lease = submitted.queuedInterop == null
                        ? interop.pollLatestFrame() instanceof VulkanFrameInterop.FrameAvailable available ? available.lease() : null
                        : submitted.queuedInterop.tryAcquireSubmittedFrame(accepted.frameSequence()).orElse(null);
                if (lease != null) {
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
        FrameWait.pause(nanos);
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
