package top.ceroxe.mcvulkanrt.diagnostics;

import java.lang.management.ManagementFactory;
import java.nio.file.*;
import java.io.*;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.locks.LockSupport;
import top.ceroxe.mcvulkanrt.MCVulkanRTClient;
import top.ceroxe.rt.renderer.api.*;
import top.ceroxe.rt.renderer.rtxpt.RtxptAccess;
import top.ceroxe.rt.renderer.rtxpt.RtxptDiagnostics;

/** Sampled render-thread scopes. Fixed storage, no locks, IO, sorting or allocations on a sampled frame. */
public final class RenderCosts {
    public enum Stage {
        FRAME, FRAME_LIMITER, GAME_RENDER, LEVEL_RENDER, HAND_RENDER, SELECTION, FEATURE_CAPTURE,
        BRIDGE, MEDIUM_CAPTURE, WORLD_RT, HAND_RT, RETIRE, RENDERER_READY, ATLAS,
        PRESENT_PREPARE, SCENE_SYNC, TERRAIN_SYNC, MESH_CONVERT, FEATURE_SYNC,
        MEDIUM_SYNC, HAND_SYNC, ATLAS_PUBLISH, SCENE_APPLY, OPTIONS,
        BLOCK_LIGHTS, LIGHT_PACK, DYNAMIC_LIGHTS, SURFACE_DATA, REUSE_CHECK,
        REQUEST_BUILD, ADMISSION, GPU_WAIT, COPY_COMPOSITE, MASK_PREPARE,
        EXTERNAL_COPY, IMAGE_IMPORT, NATIVE_COPY, COMPOSITE_DRAW, CPU_UPLOAD,
        DIAGNOSTIC_STATE, BACKGROUND_CAPTURE, RTXPT_SUBMIT, RTXPT_SCENE_EXPORT, RTXPT_NATIVE_FRAME, RTXPT_TRANSFORMS,
        GL_READY_ENQUEUE, GL_COMPLETION_SIGNAL, GL_FLUSH, GL_RETIRE_WAIT, API_JOIN, API_DISPATCH
    }
    public static final boolean AVAILABLE = Boolean.parseBoolean(System.getProperty("mcvulkanrt.costDiagnostics", "true"));
    public enum Level { SUMMARY, DEEP }
    private static volatile Level level = Level.valueOf(System.getProperty("mcvulkanrt.costLevel", "summary").toUpperCase(Locale.ROOT));
    private static volatile Level requestedLevel = level;
    private static volatile boolean requestedEnabled = AVAILABLE;
    private static final int STRIDE = Math.max(1, Integer.getInteger("mcvulkanrt.costSampleStride", 16));
    private static final int COUNT = Stage.values().length, CAPACITY = 256;
    private static final Scope NOOP = new Scope(-1);
    private static final Scope[] STACK = new Scope[64];
    private static final Row[] RING = new Row[CAPACITY];
    private static final long[] inclusive = new long[COUNT], exclusive = new long[COUNT], calls = new long[COUNT];
    private static final String[] GPU_NAMES = {"frame-command-stream", "native-world-and-rt", "D3D12-to-GL-wait-and-copy", "native-color-copy", "composite-draw", "RTXPT-command-range", "native-sky-copy"};
    public record NativeSnapshot(long session,long sequence,long revision,RtxptDiagnostics.Snapshot cpu,
            RtxptDiagnostics.GpuSnapshot gpu,NativeLightingControl.WorkStatistics work,
            NativeLightingControl.StatisticsCollection collection,NativeLightingControl.AttributeUpdateStatistics attributes,
            SparseLightingControl.UpdateStatus sources,NativeLightingControl.ReconstructionState reconstruction,
            NativeLightingControl.Execution execution,RtxptAccess.PreparationStatistics preparation,
            RtxptAccess.NativePreparationStatistics nativePreparation,RtxptAccess.DynamicResourceStatistics resources,
            RtxptAccess.SubmitStages submitStages,RtxptAccess.RetainedUpdateTimings retainedUpdates,RtxptAccess.ResourceMaintenance maintenance,
            RtxptAccess.ResourcePressure pressure,RtxptAccess.ResourceArenaStatistics arena,
            SpatialLightingDiagnostics.Snapshot spatial,RtxptDiagnostics.UploadMemory uploadMemory,long gpuMissedScopes) {}
    private record ProtocolSource(long session,RtxptDiagnostics.ProtocolMonitor monitor,RtxptDiagnostics.Monitor cpu) {}
    private static volatile ProtocolSource protocolSource;
    /** Session identity copied into scene-update rows so they can be joined without guessing from revision. */
    private static volatile long sceneSession = -1;
    public static void sceneSession(long session){sceneSession=session;}
    private static long submissionSequence;
    /** Explicit join identity for the current host frame, independent of scene revision. */
    public static void submission(long sequence){if(sampled())submissionSequence=sequence;}
    private static volatile long activeFrameStarted;
    public static void protocolMonitor(long session,RtxptDiagnostics.ProtocolMonitor monitor){
        var previous=protocolSource;
        protocolSource=new ProtocolSource(session,monitor,previous!=null&&previous.session()==session?previous.cpu():null);
        sceneSession=session;
    }
    public static void nativeMonitor(long session,RtxptDiagnostics.Monitor monitor){
        if(!enabled)return;
        if(writerThread==null)startWriter();
        var previous=protocolSource;
        protocolSource=new ProtocolSource(session,previous!=null&&previous.session()==session?previous.monitor():null,monitor);
        sceneSession=session;
    }
    public static void clearProtocolMonitor(long session){var source=protocolSource;if(source!=null&&source.session()==session){protocolSource=null;sceneSession=-1;}}
    private static volatile long nativeQueued,nativeConsumed;
    public static void nativeSnapshot(long session,long sequence,long revision,RtxptDiagnostics.Snapshot cpu,
            RtxptDiagnostics.GpuSnapshot gpu,NativeLightingControl.WorkStatistics work,
            NativeLightingControl.StatisticsCollection collection,NativeLightingControl.AttributeUpdateStatistics attributes,
            SparseLightingControl.UpdateStatus sources,NativeLightingControl.ReconstructionState reconstruction,
            NativeLightingControl.Execution execution,RtxptAccess.PreparationStatistics preparation,
            RtxptAccess.NativePreparationStatistics nativePreparation,RtxptAccess.DynamicResourceStatistics resources,
            RtxptAccess.SubmitStages submitStages,RtxptAccess.RetainedUpdateTimings retainedUpdates,RtxptAccess.ResourceMaintenance maintenance,
            RtxptAccess.ResourcePressure pressure,RtxptAccess.ResourceArenaStatistics arena,
            SpatialLightingDiagnostics.Snapshot spatial) {
        if(!enabled)return;
        nativeSnapshot(new NativeSnapshot(session,sequence,revision,cpu,gpu,work,collection,attributes,sources,reconstruction,execution,preparation,nativePreparation,resources,submitStages,retainedUpdates,maintenance,pressure,arena,spatial,null,-1));
    }
    public static void nativeSnapshot(NativeSnapshot snapshot) {
        nativeSnapshot(snapshot,null);
    }
    /** Monitor snapshots are thread-safe; decode their bounded event trees on the writer. */
    public static void nativeSnapshot(NativeSnapshot snapshot,RtxptDiagnostics.Monitor monitor) {
        if(!enabled)return;
        if(writerThread==null)startWriter();
        long w=written;if(w-consumed>=CAPACITY || nativeQueued-nativeConsumed>=4){drop(3);return;}
        var row=RING[(int)(w%CAPACITY)];row.clear();row.kind=3;
        row.nativeSnapshot=snapshot;row.nativeMonitor=monitor;
        nativeQueued++;publish(w);
    }
    private static volatile String[] ranking = new String[0];
    private static long providerSamples, providerTotal;
    public static String[] ranking() { return ranking.clone(); }
    public static boolean deep() { return enabled && level == Level.DEEP; }
    public static Level level() { return level; }
    public static void level(Level value) { requestedLevel = Objects.requireNonNull(value); }
    /** Nonoverlapping child intervals measured by the pinned provider. */
    public static void providerStage(Stage stage, long nanos, long count) {
        if (!sampled() || count <= 0) return;
        int index = stage.ordinal();
        inclusive[index] += nanos; exclusive[index] += nanos; calls[index] += count;
        if (depth > 0) STACK[depth-1].children += nanos;
    }
    public static void providerGpu(top.ceroxe.rt.renderer.api.RendererDiagnostics.FrameGpuTiming timing) {
        if (!enabled || !timing.enabled() || timing.completedSamples() == 0) return;
        long count = timing.completedSamples(), total = timing.averageTotalNanos() * count;
        if (count > providerSamples && total >= providerTotal) gpu(frame,5,total-providerTotal,count-providerSamples);
        providerSamples = count; providerTotal = total;
    }
    public static void resetProviderGpu() { providerSamples=providerTotal=0; }
    /** One bounded metadata row per accepted transaction; no file IO on the render thread. */
    private static void enqueueUpdate(long sequence,long revision,top.ceroxe.rt.renderer.api.SceneTransaction tx) {
        if(!enabled) return;
        if(writerThread==null) startWriter();
        long w=written;if(w-consumed>=CAPACITY) {drop(2);return;}
        var row=RING[(int)(w%CAPACITY)];row.clear();row.kind=2;row.session=sceneSession;row.frame=sequence;row.revision=revision;
        row.environment=false;row.reset=tx!=null&&tx.reset();
        row.meshEdits=tx==null?0:tx.upserts().meshes().size();row.textureEdits=tx==null?0:tx.upserts().textures().size();
        row.materialEdits=tx==null?0:tx.upserts().materials().size();row.lightEdits=tx==null?0:tx.upserts().lights().size();
        row.instanceEdits=tx==null?0:tx.upserts().instances().size();
        if(tx!=null)for(var mesh:tx.upserts().meshes()){
            row.meshVertices+=mesh.vertexCount();row.meshTriangles+=mesh.triangleCount();
            if(mesh.normals().hasRemaining())row.normalMeshes++;
            if(mesh.tangents().hasRemaining())row.tangentMeshes++;
        }
        row.removals=tx==null?0:tx.removals().meshIds().remaining()+tx.removals().instanceIds().remaining()
                +tx.removals().textureIds().remaining()+tx.removals().materialIds().remaining()+tx.removals().lightIds().remaining();
        publish(w);
    }
    private static volatile long written, consumed, dropped, scopeViolations;
    private static volatile long highWater;
    private static final long[] droppedKinds=new long[4];
    private static void drop(int kind){droppedKinds[kind]++;dropped++;}
    private static void publish(long position){
        highWater=Math.max(highWater,position+1-consumed);
        written=position+1;
        // Publish before waking: an unpark permit also covers enqueue racing the consumer's park.
        if(position==consumed)LockSupport.unpark(writerThread);
    }
    public static void sceneUpdate(long sequence,long revision,top.ceroxe.rt.renderer.api.SceneTransaction tx) {
        if(!enabled || tx==null) return;
        resourceChanged |= tx.reset() || !tx.upserts().meshes().isEmpty() || !tx.upserts().textures().isEmpty()
                || !tx.upserts().materials().isEmpty() || tx.removals().meshIds().hasRemaining()
                || tx.removals().textureIds().hasRemaining() || tx.removals().materialIds().hasRemaining();
        enqueueUpdate(sequence,revision,tx);
        // Resource identity details use bounded rolling JFR storage in deep mode.
        if(!deep()) return;
        for(var mesh:tx.upserts().meshes()) ResourceChange.record(sequence,revision,"mesh",mesh.id(),false);
        for(var texture:tx.upserts().textures()) ResourceChange.record(sequence,revision,"texture",texture.id(),false);
        for(var material:tx.upserts().materials()) ResourceChange.record(sequence,revision,"material",material.id(),false);
        for(var light:tx.upserts().lights()) ResourceChange.record(sequence,revision,"light",light.id(),false);
        for(var instance:tx.upserts().instances()) ResourceChange.record(sequence,revision,"instance",instance.id(),false);
        var removals=tx.removals();
        recordRemovals(sequence,revision,"mesh",removals.meshIds());recordRemovals(sequence,revision,"texture",removals.textureIds());
        recordRemovals(sequence,revision,"material",removals.materialIds());recordRemovals(sequence,revision,"light",removals.lightIds());
        recordRemovals(sequence,revision,"instance",removals.instanceIds());
    }
    private static void recordRemovals(long sequence,long revision,String type,java.nio.LongBuffer ids) {
        for(int i=ids.position();i<ids.limit();i++) ResourceChange.record(sequence,revision,type,ids.get(i),true);
    }
    private static volatile boolean enabled = AVAILABLE, stopping;
    private static volatile Thread writerThread;
    private static volatile Thread owner;
    private static int depth, reasonMask, rtCalls, traceCalls, reuseCalls, sections, resident, features, imports, pendingLeases;
    private static volatile long frame;
    private static long previous, frameInterval, frameStart, threadStart, revision, mediumRevision;
    private static long overheadNanos, admissionPolls, completionPolls, pauses, spinNanos, parkNanos;
    private static boolean sampling;
    private static boolean resourceChanged;
    private static long ownerQueued,ownerStarted,ownerCompleted,ownerCpu,ownerThread,ownerApply;
    /** Parallel API work is separate evidence; it is never added to render-thread self time. */
    public static void ownerWork(long queued,long started,long completed,long cpu,long thread,long apply) {
        if(!sampled())return;
        ownerQueued=queued;ownerStarted=started;ownerCompleted=completed;ownerCpu=cpu;ownerThread=thread;ownerApply=apply;
    }
    private static java.lang.management.ThreadMXBean threads;
    private static Path directory;
    static {
        for (int i=0;i<STACK.length;i++) STACK[i]=new Scope(i);
        for (int i=0;i<RING.length;i++) RING[i]=new Row();
    }
    private RenderCosts() {}
    public static boolean sampled() {return enabled && sampling && Thread.currentThread()==owner;}
    /** Changes take effect at the next complete frame boundary, so open scopes remain balanced. */
    public static void enabled(boolean value) {requestedEnabled=AVAILABLE&&value;}
    public static boolean enabled() {return enabled;}
    public static Path directory() {return directory;}
    public static long frameNumber() {return frame;}
    public static void beginFrame() {
        if (!AVAILABLE) return;
        applyControl();
        if (!enabled) { sampling=false; return; }
        if(net.minecraft.client.Minecraft.getInstance().level==null) {sampling=false;previous=0;return;}
        owner=Thread.currentThread();
        long now=System.nanoTime();frameInterval=previous==0?0:now-previous;previous=now;
        frame++;
        activeFrameStarted=now;
        sampling=level==Level.DEEP || frame%STRIDE==0;
        if (!sampling) return;
        if (writerThread==null) startWriter();
        Arrays.fill(inclusive,0);Arrays.fill(exclusive,0);Arrays.fill(calls,0);
        reasonMask=rtCalls=traceCalls=reuseCalls=sections=resident=features=imports=pendingLeases=0;
        revision=mediumRevision=admissionPolls=completionPolls=pauses=spinNanos=parkNanos=overheadNanos=0;
        depth=0;frameStart=System.nanoTime();threadStart=threadCpu();
        resourceChanged=false;submissionSequence=0;ownerQueued=ownerStarted=ownerCompleted=ownerCpu=ownerThread=ownerApply=0;
        begin(Stage.FRAME);
    }
    private static void applyControl() {
        if (requestedEnabled == enabled && requestedLevel == level) return;
        enabled = false; sampling = false; depth = 0;activeFrameStarted=0;
        CostRecording.close(); GlCosts.close(); finish();
        if (writerThread != null && writerThread.isAlive()) return;
        writerThread = null; stopping = false; written = consumed = nativeQueued = nativeConsumed = 0;
        dropped=scopeViolations=highWater=0;Arrays.fill(droppedKinds,0);
        ranking = new String[0]; resetProviderGpu();
        level = requestedLevel; enabled = requestedEnabled;
        if (enabled) { startWriter(); CostRecording.start(); }
        MCVulkanRTClient.LOG.info("RENDER_COST_CONTROL: enabled={}, level={}; applies to CSV/JFR/GL and live RTXPT diagnostic controls",enabled,level);
    }
    public static Scope begin(Stage stage) {
        if (!sampled()) return NOOP;
        long before=System.nanoTime();
        if(depth==STACK.length) {scopeViolations++;sampling=false;depth=0;return NOOP;}
        var scope=STACK[depth++];scope.stage=stage.ordinal();scope.children=0;scope.started=System.nanoTime();
        overheadNanos+=scope.started-before;
        return scope;
    }
    public static final class Scope implements AutoCloseable {
        private final int index;
        private int stage;
        private long started, children;
        private Scope(int index) {this.index=index;}
        @Override public void close() {
            if(index<0||!sampled()) return;
            long now=System.nanoTime();
            if(depth!=index+1) {scopeViolations++;sampling=false;depth=0;return;}
            long elapsed=now-started;
            inclusive[stage]+=elapsed;exclusive[stage]+=Math.max(0,elapsed-children);calls[stage]++;
            if(--depth>0) STACK[depth-1].children+=elapsed;
            overheadNanos+=System.nanoTime()-now;
        }
    }
    public static void state(int selected,int retained,int parts,long sceneRevision,long mediaRevision) {
        if(!sampled()) return;
        sections=selected;resident=retained;features=parts;revision=sceneRevision;mediumRevision=mediaRevision;
    }
    public static void reuse(int reasons,boolean reused,boolean hand,long scene,long medium) {
        if(!sampled()) return;
        rtCalls++;reasonMask|=reasons;if(reused) reuseCalls++;else traceCalls++;
        var e=new ReuseDecision();
        if(e.isEnabled()) {e.frame=frame;e.hand=hand;e.reused=reused;e.reasonBits=reasons;e.sceneRevision=scene;e.mediumRevision=medium;e.commit();}
    }
    public static void imports(int images,int leases) {if(sampled()) {imports=images;pendingLeases=leases;}}
    public static void admissionPoll() {if(sampled()) admissionPolls++;}
    public static void completionPoll() {if(sampled()) completionPolls++;}
    public static void pause(long nanos,boolean spin) {if(sampled()) {pauses++;if(spin) spinNanos+=nanos;else parkNanos+=nanos;}}
    /** Asynchronous GPU results; never read a query before GL reports availability. */
    public static void gpu(long sourceFrame,int stage,long nanos) {
        gpu(sourceFrame,stage,nanos,1);
    }
    private static void gpu(long sourceFrame,int stage,long totalNanos,long samples) {
        if(!enabled) return;
        long w=written;if(w-consumed>=CAPACITY) {drop(1);return;}
        Row row=RING[(int)(w%CAPACITY)];row.clear();row.kind=1;row.frame=sourceFrame;row.gpuStage=stage;row.gpuDuration=totalNanos;row.gpuSamples=samples;
        publish(w);
    }
    public static void endFrame() {
        activeFrameStarted=0;
        if(!AVAILABLE||!sampling) return;
        if(depth!=1) {scopeViolations++;sampling=false;depth=0;return;}
        STACK[0].close();
        long w=written;
        if(w-consumed>=CAPACITY) {drop(0);sampling=false;return;}
        Row row=RING[(int)(w%CAPACITY)];row.clear();
        row.frame=frame;row.session=sceneSession;row.submission=submissionSequence;row.started=frameStart;row.elapsed=System.nanoTime()-frameStart;row.interval=frameInterval;row.cpu=Math.max(0,threadCpu()-threadStart);
        row.reset=resourceChanged;
        row.mode=top.ceroxe.mcvulkanrt.RenderStatus.current().mode();
        System.arraycopy(inclusive,0,row.inclusive,0,COUNT);System.arraycopy(exclusive,0,row.exclusive,0,COUNT);System.arraycopy(calls,0,row.calls,0,COUNT);
        row.reasons=reasonMask;row.rt=rtCalls;row.traces=traceCalls;row.reuses=reuseCalls;row.sections=sections;row.resident=resident;row.features=features;
        row.revision=revision;row.mediaRevision=mediumRevision;row.imports=imports;row.pending=pendingLeases;
        row.admission=admissionPolls;row.completion=completionPolls;row.pauses=pauses;row.spin=spinNanos;row.park=parkNanos;
        row.overhead=overheadNanos;row.heap=Runtime.getRuntime().totalMemory()-Runtime.getRuntime().freeMemory();
        row.ownerQueued=ownerQueued;row.ownerStarted=ownerStarted;row.ownerCompleted=ownerCompleted;row.ownerCpu=ownerCpu;row.ownerThread=ownerThread;row.ownerApply=ownerApply;
        publish(w);sampling=false;
    }
    private static long threadCpu() {return threads!=null&&threads.isCurrentThreadCpuTimeSupported()?threads.getCurrentThreadCpuTime():0;}
    private static synchronized void startWriter() {
        if(writerThread!=null) return;
        threads=ManagementFactory.getThreadMXBean();
        if(threads.isThreadCpuTimeSupported()&&!threads.isThreadCpuTimeEnabled()) threads.setThreadCpuTimeEnabled(true);
        if (rootDirectory == null) rootDirectory=Path.of(System.getProperty("mcvulkanrt.costDiagnosticDir","diagnostics/render-cost/"+LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")))).toAbsolutePath();
        directory=writerSessions++==0 ? rootDirectory : rootDirectory.resolve("part-"+writerSessions);
        System.setProperty("mcvulkanrt.costDiagnosticDir",directory.toString());
        writerThread=new Thread(RenderCosts::writeLoop,"MCVulkanRT-cost-writer");writerThread.setDaemon(true);writerThread.start();
        if(writerSessions==1) Runtime.getRuntime().addShutdownHook(new Thread(RenderCosts::finish,"MCVulkanRT-cost-flush"));
        MCVulkanRTClient.LOG.info("RENDER_COST_DIAGNOSTICS: path={}, level={}, CPU sample stride={}, bounded rows={}",directory,level,level==Level.DEEP?1:STRIDE,CAPACITY);
    }
    private static Path rootDirectory;
    private static int writerSessions;
    public static void finish() {
        if(!AVAILABLE||writerThread==null) return;
        stopping=true;LockSupport.unpark(writerThread);
        if(Thread.currentThread()!=writerThread) try {writerThread.join(5000);} catch(InterruptedException e) {Thread.currentThread().interrupt();}
    }
    private static RotatingCsv csv(Path file) throws IOException {
        return new RotatingCsv(file,Math.clamp(Long.getLong("mcvulkanrt.costCsvMiB",8),1,64)*1024*1024,
                Math.clamp(Integer.getInteger("mcvulkanrt.costCsvSegments",4),1,16));
    }
    /** Independent observation must never wait behind the MC CSV/report consumer. */
    private static final class FlightWorker implements AutoCloseable {
        private volatile boolean closed;
        private final Thread thread;
        FlightWorker(Path folder){
            thread=new Thread(()->{
                try(var protocol=new ProtocolFlightRecorder(folder);var cpu=new NativeFlightRecorder(folder)){
                    while(!closed&&!stopping&&enabled){
                        var source=protocolSource;
                        protocol.poll(source==null?0:source.session(),source==null?null:source.monitor(),frame,activeFrameStarted,owner);
                        cpu.poll(source==null?0:source.session(),source==null?null:source.cpu(),frame);
                        LockSupport.parkNanos(100_000_000L);
                    }
                }catch(IOException failure){MCVulkanRTClient.LOG.error("Independent flight recording failed",failure);}
            },"MCVulkanRT-flight-writer");
            thread.setDaemon(true);thread.start();
        }
        @Override public void close(){
            closed=true;LockSupport.unpark(thread);
            try{thread.join(5000);}catch(InterruptedException e){Thread.currentThread().interrupt();}
        }
    }
    private static void writeLoop() {
        long[] totals=new long[COUNT],self=new long[COUNT],counts=new long[COUNT],max=new long[COUNT];
        long[] gpuTotal=new long[GPU_NAMES.length],gpuCount=new long[GPU_NAMES.length];
        long samples=0,totalFrames=0,lastReport=0;
        String[] phaseNames={"startup","update","steady","waiting","native","fallback"};
        long[][] phaseInclusive=new long[phaseNames.length][COUNT],phaseSelf=new long[phaseNames.length][COUNT],phaseCalls=new long[phaseNames.length][COUNT],phaseMax=new long[phaseNames.length][COUNT];
        long[] phaseSamples=new long[phaseNames.length],phaseElapsed=new long[phaseNames.length];
        var latency = new LatencyWindow[COUNT];for(int i=0;i<COUNT;i++) latency[i]=new LatencyWindow(2048);
        try {
            Files.createDirectories(directory);
            var baseline=System.getenv("MCVULKANRT_GPU_BASELINE");
            if(baseline!=null && !baseline.isBlank()) {
                var source=Path.of(baseline);
                Files.copy(source,directory.resolve("gpu-baseline.json"),StandardCopyOption.REPLACE_EXISTING);
                var csv=source.resolveSibling(source.getFileName().toString().replaceFirst("\\.json$",".csv"));
                if(Files.isRegularFile(csv)) Files.copy(csv,directory.resolve("gpu-baseline.csv"),StandardCopyOption.REPLACE_EXISTING);
            }
            try(var out=csv(directory.resolve("frames.csv"));var stages=csv(directory.resolve("cpu-stages.csv"));var gpu=csv(directory.resolve("gpu-stages.csv"));var edits=csv(directory.resolve("scene-updates.csv"));var health=csv(directory.resolve("queue-health.csv"));var nativeWriter=new NativeDiagnosticWriter(directory);var flight=new FlightWorker(directory)) {
                out.write("frame,wall_ns,thread_cpu_ns,previous_interval_ns,reuse_reason_bits,rt_calls,traces,reuses,selected_sections,resident_meshes,feature_parts,scene_revision,medium_revision,external_images,pending_leases,admission_polls,completion_polls,pause_calls,spin_ns,park_ns,bookkeeping_ns,heap_bytes,route_mode,phase,session,submission,start_java_ns,owner_queued_java_ns,owner_started_java_ns,owner_completed_java_ns,owner_thread_cpu_ns,owner_thread_id,owner_scene_apply_ns\n");
                stages.write("frame,stage,inclusive_ns,self_ns,calls\n");gpu.write("delivery_frame,stage,mean_gpu_ns,completed_samples\n");
                edits.write("session,submission,revision,environment_changed,reset,mesh_upserts,texture_upserts,material_upserts,light_upserts,instance_upserts,removals,mesh_vertices,mesh_triangles,normal_meshes,tangent_meshes\n");
                health.write("consumed,published,depth,high_water,capacity,dropped_frame,dropped_gpu,dropped_scene,dropped_native\n");
                while(!stopping||consumed<written) {
                    long c=consumed;
                    if(c>=written) {LockSupport.parkNanos(100_000_000);continue;}
                    Row r=RING[(int)(c%CAPACITY)];
                    if(r.kind==1) {gpu.write(r.frame+","+GPU_NAMES[r.gpuStage]+","+r.gpuDuration/r.gpuSamples+","+r.gpuSamples+"\n");gpuTotal[r.gpuStage]+=r.gpuDuration;gpuCount[r.gpuStage]+=r.gpuSamples;}
                    else if(r.kind==3){nativeWriter.write(r.nativeSnapshot,r.nativeMonitor);nativeConsumed++;}
                    else if(r.kind==2) edits.write(r.session+","+r.frame+","+r.revision+","+r.environment+","+r.reset+","+r.meshEdits+","+r.textureEdits+","+r.materialEdits+","+r.lightEdits+","+r.instanceEdits+","+r.removals+","+r.meshVertices+","+r.meshTriangles+","+r.normalMeshes+","+r.tangentMeshes+"\n");
                    else {
                        samples++;totalFrames+=r.elapsed;
                        int phase=r.calls[Stage.RENDERER_READY.ordinal()]>0?0:
                                r.mode==top.ceroxe.mcvulkanrt.RenderStatus.Mode.DISABLED?4:
                                r.mode==top.ceroxe.mcvulkanrt.RenderStatus.Mode.FALLBACK?5:
                                r.mode!=top.ceroxe.mcvulkanrt.RenderStatus.Mode.ACTIVE||r.rt==0?3:r.reset?1:2;
                        phaseSamples[phase]++;phaseElapsed[phase]+=r.elapsed;
                        out.write(r.frame+","+r.elapsed+","+r.cpu+","+r.interval+","+r.reasons+","+r.rt+","+r.traces+","+r.reuses+","+r.sections+","+r.resident+","+r.features+","+r.revision+","+r.mediaRevision+","+r.imports+","+r.pending+","+r.admission+","+r.completion+","+r.pauses+","+r.spin+","+r.park+","+r.overhead+","+r.heap+","+r.mode+","+phaseNames[phase]+","+r.session+","+r.submission+","+r.started+","+r.ownerQueued+","+r.ownerStarted+","+r.ownerCompleted+","+r.ownerCpu+","+r.ownerThread+","+r.ownerApply+"\n");
                        for(int s=0;s<COUNT;s++) if(r.calls[s]>0) {
                            latency[s].add(r.inclusive[s]);
                            totals[s]+=r.inclusive[s];self[s]+=r.exclusive[s];counts[s]+=r.calls[s];max[s]=Math.max(max[s],r.inclusive[s]);
                            phaseInclusive[phase][s]+=r.inclusive[s];phaseSelf[phase][s]+=r.exclusive[s];phaseCalls[phase][s]+=r.calls[s];phaseMax[phase][s]=Math.max(phaseMax[phase][s],r.inclusive[s]);
                            stages.write(r.frame+","+Stage.values()[s]+","+r.inclusive[s]+","+r.exclusive[s]+","+r.calls[s]+"\n");
                        }
                    }
                    r.clear();consumed=c+1;
                    if(System.nanoTime()-lastReport>2_000_000_000L) {
                        writeHealth(health);out.flush();stages.flush();gpu.flush();edits.flush();nativeWriter.flush();writeReport("costs.md",samples,totalFrames,totals,self,counts,max,gpuTotal,gpuCount);writeLatency(latency);lastReport=System.nanoTime();
                    }
                }
                writeHealth(health);
                writeReport("costs.md",samples,totalFrames,totals,self,counts,max,gpuTotal,gpuCount);
                writeLatency(latency);
                for(int p=0;p<phaseNames.length;p++) writeReport("costs-"+phaseNames[p]+".md",phaseSamples[p],phaseElapsed[p],phaseInclusive[p],phaseSelf[p],phaseCalls[p],phaseMax[p],new long[GPU_NAMES.length],new long[GPU_NAMES.length]);
            }
        } catch(IOException failure) {MCVulkanRTClient.LOG.error("Render cost diagnostic output failed",failure);}
    }
    private static void writeHealth(RotatingCsv health)throws IOException{
        health.write(consumed+","+written+","+(written-consumed)+","+highWater+","+CAPACITY+","+droppedKinds[0]+","+droppedKinds[1]+","+droppedKinds[2]+","+droppedKinds[3]+"\n");health.flush();
    }
    private static void writeLatency(LatencyWindow[] latency) throws IOException {
        var text=new StringBuilder("# CPU latency\n\nP50/P95/P99 cover the last 2048 measured frames per scope; maximum and stall counts cover this recording segment. Deep mode measures every frame; summary mode is sampled. Inclusive scopes overlap.\n\n|Scope|Samples|P50 ms|P95 ms|P99 ms|Max ms|>50ms|>100ms|>1s|\n|---|---:|---:|---:|---:|---:|---:|---:|---:|\n");
        for(int i=0;i<COUNT;i++) if(latency[i].count()>0) text.append(latency[i].markdown(Stage.values()[i].name()));
        Files.writeString(directory.resolve("latency.md"),text);
    }
    private static void writeReport(String file,long samples,long total,long[] inclusive,long[] self,long[] calls,long[] max,long[] gpu,long[] gpuCount) throws IOException {
        var text=new StringBuilder("# Native-color RTXPT lighting cost measurements: ").append(file).append("\n\nCPU wall time includes waits. Inclusive rows overlap; self rows remove measured children. rtxpt-native-cpu.csv records actual API v5 thread CPU separately from wall time (-1 means unavailable), with session/sequence/revision/thread/scope links. rtxpt-submits.csv separates initial/update/resize/wait/steady submissions. rtxpt-lighting.csv records sparse updates, attributes, RR execution and asynchronous ray counters. Production RR uses the fused evaluator: source traversal and shadows remain unexpanded, not invented independent timings. The optional raw DEEP decomposition changes GPU scheduling and is not a production RR measurement. GPU spans overlap and cannot be added to CPU time. Provider GPU averages include startup work and are not current-frame shader times. Phase reports partition CPU samples only. scene-updates.csv records accepted transactions.\n\n");
        text.append("Sampled frames: ").append(samples).append("; dropped diagnostic rows: ").append(dropped).append("; invalid scope samples: ").append(scopeViolations).append("; sample stride: ").append(level==Level.DEEP?1:STRIDE).append(".\n\n");
        text.append("|CPU scope (sorted by self)|Mean self ms/frame|Mean inclusive ms/frame|Max inclusive ms|Calls|Self share|\n|---|---:|---:|---:|---:|---:|\n");
        Integer[] order=new Integer[COUNT];for(int i=0;i<COUNT;i++) order[i]=i;
        Arrays.sort(order,Comparator.comparingLong((Integer i)->self[i]).reversed());
        if(file.equals("costs.md")) ranking = Arrays.stream(order).filter(i -> calls[i] > 0).limit(3)
                .map(i -> String.format(Locale.ROOT,"%s %.2f ms",Stage.values()[i],self[i]/1e6/Math.max(1,samples))).toArray(String[]::new);
        for(int i:order) if(calls[i]>0) text.append(String.format(Locale.ROOT,"|%s|%.6f|%.6f|%.6f|%d|%.3f%%|%n",Stage.values()[i],self[i]/1e6/Math.max(1,samples),inclusive[i]/1e6/Math.max(1,samples),max[i]/1e6,calls[i],self[i]*100.0/Math.max(1,total)));
        text.append("\n|GPU timestamp span (GL / RTXPT)|Weighted mean ms|Completed samples|\n|---|---:|---:|\n");
        Integer[] gpuOrder=new Integer[gpu.length];for(int i=0;i<gpu.length;i++)gpuOrder[i]=i;
        Arrays.sort(gpuOrder,Comparator.comparingDouble((Integer i)->gpu[i]/(double)Math.max(1,gpuCount[i])).reversed());
        for(int i:gpuOrder) if(gpuCount[i]>0) text.append(String.format(Locale.ROOT,"|%s|%.6f|%d|%n",GPU_NAMES[i],gpu[i]/1e6/gpuCount[i],gpuCount[i]));
        text.append("\nFRAME_LIMITER measures Minecraft's explicit frame cap wait. Steady samples contain the active RT route; initialization/reset samples are separated where identified. No absolute-FPS claim is valid without an initial GPU-load baseline at or below 10%.\n");
        Files.writeString(directory.resolve(file),text);
    }
    private static final class Row {
        final long[] inclusive=new long[COUNT],exclusive=new long[COUNT],calls=new long[COUNT];
        int kind,gpuStage,reasons,rt,traces,reuses,sections,resident,features,imports,pending;
        long session,submission,started,frame,elapsed,cpu,interval,revision,mediaRevision,admission,completion,pauses,spin,park,overhead,heap,gpuDuration;
        long ownerQueued,ownerStarted,ownerCompleted,ownerCpu,ownerThread,ownerApply;
        long gpuSamples;
        int meshEdits,textureEdits,materialEdits,lightEdits,instanceEdits,removals,normalMeshes,tangentMeshes;
        long meshVertices,meshTriangles;
        boolean environment,reset;
        top.ceroxe.mcvulkanrt.RenderStatus.Mode mode;
        NativeSnapshot nativeSnapshot;
        RtxptDiagnostics.Monitor nativeMonitor;
        void clear() {kind=0;session=-1;nativeSnapshot=null;nativeMonitor=null;meshVertices=meshTriangles=0;normalMeshes=tangentMeshes=0;}
    }
    @jdk.jfr.Name("mcvulkanrt.ReuseDecision") @jdk.jfr.StackTrace(false)
    public static final class ReuseDecision extends jdk.jfr.Event {
        public long frame,sceneRevision,mediumRevision;
        public int reasonBits;
        public boolean hand,reused;
    }
    @jdk.jfr.Name("mcvulkanrt.ResourceChange") @jdk.jfr.StackTrace(false)
    public static final class ResourceChange extends jdk.jfr.Event {
        public long sequence,revision,identity;public String type;public boolean removal;
        static void record(long sequence,long revision,String type,long identity,boolean removal) {
            var event=new ResourceChange();if(!event.isEnabled()) return;
            event.sequence=sequence;event.revision=revision;event.type=type;event.identity=identity;event.removal=removal;event.commit();
        }
    }
}
