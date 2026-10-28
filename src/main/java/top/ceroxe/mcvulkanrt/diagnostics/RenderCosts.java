package top.ceroxe.mcvulkanrt.diagnostics;

import java.lang.management.ManagementFactory;
import java.nio.file.*;
import java.io.*;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.locks.LockSupport;
import top.ceroxe.mcvulkanrt.MCVulkanRTClient;

/** Sampled render-thread scopes. Fixed storage, no locks, IO, sorting or allocations on a sampled frame. */
public final class RenderCosts {
    public enum Stage {
        FRAME, GAME_RENDER, LEVEL_RENDER, HAND_RENDER, SELECTION, FEATURE_CAPTURE,
        BRIDGE, MEDIUM_CAPTURE, WORLD_RT, HAND_RT, RETIRE, RENDERER_READY, ATLAS,
        PRESENT_PREPARE, SCENE_SYNC, TERRAIN_SYNC, MESH_CONVERT, FEATURE_SYNC,
        MEDIUM_SYNC, HAND_SYNC, ATLAS_PUBLISH, SCENE_APPLY, OPTIONS,
        BLOCK_LIGHTS, LIGHT_PACK, DYNAMIC_LIGHTS, SURFACE_DATA, REUSE_CHECK,
        REQUEST_BUILD, ADMISSION, GPU_WAIT, COPY_COMPOSITE, MASK_PREPARE,
        EXTERNAL_COPY, IMAGE_IMPORT, NATIVE_COPY, COMPOSITE_DRAW, CPU_UPLOAD,
        DIAGNOSTIC_STATE
    }
    public static final boolean AVAILABLE = Boolean.getBoolean("mcvulkanrt.costDiagnostics");
    private static final int STRIDE = Math.max(1, Integer.getInteger("mcvulkanrt.costSampleStride", 16));
    private static final int COUNT = Stage.values().length, CAPACITY = 256;
    private static final Scope NOOP = new Scope(-1);
    private static final Scope[] STACK = new Scope[64];
    private static final Row[] RING = new Row[CAPACITY];
    private static final long[] inclusive = new long[COUNT], exclusive = new long[COUNT], calls = new long[COUNT];
    private static final String[] GPU_NAMES = {"frame-command-stream", "native-world-and-rt", "external-image-copy", "native-color-copy", "composite-draw"};
    private static volatile long written, consumed, dropped, scopeViolations;
    private static volatile boolean enabled = AVAILABLE, stopping;
    private static volatile Thread writerThread;
    private static Thread owner;
    private static int depth, reasonMask, rtCalls, traceCalls, reuseCalls, sections, resident, features, imports, pendingLeases;
    private static long frame, previous, frameInterval, frameStart, threadStart, revision, mediumRevision;
    private static long overheadNanos, admissionPolls, completionPolls, pauses, spinNanos, parkNanos;
    private static boolean sampling;
    private static java.lang.management.ThreadMXBean threads;
    private static Path directory;
    static {
        for (int i=0;i<STACK.length;i++) STACK[i]=new Scope(i);
        for (int i=0;i<RING.length;i++) RING[i]=new Row();
    }
    private RenderCosts() {}
    public static boolean sampled() {return AVAILABLE && sampling && Thread.currentThread()==owner;}
    public static void enabled(boolean value) {enabled=AVAILABLE&&value;}
    public static boolean enabled() {return enabled;}
    public static Path directory() {return directory;}
    public static long frameNumber() {return frame;}
    public static void beginFrame() {
        if (!AVAILABLE) return;
        if(net.minecraft.client.Minecraft.getInstance().level==null) {sampling=false;previous=0;return;}
        owner=Thread.currentThread();
        long now=System.nanoTime();frameInterval=previous==0?0:now-previous;previous=now;
        sampling=enabled && ++frame%STRIDE==0;
        if (!sampling) return;
        if (writerThread==null) startWriter();
        Arrays.fill(inclusive,0);Arrays.fill(exclusive,0);Arrays.fill(calls,0);
        reasonMask=rtCalls=traceCalls=reuseCalls=sections=resident=features=imports=pendingLeases=0;
        revision=mediumRevision=admissionPolls=completionPolls=pauses=spinNanos=parkNanos=overheadNanos=0;
        depth=0;frameStart=System.nanoTime();threadStart=threadCpu();
        begin(Stage.FRAME);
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
        if(!AVAILABLE) return;
        long w=written;if(w-consumed>=CAPACITY) {dropped++;return;}
        Row row=RING[(int)(w%CAPACITY)];row.clear();row.kind=1;row.frame=sourceFrame;row.gpuStage=stage;row.gpuDuration=nanos;
        written=w+1;
    }
    public static void endFrame() {
        if(!AVAILABLE||!sampling) return;
        if(depth!=1) {scopeViolations++;sampling=false;depth=0;return;}
        STACK[0].close();
        long w=written;
        if(w-consumed>=CAPACITY) {dropped++;sampling=false;return;}
        Row row=RING[(int)(w%CAPACITY)];row.clear();
        row.frame=frame;row.elapsed=System.nanoTime()-frameStart;row.interval=frameInterval;row.cpu=Math.max(0,threadCpu()-threadStart);
        System.arraycopy(inclusive,0,row.inclusive,0,COUNT);System.arraycopy(exclusive,0,row.exclusive,0,COUNT);System.arraycopy(calls,0,row.calls,0,COUNT);
        row.reasons=reasonMask;row.rt=rtCalls;row.traces=traceCalls;row.reuses=reuseCalls;row.sections=sections;row.resident=resident;row.features=features;
        row.revision=revision;row.mediaRevision=mediumRevision;row.imports=imports;row.pending=pendingLeases;
        row.admission=admissionPolls;row.completion=completionPolls;row.pauses=pauses;row.spin=spinNanos;row.park=parkNanos;
        row.overhead=overheadNanos;row.heap=Runtime.getRuntime().totalMemory()-Runtime.getRuntime().freeMemory();
        written=w+1;sampling=false;
    }
    private static long threadCpu() {return threads!=null&&threads.isCurrentThreadCpuTimeSupported()?threads.getCurrentThreadCpuTime():0;}
    private static synchronized void startWriter() {
        if(writerThread!=null) return;
        threads=ManagementFactory.getThreadMXBean();
        if(threads.isThreadCpuTimeSupported()&&!threads.isThreadCpuTimeEnabled()) threads.setThreadCpuTimeEnabled(true);
        directory=Path.of(System.getProperty("mcvulkanrt.costDiagnosticDir","diagnostics/render-cost/"+LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")))).toAbsolutePath();
        writerThread=new Thread(RenderCosts::writeLoop,"MCVulkanRT-cost-writer");writerThread.setDaemon(true);writerThread.start();
        Runtime.getRuntime().addShutdownHook(new Thread(RenderCosts::finish,"MCVulkanRT-cost-flush"));
        MCVulkanRTClient.LOG.info("RENDER_COST_DIAGNOSTICS: path={}, CPU sample stride={}, bounded rows={}",directory,STRIDE,CAPACITY);
    }
    public static void finish() {
        if(!AVAILABLE||writerThread==null) return;
        stopping=true;LockSupport.unpark(writerThread);
        if(Thread.currentThread()!=writerThread) try {writerThread.join(5000);} catch(InterruptedException e) {Thread.currentThread().interrupt();}
    }
    private static void writeLoop() {
        long[] totals=new long[COUNT],self=new long[COUNT],counts=new long[COUNT],max=new long[COUNT];
        long[] gpuTotal=new long[GPU_NAMES.length],gpuCount=new long[GPU_NAMES.length];
        long samples=0,totalFrames=0,lastReport=0;
        try {
            Files.createDirectories(directory);
            try(var out=Files.newBufferedWriter(directory.resolve("frames.csv"));var stages=Files.newBufferedWriter(directory.resolve("cpu-stages.csv"));var gpu=Files.newBufferedWriter(directory.resolve("gpu-stages.csv"))) {
                out.write("frame,wall_ns,thread_cpu_ns,previous_interval_ns,reuse_reason_bits,rt_calls,traces,reuses,selected_sections,resident_meshes,feature_parts,scene_revision,medium_revision,external_images,pending_leases,admission_polls,completion_polls,pause_calls,spin_ns,park_ns,bookkeeping_ns,heap_bytes\n");
                stages.write("frame,stage,inclusive_ns,self_ns,calls\n");gpu.write("delivery_frame,stage,gpu_ns\n");
                while(!stopping||consumed<written) {
                    long c=consumed;
                    if(c>=written) {LockSupport.parkNanos(100_000_000);continue;}
                    Row r=RING[(int)(c%CAPACITY)];
                    if(r.kind==1) {gpu.write(r.frame+","+GPU_NAMES[r.gpuStage]+","+r.gpuDuration+"\n");gpuTotal[r.gpuStage]+=r.gpuDuration;gpuCount[r.gpuStage]++;}
                    else {
                        samples++;totalFrames+=r.elapsed;
                        out.write(r.frame+","+r.elapsed+","+r.cpu+","+r.interval+","+r.reasons+","+r.rt+","+r.traces+","+r.reuses+","+r.sections+","+r.resident+","+r.features+","+r.revision+","+r.mediaRevision+","+r.imports+","+r.pending+","+r.admission+","+r.completion+","+r.pauses+","+r.spin+","+r.park+","+r.overhead+","+r.heap+"\n");
                        for(int s=0;s<COUNT;s++) if(r.calls[s]>0) {
                            totals[s]+=r.inclusive[s];self[s]+=r.exclusive[s];counts[s]+=r.calls[s];max[s]=Math.max(max[s],r.inclusive[s]);
                            stages.write(r.frame+","+Stage.values()[s]+","+r.inclusive[s]+","+r.exclusive[s]+","+r.calls[s]+"\n");
                        }
                    }
                    consumed=c+1;
                    if(System.nanoTime()-lastReport>2_000_000_000L) {
                        out.flush();stages.flush();gpu.flush();writeReport(samples,totalFrames,totals,self,counts,max,gpuTotal,gpuCount);lastReport=System.nanoTime();
                    }
                }
                writeReport(samples,totalFrames,totals,self,counts,max,gpuTotal,gpuCount);
            }
        } catch(IOException failure) {MCVulkanRTClient.LOG.error("Render cost diagnostic output failed",failure);}
    }
    private static void writeReport(long samples,long total,long[] inclusive,long[] self,long[] calls,long[] max,long[] gpu,long[] gpuCount) throws IOException {
        var text=new StringBuilder("# Render cost measurements\n\nCPU wall time includes GPU waits. Inclusive rows overlap; only self rows are additive. GPU command-stream spans may contain GPU idle/CPU submission gaps. Vulkan per-dispatch GPU times and provider CPU stages are in render-cost.jfr; analyze with tools/RenderCostReport.java. Shader-internal ray/scattering costs are not individually measured by command-level timestamps; never invent their shares.\n\n");
        text.append("Sampled frames: ").append(samples).append("; dropped diagnostic rows: ").append(dropped).append("; invalid scope samples: ").append(scopeViolations).append("; sample stride: ").append(STRIDE).append(".\n\n");
        text.append("|CPU scope (sorted by self)|Mean self ms/frame|Mean inclusive ms/frame|Max inclusive ms|Calls|Self share|\n|---|---:|---:|---:|---:|---:|\n");
        Integer[] order=new Integer[COUNT];for(int i=0;i<COUNT;i++) order[i]=i;
        Arrays.sort(order,Comparator.comparingLong((Integer i)->self[i]).reversed());
        for(int i:order) if(calls[i]>0) text.append(String.format(Locale.ROOT,"|%s|%.6f|%.6f|%.6f|%d|%.3f%%|%n",Stage.values()[i],self[i]/1e6/Math.max(1,samples),inclusive[i]/1e6/Math.max(1,samples),max[i]/1e6,calls[i],self[i]*100.0/Math.max(1,total)));
        text.append("\n|GL GPU timestamp span|Mean ms|Samples|\n|---|---:|---:|\n");
        for(int i=0;i<gpu.length;i++) if(gpuCount[i]>0) text.append(String.format(Locale.ROOT,"|%s|%.6f|%d|%n",GPU_NAMES[i],gpu[i]/1e6/gpuCount[i],gpuCount[i]));
        text.append("\nReuse invalidation bits: 1 forced fresh; 2 transitioning light; 4 camera; 8 scene revision; 16 environment; 32 fog; 64 lightmap identity; 128 shader-data identity; 256 cached presentation unavailable. Multiple causes may coexist.\n");
        Files.writeString(directory.resolve("costs.md"),text);
    }
    private static final class Row {
        final long[] inclusive=new long[COUNT],exclusive=new long[COUNT],calls=new long[COUNT];
        int kind,gpuStage,reasons,rt,traces,reuses,sections,resident,features,imports,pending;
        long frame,elapsed,cpu,interval,revision,mediaRevision,admission,completion,pauses,spin,park,overhead,heap,gpuDuration;
        void clear() {kind=0;}
    }
    @jdk.jfr.Name("mcvulkanrt.ReuseDecision") @jdk.jfr.StackTrace(false)
    public static final class ReuseDecision extends jdk.jfr.Event {
        public long frame,sceneRevision,mediumRevision;
        public int reasonBits;
        public boolean hand,reused;
    }
}
