package top.ceroxe.mcvulkanrt.renderer;

import java.time.Duration;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.locks.LockSupport;
import top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming;
import top.ceroxe.mcvulkanrt.lighting.BlockLightIndex;
import top.ceroxe.rt.renderer.api.*;
import top.ceroxe.rt.renderer.rtxpt.RtxptRenderers;
import top.ceroxe.rt.renderer.rtxpt.RtxptDiagnosticAccess;
import top.ceroxe.rt.renderer.rtxpt.RtxptDiagnostics;

/** One producer task per actual trace; leases cross to GL once, with GPU fences intact. */
final class NativeLightingDriver implements AutoCloseable {
    record Packet(RenderFrameRequest request,LightingFrameLease lease) { }
    private final ExecutorService owner=Executors.newSingleThreadExecutor(r->{
        var thread=new Thread(r,"MCVulkanRT-RTXPT-owner");thread.setDaemon(true);return thread;
    });
    private final List<SceneTransaction> pending=new ArrayList<>();
    private final SparseLightingPublisher sources=new SparseLightingPublisher();
    private final SlowFrameDiagnostics slowFrames=Boolean.getBoolean("mcvulkanrt.nativeSlowFrames")?new SlowFrameDiagnostics():null;
    private Renderer renderer;
    private NativeLightingControl lighting;
    private SparseLightingControl sparse;
    private NativeLightingPlan plan;
    private long revision;
    private Future<Packet> current;
    private Packet retiring;
    private boolean closing,closed;

    private void live(){if(closing)throw new IllegalStateException("Lighting driver is closing");}
    void apply(SceneTransaction transaction){live();pending.add(transaction);}
    Future<Packet> prepare(RenderFrameRequest request,NativeLightingPlan requested,
            NativeLightingPublication attributes,List<SparseLightSource> blocks,List<SparseLightSource> dynamic,
            BlockLightIndex.SectionRange receiverRange,Duration timeout) {
        live();
        if(current!=null||retiring!=null)throw new IllegalStateException("Previous lighting frame still owned by producer");
        var transactions=List.copyOf(pending);pending.clear();
        Thread consumer=Thread.currentThread();
        current=owner.submit(()->{
            long started=ComponentTiming.start();
            if(renderer==null){
                renderer=RtxptRenderers.openNativeLighting(TerrainRenderer.configuration(),requested);
                lighting=renderer.extension(NativeLightingControl.class).orElseThrow();
                sparse=renderer.extension(SparseLightingControl.class).orElseThrow();
                lighting.lightingReconstruction(NativeLightingReconstruction.NONE);plan=requested;
                if(slowFrames!=null)slowFrames.initialize(renderer);
            } else if(!requested.equals(plan)){lighting.nativeLightingPlan(requested);plan=requested;}
            SceneTransaction combined=null;
            // Terrain emits at most one transaction per submitted frame. Apply earlier
            // queued mutations first if preparation was cancelled before submission.
            for(int i=0;i<transactions.size();i++){
                var transaction=transactions.get(i);
                if(i+1==transactions.size())combined=transaction;
                else {
                    revision=renderer.apply(transaction).acceptedSceneRevision();
                    if(transaction.reset())sources.reset();
                }
            }
            var accepted=sources.apply(sparse,combined,revision,blocks,dynamic,receiverRange);
            if(accepted!=null)revision=accepted.revision();
            if(attributes!=null)lighting.publishLightingAttributes(attributes);
            var actual=request.toBuilder().minimumSceneRevision(revision).build();
            ComponentTiming.end("api.sceneAndAttributes",started);
            long deadline=System.nanoTime()+timeout.toNanos();
            Renderer.FrameSubmissionResult submission;
            long admissionStarted=ComponentTiming.start();
            while(true){
                long submitBegin=slowFrames==null?0:System.nanoTime();
                var attempt=renderer.trySubmit(actual);
                long submitEnd=slowFrames==null?0:System.nanoTime();
                ComponentTiming.count("delivery.admissionAttempts",1);
                if(slowFrames!=null&&attempt instanceof Renderer.FrameSubmitted value)
                    slowFrames.submitted(value.submission(),submitBegin,submitEnd);
                if(attempt instanceof Renderer.FrameSubmitted value){submission=value.submission();break;}
                pause(deadline);
            }
            ComponentTiming.end("api.traceSubmit",admissionStarted);
            long completionStarted=ComponentTiming.start();
            while(true){
                var packet=lighting.acquireLightingFrame();ComponentTiming.count("delivery.completionPolls",1);
                if(packet.isPresent()){
                    var lease=packet.get();
                    try{
                        var frame=lease.frame();
                        if(frame.sequence()!=submission.frameSequence()||frame.sceneRevision()!=submission.scheduledSceneRevision()
                                ||frame.width()!=requested.width()||frame.height()!=requested.height()
                                ||!frame.clock().equals(actual.clock())
                                ||attributes!=null&&frame.attributeGeneration()!=attributes.generation())
                            throw new IllegalStateException("RTXPT lighting sequence/revision/extent/clock/attributes mismatch");
                        var result=new Packet(actual,lease);
                        lease.transferTo(consumer);
                        ComponentTiming.end("api.traceAcquire",completionStarted);
                        return result;
                    }catch(RuntimeException|Error failure){lease.close();throw failure;}
                }
                pause(deadline);
            }
        });
        return current;
    }
    Packet complete(Future<Packet> future){
        if(future!=current)throw new IllegalStateException("Lighting producer task changed");
        try{return await(future);}finally{current=null;}
    }
    Packet retire(){
        if(retiring==null&&current!=null)retiring=complete(current);
        var packet=retiring;
        if(packet!=null){
            // Native release may reject a stopped or failing session. Keep the exact
            // consumer-owned lease reachable until that release actually succeeds.
            packet.lease().close();retiring=null;
        }
        return packet;
    }
    private static <T> T await(Future<T> future){
        boolean interrupted=false;
        try{
            // Keep ownership recoverable on interruption; never abandon a live native lease.
            while(true)try{return future.get();}catch(InterruptedException e){interrupted=true;}
        }catch(ExecutionException e){
            if(e.getCause() instanceof RuntimeException failure)throw failure;
            if(e.getCause() instanceof Error failure)throw failure;
            throw new IllegalStateException("RTXPT owner failed",e.getCause());
        }finally{if(interrupted)Thread.currentThread().interrupt();}
    }
    private static void pause(long deadline){
        if(Thread.currentThread().isInterrupted())throw new IllegalStateException("RTXPT producer interrupted");
        if(System.nanoTime()>=deadline)throw new IllegalStateException("RTXPT lighting delivery timed out");
        LockSupport.parkNanos(50_000);
    }
    /** Explicit local investigation only: -Dmcvulkanrt.nativeSlowFrames=true.
     * All access and polls stay on the native owner; normal production never creates this object. */
    private static final class SlowFrameDiagnostics {
        private final Path output=Path.of(System.getProperty("mcvulkanrt.nativeSlowFrameDirectory",
                "build/acceptance/api8-current-diagnostic/native-slow-frames"));
        private final long thresholdNanos=Duration.ofMillis(Math.max(1,Long.getLong("mcvulkanrt.nativeSlowFrameMillis",100))).toNanos();
        private final int limit=Math.max(1,Integer.getInteger("mcvulkanrt.nativeSlowFrameLimit",64));
        private RtxptDiagnosticAccess access;
        private RtxptDiagnostics.Monitor javaMonitor;
        private RtxptDiagnostics.NativeMonitor nativeMonitor;
        private int captures;
        private boolean failed;
        void initialize(Renderer renderer) {
            access=renderer.extension(RtxptDiagnosticAccess.class).orElseThrow();
            access.diagnosticLevel(RtxptDiagnostics.Level.DEEP);
            javaMonitor=access.diagnosticMonitor();
        }
        void submitted(Renderer.FrameSubmissionResult submission,long begin,long end) {
            if(failed||captures>=limit)return;
            try {
                // The native handle exists only after the first successful submit. Acquiring a
                // monitor starts at its current cursor, so that first native frame is unavailable.
                boolean nativeReady=nativeMonitor!=null;
                if(!nativeReady)nativeMonitor=access.nativeDiagnosticMonitor();
                if(end-begin<thresholdNanos)return;
                long captureBegin=System.nanoTime();
                var javaSnapshot=javaMonitor.poll();
                var nativeSnapshot=nativeMonitor.poll();
                Files.createDirectories(output);
                if(captures==0)Files.writeString(output.resolve("capture-notes.txt"),
                    "Opt-in DEEP diagnostics; threshold_ns="+thresholdNanos+"; capture_limit="+limit+"\n"
                    +"Snapshots are polled only after a successful slow submit returns, except initial monitor acquisition.\n"
                    +"Snapshots may include earlier frames: join by sequence and scene_revision, not poll_sequence alone.\n"
                    +"Native and Java monotonic clocks are not calibrated to each other. Use each clock only within its own domain.\n"
                    +"Native monitor acquisition skips existing events; first native frame is marked unavailable.\n"
                    +"Bounded recorder loss and native scope flags are exported without filtering.\n"
                    +"Disk export is after submit timing; it adds diagnostic frame overhead. This run is for attribution, not baseline FPS.\n",
                    StandardCharsets.UTF_8,StandardOpenOption.CREATE,StandardOpenOption.TRUNCATE_EXISTING);
                long sequence=submission.frameSequence(),revision=submission.scheduledSceneRevision();
                var javaRows=new StringBuilder();
                for(var event:javaSnapshot.events())javaRows.append(sequence).append(',').append(event.ordinal()).append(',')
                    .append(event.sequence()).append(',').append(event.sceneRevision()).append(',').append(event.stage()).append(',')
                    .append(event.beginNanos()).append(',').append(event.durationNanos()).append(',').append(event.items()).append(',')
                    .append(event.bytes()).append(',').append(event.failed()).append('\n');
                var nativeRows=new StringBuilder();
                for(var event:nativeSnapshot.events())nativeRows.append(sequence).append(',').append(nativeSnapshot.generation()).append(',')
                    .append(event.ordinal()).append(',').append(event.sequence()).append(',').append(event.sceneRevision()).append(',')
                    .append(event.thread()).append(',').append(event.scopeId()).append(',').append(event.parentScopeId()).append(',')
                    .append(event.stage()).append(',').append(event.beginNanos()).append(',').append(event.inclusiveNanos()).append(',')
                    .append(event.selfNanos()).append(',').append(event.threadCpuNanos()).append(',').append(event.threadCpuSelfNanos()).append(',')
                    .append(event.items()).append(',').append(event.bytes()).append(',').append(event.flags()).append(',').append(event.tasks()).append('\n');
                append("java-events.csv","poll_sequence,ordinal,sequence,scene_revision,stage,begin_ns,duration_ns,items,bytes,failed",javaRows.toString());
                append("native-events.csv","poll_sequence,generation,ordinal,sequence,scene_revision,thread_id,scope_id,parent_scope_id,stage,begin_ns,inclusive_ns,self_ns,thread_cpu_ns,thread_cpu_self_ns,items,bytes,flags,tasks",nativeRows.toString());
                append("slow-frames.csv","sequence,scene_revision,submit_begin_ns,submit_end_ns,submit_ns,wall_time,native_frame_available,java_lost_events,native_lost_events,native_generation,native_next_ordinal,java_events,native_events,capture_before_frame_row_ns",
                    sequence+","+revision+","+begin+","+end+","+(end-begin)+","+java.time.Instant.now()+","+nativeReady+","+javaSnapshot.lostEvents()+","+nativeSnapshot.lostEvents()+","+nativeSnapshot.generation()+","+nativeSnapshot.nextOrdinal()+","+javaSnapshot.events().size()+","+nativeSnapshot.events().size()+","+(System.nanoTime()-captureBegin)+"\n");
                captures++;
            } catch(java.io.IOException|RuntimeException failure) {
                failed=true;
                top.ceroxe.mcvulkanrt.MCVulkanRTClient.LOG.warn("Native slow-frame diagnostic export stopped",failure);
            }
        }
        private void append(String file,String header,String rows)throws java.io.IOException {
            Path path=output.resolve(file);
            if(!Files.exists(path))Files.writeString(path,header+"\n",StandardCharsets.UTF_8,StandardOpenOption.CREATE_NEW);
            if(!rows.isEmpty())Files.writeString(path,rows,StandardCharsets.UTF_8,StandardOpenOption.APPEND);
        }
    }
    @Override public void close(){
        if(closed)return;
        closing=true;
        Throwable failure=null;
        try{retire();}catch(RuntimeException|Error e){failure=e;}
        try{
            await(owner.submit(()->{if(renderer!=null)renderer.close();return null;}));
            renderer=null;closed=true;
        }
        catch(RuntimeException|Error e){if(failure==null)failure=e;else failure.addSuppressed(e);}
        finally{
            // A live imported consumer can legitimately prevent API shutdown.
            // Keep its owner available so completion can retire and close retry.
            if(closed){owner.shutdown();pending.clear();sources.reset();}
        }
        if(failure instanceof RuntimeException e)throw e;
        if(failure instanceof Error e)throw e;
    }
}
