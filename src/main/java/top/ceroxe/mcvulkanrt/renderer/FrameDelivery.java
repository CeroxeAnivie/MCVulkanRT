package top.ceroxe.mcvulkanrt.renderer;

import java.nio.ByteBuffer;
import java.time.Duration;
import top.ceroxe.mcvulkanrt.RenderPhaseEvent;
import top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming;
import top.ceroxe.rt.renderer.api.*;
import top.ceroxe.rt.renderer.api.interop.vulkan.GpuFrameLease;
import top.ceroxe.rt.renderer.api.interop.vulkan.VulkanFrameInterop;

/** One deadline covers scene convergence, admission and exact CPU/GPU frame delivery. */
public final class FrameDelivery {
    // Windows short parks can overshoot by a full millisecond. Bound CPU spinning per phase.
    private static final long SPIN_BUDGET_NANOS = Math.clamp(
            Long.getLong("mcvulkanrt.spinWaitMicros", 1500L), 0L, 5000L) * 1000;
    private static final boolean LEGACY_ADMISSION_WAIT=Boolean.getBoolean("mcvulkanrt.disableBudgetedAdmissionWait");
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
        return presentGpu(renderer,interop,request,timeout,consumer,retire,null);
    }
    private static final java.util.concurrent.ExecutorService ADMISSION = java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
        var thread=new Thread(r, "MCVulkanRT frame admission");thread.setDaemon(true);return thread;
    });
    /** Serialized ownership handoff: scene apply precedes this job; the next apply waits for it. */
    public static final class PreparedGpu {
        private final RenderFrameRequest request;
        private final long deadline;
        private final java.util.concurrent.CountDownLatch stopped=new java.util.concurrent.CountDownLatch(1);
        private volatile Renderer.FrameSubmissionResult accepted;
        private volatile Throwable failure;
        private volatile boolean cancelled;
        private PreparedGpu(RenderFrameRequest request,long deadline){this.request=request;this.deadline=deadline;}
        public RenderFrameRequest request(){return request;}
        public Renderer.FrameSubmissionResult accepted(){return accepted;}
        public long deadline(){return deadline;}
        public void cancelAndWait(){
            cancelled=true;boolean interrupted=false;
            while(true)try{stopped.await();break;}catch(InterruptedException e){interrupted=true;}
            if(interrupted)Thread.currentThread().interrupt();
        }
        private Renderer.FrameSubmissionResult await(Runnable retire)throws InterruptedException{
            long spinUntil=System.nanoTime()+SPIN_BUDGET_NANOS;
            while(stopped.getCount()!=0){
                retire.run();
                if(System.nanoTime()>=deadline){cancelAndWait();throw new IllegalStateException("RT async admission timed out");}
                if(LEGACY_ADMISSION_WAIT||System.nanoTime()<spinUntil)pause(50_000L,spinUntil);
                else stopped.await(250_000L,java.util.concurrent.TimeUnit.NANOSECONDS);
            }
            if(failure instanceof RuntimeException e)throw e;
            if(failure instanceof Error e)throw e;
            if(failure!=null)throw new IllegalStateException("RT async admission failed",failure);
            if(cancelled||accepted==null)throw new IllegalStateException("RT async admission cancelled");
            return accepted;
        }
    }
    public static PreparedGpu prepareGpu(Renderer renderer,RenderFrameRequest request,Duration timeout,Runnable retire){
        long started=ComponentTiming.start();
        try {
            retire.run();var prepared=new PreparedGpu(request,System.nanoTime()+timeout.toNanos());
            if(Boolean.getBoolean("mcvulkanrt.disableAsyncAdmission")){
                try{var attempt=renderer.trySubmit(request);ComponentTiming.count("delivery.admissionAttempts",1);
                    if(attempt instanceof Renderer.FrameSubmitted submitted){prepared.accepted=submitted.submission();ComponentTiming.count("delivery.earlySubmitted",1);}}
                finally{prepared.stopped.countDown();}
            }else ADMISSION.execute(()->{
                long workerStarted=ComponentTiming.start();
                try{
                    long retry=50_000L,remainingSpin=SPIN_BUDGET_NANOS,spinUntil=System.nanoTime()+SPIN_BUDGET_NANOS;
                    while(!prepared.cancelled){
                        long callStarted=ComponentTiming.start();
                        var attempt=renderer.trySubmit(request);
                        ComponentTiming.end("delivery.submitCall",callStarted);
                        ComponentTiming.count("delivery.admissionAttempts",1);
                        if(attempt instanceof Renderer.FrameSubmitted submitted){prepared.accepted=submitted.submission();ComponentTiming.count("delivery.earlySubmitted",1);return;}
                        if(System.nanoTime()>=prepared.deadline)throw new IllegalStateException("RT scene/admission timed out");
                        if(attempt instanceof Renderer.FrameSubmissionDeferred deferred)
                            ComponentTiming.count("delivery.deferred."+deferred.deferralReason().name(),1);
                        long pauseStarted=ComponentTiming.start();
                        if(LEGACY_ADMISSION_WAIT)pause(retry,spinUntil);
                        else remainingSpin=pauseAdmission(retry,remainingSpin);
                        ComponentTiming.end("delivery.retryPause",pauseStarted);
                        retry=Math.min(retry*2,250_000L);
                    }
                }catch(Throwable failure){prepared.failure=failure;}
                finally{ComponentTiming.end("delivery.asyncAdmission",workerStarted);prepared.stopped.countDown();}
            });
            return prepared;
        } finally {if(ComponentTiming.ENABLED){long elapsed=System.nanoTime()-started;ComponentTiming.addNanos("delivery.earlyKick",elapsed);ComponentTiming.addNanos("shared.traceDelivery",elapsed);}}
    }
    public static boolean presentGpu(Renderer renderer, VulkanFrameInterop interop, RenderFrameRequest request,
            Duration timeout,java.util.function.Predicate<GpuFrameLease> consumer,Runnable retire,PreparedGpu prepared)throws InterruptedException {
        if(prepared!=null&&prepared.request()!=request)throw new IllegalArgumentException("Early RT request must be the same immutable current-frame request");
        long deadline = prepared==null?System.nanoTime()+timeout.toNanos():prepared.deadline();
        Renderer.FrameSubmissionResult accepted;
        long admissionStarted=ComponentTiming.start();
        try (var phase = new RenderPhaseEvent("frame-admission")) {
            accepted = prepared==null?submit(renderer,request,deadline,retire)
                    :Boolean.getBoolean("mcvulkanrt.disableAsyncAdmission")
                    ?prepared.accepted()!=null?prepared.accepted():submit(renderer,request,deadline,retire)
                    :prepared.await(retire);
        }
        ComponentTiming.end("delivery.admission",admissionStarted);
        try (var phase = new RenderPhaseEvent("gpu-wait-interop")) {
            long waitStarted=ComponentTiming.start();
            long retryNanos = 50_000L;
            long spinUntil = System.nanoTime() + SPIN_BUDGET_NANOS;
            while (System.nanoTime() < deadline) {
                retire.run();
                long pollStarted=ComponentTiming.start();
                var polled=interop.pollLatestFrame();
                ComponentTiming.end("delivery.providerPoll",pollStarted);
                ComponentTiming.count("delivery.polls",1);
                if (polled instanceof VulkanFrameInterop.FrameAvailable available) {
                    var lease = available.lease();
                    var d = lease.descriptor();
                    if (d.frameSequence() < accepted.frameSequence()) { lease.close(); continue; }
                    if (d.frameSequence() != accepted.frameSequence() || d.renderedSceneRevision() != accepted.scheduledSceneRevision()
                            || d.width() != request.width() || d.height() != request.height()) {
                        lease.close(); throw new IllegalStateException("GPU frame provenance mismatch");
                    }
                    // Consumer owns both the native handle and deferred fence retirement from here.
                    ComponentTiming.end("delivery.waitInclusive",waitStarted);
                    long copyStarted=ComponentTiming.start();
                    try (var copy = new RenderPhaseEvent("gpu-copy-composite")) { return consumer.test(lease); }
                    finally {ComponentTiming.end("delivery.copyComposite",copyStarted);}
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
            retire.run();
            var attempt = renderer.trySubmit(request);
            ComponentTiming.count("delivery.admissionAttempts",1);
            if (attempt instanceof Renderer.FrameSubmitted submitted) return submitted.submission();
            if (System.nanoTime() >= deadline) throw new IllegalStateException("RT scene/admission timed out");
            pause(retryNanos, spinUntil);
            retryNanos = Math.min(retryNanos * 2, 250_000L);
        }
    }
    private static void pause() throws InterruptedException {
        pause(50_000L);
    }
    /** Provider work does not consume the bounded CPU retry-wait budget. */
    private static long pauseAdmission(long nanos,long remainingSpin)throws InterruptedException {
        if(remainingSpin<=0){
            long start=ComponentTiming.start();pause(nanos);ComponentTiming.end("delivery.retryPark",start);return 0;
        }
        if(Thread.interrupted())throw new InterruptedException("RT delivery interrupted");
        long start=System.nanoTime(),until=start+Math.min(nanos,remainingSpin);
        do{Thread.onSpinWait();}while(System.nanoTime()<until);
        long elapsed=System.nanoTime()-start;
        if(ComponentTiming.ENABLED)ComponentTiming.addNanos("delivery.retrySpin",elapsed);
        return Math.max(0,remainingSpin-elapsed);
    }
    private static void pause(long nanos) throws InterruptedException {
        if (Thread.interrupted()) throw new InterruptedException("RT delivery interrupted");
        // Each provider poll also advances residency/retirement. Avoid rescanning the scene at 20kHz.
        java.util.concurrent.locks.LockSupport.parkNanos(nanos);
    }
    private static void pause(long nanos, long spinUntil) throws InterruptedException {
        if (Thread.interrupted()) throw new InterruptedException("RT delivery interrupted");
        long now = System.nanoTime();
        if (now >= spinUntil) { pause(nanos); return; }
        long until = Math.min(spinUntil, now + nanos);
        do { Thread.onSpinWait(); } while (System.nanoTime() < until);
    }
}
