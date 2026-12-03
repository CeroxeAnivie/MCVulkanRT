package top.ceroxe.mcvulkanrt.renderer;

import java.time.Duration;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.locks.LockSupport;
import top.ceroxe.mcvulkanrt.RenderStatus;
import top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming;
import top.ceroxe.mcvulkanrt.lighting.BlockLightIndex;
import top.ceroxe.rt.renderer.api.*;
import top.ceroxe.rt.renderer.rtxpt.RtxptRenderers;
import top.ceroxe.rt.renderer.rtxpt.RtxptDiagnosticAccess;
import top.ceroxe.rt.renderer.rtxpt.RtxptDiagnostics;

/** One producer task per actual trace; leases cross to GL once, with GPU fences intact. */
final class NativeLightingDriver implements AutoCloseable {
    @jdk.jfr.Name("mcvulkanrt.RtxptWarmup")
    @jdk.jfr.StackTrace(false)
    private static final class WarmupEvent extends jdk.jfr.Event {
        boolean completed;
    }
    private static final long STARTUP_SAMPLE_INTERVAL_NANOS = 250_000_000L;
    private static final long STARTUP_FRAME_TIMEOUT_NANOS = TimeUnit.SECONDS.toNanos(30);
    private static final String OPENING_STAGE = "创建原生 RTXPT 会话";
    private enum StartupStage {
        INITIAL("等待上一个 RTXPT 会话释放", 0, 8), OPENING(OPENING_STAGE, 8, 15),
        SHADERS("加载 RTXPT 着色器", 15, 23), DEVICE("初始化 RTXPT 图形设备", 23, 30),
        ADAPTER("选择 RTXPT 显卡", 30, 35), SESSION("初始化 RTXPT 会话", 35, 42),
        TRACER("创建 RTXPT 路径追踪器", 42, 49), INITIAL_PSO("准备 RTXPT 基础管线", 49, 66),
        CONFIGURE("配置原生光照扩展", 66, 70), PSO("预热 RTXPT 光照管线", 70, 76),
        WORLD_READY("预热完成，等待首帧场景", 76, 77), UPLOAD("上传 RTXPT 首帧场景和光照数据", 77, 84),
        SUBMIT("提交首个 RTXPT 帧", 84, 93), ACQUIRE("等待 RTXPT 首帧光照结果", 93, 97),
        PRESENT("等待首帧光照合成", 97, 100);

        final String label;
        final int floor, ceiling;

        StartupStage(String label, int floor, int ceiling) {
            this.label = label;
            this.floor = floor;
            this.ceiling = ceiling;
        }
    }
    private final Path runtimeCacheRoot;
    NativeLightingDriver(Path runtimeCacheRoot){this.runtimeCacheRoot=Objects.requireNonNull(runtimeCacheRoot);}
    record Packet(RenderFrameRequest request,LightingFrameLease lease) { }
    private Thread ownerThread;
    private final ExecutorService owner=Executors.newSingleThreadExecutor(r->{
        ownerThread=new Thread(r,"MCVulkanRT-RTXPT-owner");ownerThread.setDaemon(true);return ownerThread;
    });
    private final Object handoff=new Object();
    // The producer publishes the packet and its CPU ownership together. No native work runs under this lock.
    private Packet published;
    private volatile boolean asyncClosing;
    private volatile boolean startupComplete;
    private volatile Future<?> opening;
    private volatile Throwable openingFailure;
    private volatile Thread startupSampler;
    private volatile StartupStage startupStage = StartupStage.INITIAL;
    private volatile RtxptRenderers.StartupProgress nativeStartupProgress;
    private volatile long nativeSessionGeneration;
    private final long startupStartedNanos = System.nanoTime();
    private final List<SceneTransaction> pending=new ArrayList<>();
    private final SparseLightingPublisher sources=new SparseLightingPublisher();
    private final SlowFrameDiagnostics slowFrames=Boolean.getBoolean("mcvulkanrt.nativeSlowFrames")?new SlowFrameDiagnostics():null;
    private Renderer renderer;
    private NativeLightingControl lighting;
    private SparseLightingControl sparse;
    private NativeLightingPlan plan;
    private long revision;
    private Future<Packet> current;
    private CompletableFuture<Packet> offered;
    private Future<Packet> displayCommit;
    private static final boolean SCHEDULED_OUTPUT=Boolean.parseBoolean(System.getProperty("mcvulkanrt.scheduledLighting","true"));
    private Packet retiring;
    private Packet discardedPacket;
    private Future<RenderFrameRequest> discarding;
    private CompletableFuture<Void> asyncClose;
    private boolean closing;
    private volatile boolean closed;

    private void live(){if(closing)throw new IllegalStateException("Lighting driver is closing");}
    void reportStartup(){
        StartupStage stage=startupStage;
        var progress=nativeStartupProgress;
        String activePso="";
        if(!startupComplete&&progress!=null){
            if (stage == StartupStage.OPENING) {
            stage=switch(progress.stage()){
                case "loading-packaged-shaders" -> StartupStage.SHADERS;
                case "initializing-device-factory" -> StartupStage.DEVICE;
                case "selecting-hardware-adapter" -> StartupStage.ADAPTER;
                case "initializing-rtxpt-session" -> StartupStage.SESSION;
                case "creating-path-tracer" -> StartupStage.TRACER;
                case "creating-compute-pso" -> StartupStage.INITIAL_PSO;
                default -> stage;
            };
            }
            if (stage.floor < StartupStage.WORLD_READY.floor) activePso=progress.activePso();
        }
        long resolved = progress == null ? 0 : progress.cacheHits() + progress.cacheMisses();
        RenderStatus.starting(stage.label,activePso,startupStartedNanos,stage.floor,stage.ceiling,resolved);
    }
    private void sampleNativeStartup(long priorSession, long expectedSession){
        try{
            while(!Thread.currentThread().isInterrupted()&&!asyncClosing){
                var progress=RtxptRenderers.startupProgress();
                boolean currentSession = expectedSession == 0 ? progress.sessionGeneration() > priorSession
                        : progress.sessionGeneration() == expectedSession;
                if (currentSession) nativeStartupProgress=progress;
                LockSupport.parkNanos(STARTUP_SAMPLE_INTERVAL_NANOS);
            }
        }catch(RuntimeException|LinkageError failure){
            nativeStartupProgress=null;
            top.ceroxe.mcvulkanrt.MCVulkanRTClient.LOG.debug("Unable to sample RTXPT startup progress",failure);
        }
    }
    private void startStartupSampling(){
        if(startupSampler!=null&&startupSampler.isAlive())return;
        long expectedSession=nativeSessionGeneration;
        long priorSession=expectedSession == 0 ? RtxptRenderers.startupProgress().sessionGeneration() : 0;
        startupSampler=Thread.ofVirtual().name("MCVulkanRT-RTXPT-startup-status")
                .start(()->sampleNativeStartup(priorSession, expectedSession));
    }
    private void stopStartupSampling(){
        var sampler=startupSampler;
        startupSampler=null;
        if(sampler!=null)sampler.interrupt();
        nativeStartupProgress=null;
    }
    private void startupStage(StartupStage stage){
        if(stage==startupStage)return;
        startupStage=stage;
        top.ceroxe.mcvulkanrt.MCVulkanRTClient.LOG.info("RTXPT_STARTUP: stage={}",stage.label);
    }
    void warmup(NativeLightingPlan initialPlan, int viewportWidth, int viewportHeight, CompletionStage<Void> predecessor){
        live();
        if(opening!=null||renderer!=null)return;
        opening=owner.submit(()->{
            var recording = new WarmupEvent();
            recording.begin();
            try{
                await(predecessor.toCompletableFuture());
                if(asyncClosing)return null;
                startStartupSampling();
                openRenderer(initialPlan);
                nativeSessionGeneration=RtxptRenderers.startupProgress().sessionGeneration();
                if(asyncClosing)return null;
                startupStage(StartupStage.PSO);
                submitWarmupFrame(initialPlan, viewportWidth, viewportHeight);
                RtxptRenderers.prewarmDirectChannelMaximum(renderer);
                recording.completed = true;
                startupStage(StartupStage.WORLD_READY);
                top.ceroxe.mcvulkanrt.MCVulkanRTClient.LOG.info("RTXPT_STARTUP_WARMUP_COMPLETE: width={}, height={}, nativeFrameSubmitted=true, leaseReturned=true",
                        initialPlan.width(),initialPlan.height());
            }
            catch(RuntimeException|LinkageError failure){
                if (asyncClosing && failure instanceof CancellationException) return null;
                openingFailure=failure;
                top.ceroxe.mcvulkanrt.MCVulkanRTClient.LOG.error("RTXPT_STARTUP_FAILED: stage={}, action=world-frame-will-report-failure",
                        startupStage.label,failure);
                throw failure;
            }finally{
                stopStartupSampling();
                recording.commit();
            }
            return null;
        });
    }
    boolean warmupReady() {
        if (!pollWarmup(opening)) return false;
        opening = null;
        return true;
    }
    static boolean pollWarmup(Future<?> task) {
        if (task == null) return true;
        if (!task.isDone()) return false;
        await(task);
        return true;
    }
    private void openRenderer(NativeLightingPlan requested){
        if(renderer!=null)return;
        if(openingFailure!=null)throw new IllegalStateException("RTXPT startup warmup failed",openingFailure);
        startupStage(StartupStage.OPENING);
        try{
            renderer=RtxptRenderers.openNativeLighting(TerrainRenderer.configuration(),requested,runtimeCacheRoot);
            startupStage(StartupStage.CONFIGURE);
            lighting=renderer.extension(NativeLightingControl.class).orElseThrow();
            sparse=renderer.extension(SparseLightingControl.class).orElseThrow();
            lighting.lightingReconstruction(NativeLightingReconstruction.NONE);
            plan=requested;
            if(slowFrames!=null)slowFrames.initialize(renderer);
            else renderer.extension(RtxptDiagnosticAccess.class).orElseThrow().diagnosticLevel(RtxptDiagnostics.Level.OFF);
        }catch(RuntimeException|LinkageError failure){
            openingFailure=failure;
            throw failure;
        }
    }
    private void submitWarmupFrame(NativeLightingPlan requested, int viewportWidth, int viewportHeight){
        var neutralResponse=new NativeLightingHostResponse(new float[NativeLightingHostResponse.SAMPLES]);
        lighting.publishLightingAttributes(new NativeLightingPublication(1,List.of(),List.of(),null,null,neutralResponse));
        var projection = startupProjection(viewportWidth, viewportHeight);
        var frame=RenderFrameRequest.builder(1,requested.width(),requested.height(),CameraState.exactProjection(projection))
                .environment(EnvironmentState.neutral()).build();
        long deadline=System.nanoTime()+STARTUP_FRAME_TIMEOUT_NANOS;
        while(true){
            if(asyncClosing)throw new CancellationException("Client shutdown stopped RTXPT startup warmup");
            var attempt=renderer.trySubmit(frame);
            if(attempt instanceof Renderer.FrameSubmitted)break;
            pause(deadline);
        }
        while(true){
            if(asyncClosing)throw new CancellationException("Client shutdown stopped RTXPT startup frame acquisition");
            var output=lighting.acquireLightingFrame();
            if(output.isPresent()){
                try(var lease=output.orElseThrow()){
                    if(lease.frame().sequence()!=frame.sequence())
                        throw new IllegalStateException("RTXPT startup frame sequence mismatch");
                    return;
                }
            }
            pause(deadline);
        }
    }
    static ExactProjectionState startupProjection(int width, int height) {
        var raster = new org.joml.Matrix4f().setPerspective((float)Math.toRadians(70),
                (float)width / height, 1000f, .05f, true);
        var camera = top.ceroxe.mcvulkanrt.bridge.CameraFrame.create(1,width,height,raster,new org.joml.Matrix4f(),0,0,0);
        return ExactProjectionState.builder(width,height)
                .matrixLayout(ExactProjectionState.MatrixLayout.ROW_MAJOR)
                .coordinateSystem(ExactProjectionState.CoordinateSystem.RIGHT_HANDED_NEGATIVE_Z_FORWARD)
                .depthConvention(ExactProjectionState.DepthConvention.ZERO_TO_ONE)
                .cameraToWorld(camera.cameraToWorld()).clipFromView(camera.projection()).build();
    }
    void apply(SceneTransaction transaction){live();pending.add(transaction);}
    Future<Packet> prepare(RenderFrameRequest request,NativeLightingPlan requested,
            NativeLightingPublication attributes,List<SparseLightSource> blocks,List<SparseLightSource> dynamic,
            BlockLightIndex.SectionRange receiverRange,Duration timeout,LightingFrameTiming timing) {
        live();
        if(current!=null||retiring!=null||discarding!=null)throw new IllegalStateException("Previous lighting frame still owned by producer");
        var transactions=List.copyOf(pending);pending.clear();
        Thread consumer=Thread.currentThread();
        var offer=SCHEDULED_OUTPUT&&startupComplete&&!top.ceroxe.mcvulkanrt.bridge.FrameDeliveryProbe.available()
                ?new CompletableFuture<Packet>():null;
        offered=offer;
        if(timing!=null)timing.enqueued=System.nanoTime();
        current=owner.submit(()->{
            try {
            if(timing!=null)timing.workerStart=System.nanoTime();
            if(asyncClosing)throw new CancellationException("Client shutdown started before the lighting frame");
            if(!startupComplete)startStartupSampling();
            long started=ComponentTiming.start();
            if(renderer==null)openRenderer(requested);
            else if(!requested.equals(plan)){lighting.nativeLightingPlan(requested);plan=requested;}
            if(!startupComplete)startupStage(StartupStage.UPLOAD);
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
            if(timing!=null)timing.submitStart=admissionStarted;
            if(!startupComplete)startupStage(StartupStage.SUBMIT);
            while(true){
                long submitBegin=slowFrames==null?0:System.nanoTime();
                var attempt=offer==null?renderer.trySubmit(actual):lighting.trySubmitLighting(actual,lease->{
                    try {
                        var frame=lease.frame();
                        if(frame.sequence()!=actual.sequence()||frame.sceneRevision()!=actual.minimumSceneRevision()
                                ||frame.width()!=requested.width()||frame.height()!=requested.height()||!frame.clock().equals(actual.clock())
                                ||attributes!=null&&frame.attributeGeneration()!=attributes.generation())
                            throw new IllegalStateException("Reserved lighting frame does not match the raster frame");
                        var packet=new Packet(actual,lease);
                        synchronized(handoff){
                            if(asyncClosing)throw new CancellationException("Lighting renderer is closing");
                            lease.transferTo(consumer);published=packet;
                            if(timing!=null)timing.outputOffered=System.nanoTime();
                            offer.complete(packet);
                        }
                    }catch(RuntimeException|Error failure){lease.close();throw failure;}
                });
                if(timing!=null)timing.submitEnd=System.nanoTime();
                long submitEnd=slowFrames==null?0:System.nanoTime();
                ComponentTiming.count("delivery.admissionAttempts",1);
                if(slowFrames!=null&&attempt instanceof Renderer.FrameSubmitted value)
                    slowFrames.submitted(value.submission(),submitBegin,submitEnd);
                if(attempt instanceof Renderer.FrameSubmitted value){
                    submission=value.submission();
                    if(!startupComplete)startupStage(StartupStage.ACQUIRE);
                    break;
                }
                if(asyncClosing)throw new CancellationException("Client shutdown stopped lighting frame admission");
                pause(deadline);
            }
            ComponentTiming.end("api.traceSubmit",admissionStarted);
            if(offer!=null){
                var result=offer.join();
                if(submission.frameSequence()!=actual.sequence()||submission.scheduledSceneRevision()!=actual.minimumSceneRevision())
                    throw new IllegalStateException("Committed lighting frame differs from its reservation");
                if(timing!=null)timing.acquired=System.nanoTime();
                return result;
            }
            // Submission can compile a new PSO. Start the output wait budget
            // only after the native frame has actually been admitted.
            deadline=System.nanoTime()+timeout.toNanos();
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
                        if(!startupComplete){
                            startupStage(StartupStage.PRESENT);
                            startupComplete=true;
                            stopStartupSampling();
                        }
                        ComponentTiming.end("api.traceAcquire",completionStarted);
                        boolean discard;
                        synchronized(handoff){
                            discard=asyncClosing;
                            if(!discard){lease.transferTo(consumer);published=result;}
                        }
                        if(discard){lease.close();return null;}
                        if(timing!=null)timing.acquired=System.nanoTime();
                        return result;
                    }catch(RuntimeException|Error failure){lease.close();throw failure;}
                }
                if(asyncClosing)throw new CancellationException("Client shutdown stopped lighting frame polling");
                pause(deadline);
            }
            }catch(RuntimeException|Error failure){if(offer!=null)offer.completeExceptionally(failure);throw failure;}
        });
        return current;
    }
    Future<Packet> outputReady(Future<Packet> future){return offered==null?future:offered;}
    Packet takeOutput(Future<Packet> future){
        if(offered==null)return complete(future);
        if(current!=future||displayCommit!=null)throw new IllegalStateException("Unexpected pending lighting output");
        var packet=await(offered);
        synchronized(handoff){published=null;}
        offered=null;displayCommit=current;current=null;
        return packet;
    }
    boolean needsDisplayCommit(){return displayCommit!=null;}
    void commitDisplay(long timeoutNanos){
        var commit=displayCommit;if(commit==null)return;
        if(!awaitWithin(commit,timeoutNanos))throw new IllegalStateException("Native lighting did not finish before display");
        try{await(commit);}finally{displayCommit=null;}
    }
    static boolean awaitWithin(Future<?> future,long nanos){
        if(future.isDone())return true;
        try{future.get(nanos,TimeUnit.NANOSECONDS);return true;}
        catch(ExecutionException ignored){return true;} // complete() reports the failure and clears ownership.
        catch(TimeoutException ignored){return false;}
        catch(InterruptedException interrupted){Thread.currentThread().interrupt();return false;}
    }
    Packet complete(Future<Packet> future){
        if(future!=current)throw new IllegalStateException("Lighting producer task changed");
        try{return await(future);}finally{
            current=null;offered=null;
            synchronized(handoff){published=null;}
        }
    }
    void discardCompleted(Future<Packet> future){
        if(!future.isDone())throw new IllegalStateException("Cannot discard unfinished lighting on the presentation thread");
        var packet=complete(future);
        packet.lease().transferTo(ownerThread);
        discardedPacket=packet;
        discarding=owner.submit(()->{
            packet.lease().close();
            discardedPacket=null;
            return packet.request();
        });
    }
    RenderFrameRequest pollDiscard(){
        return pollDiscard(0);
    }
    RenderFrameRequest pollDiscard(long nanos){
        if(discarding==null||!awaitWithin(discarding,nanos))return null;
        var request=await(discarding);
        discarding=null;
        return request;
    }
    boolean discarding(){return discarding!=null;}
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
        private final boolean windowOnly=Boolean.getBoolean("mcvulkanrt.nativeSlowFrameWindowOnly");
        private final int ordinaryStride=Math.max(0,Integer.getInteger("mcvulkanrt.nativeSampleStride",0));
        private final ExecutorService exporter=Executors.newSingleThreadExecutor(task->{
            var thread=new Thread(task,"MCVulkanRT-diagnostic-export");thread.setDaemon(true);thread.setPriority(Thread.MIN_PRIORITY);return thread;
        });
        private RtxptDiagnosticAccess access;
        private RtxptDiagnostics.Monitor javaMonitor;
        private RtxptDiagnostics.NativeMonitor nativeMonitor;
        private int captures;
        private boolean notesWritten;
        private volatile boolean exportFailed;
        private record Capture(long sequence,long revision,long begin,long end,java.time.Instant capturedAt,
                boolean nativeReady,RtxptDiagnostics.Snapshot javaSnapshot,
                RtxptDiagnostics.NativeSnapshot nativeSnapshot,long snapshotPollNanos){}
        void initialize(Renderer renderer) {
            access=renderer.extension(RtxptDiagnosticAccess.class).orElseThrow();
            access.diagnosticLevel(RtxptDiagnostics.Level.DEEP);
            if(!windowOnly)javaMonitor=access.diagnosticMonitor();
        }
        void submitted(Renderer.FrameSubmissionResult submission,long begin,long end) {
            if(exportFailed||captures>=limit)return;
            try {
                if(windowOnly){
                    if(!ComponentTiming.windowActive()){
                        nativeMonitor=null;javaMonitor=null;
                        return;
                    }
                    if(javaMonitor==null){
                        // Start both cursors together after this first submit, excluding warmup events.
                        javaMonitor=access.diagnosticMonitor();
                        nativeMonitor=access.nativeDiagnosticMonitor();
                        return;
                    }
                }
                // The native handle exists only after the first successful submit. Acquiring a
                // monitor starts at its current cursor, so that first native frame is unavailable.
                boolean nativeReady=nativeMonitor!=null;
                if(!nativeReady)nativeMonitor=access.nativeDiagnosticMonitor();
                if(end-begin<thresholdNanos&&(ordinaryStride==0||submission.frameSequence()%ordinaryStride!=0)){
                    javaMonitor.skipToLatest();
                    nativeMonitor.skipToLatest();
                    return;
                }
                long captureBegin=System.nanoTime();
                var javaSnapshot=javaMonitor.poll();
                var nativeSnapshot=nativeMonitor.poll();
                long snapshotPollNanos=System.nanoTime()-captureBegin;
                var capture=new Capture(submission.frameSequence(),submission.scheduledSceneRevision(),begin,end,
                        java.time.Instant.now(),nativeReady,javaSnapshot,nativeSnapshot,snapshotPollNanos);
                exporter.execute(()->write(capture));
                captures++;
            } catch(RuntimeException failure) {
                failExport(failure);
            }
        }
        private void write(Capture capture) {
            if(exportFailed)return;
            try {
                Files.createDirectories(output);
                if(!notesWritten){Files.writeString(output.resolve("capture-notes.txt"),
                    "Opt-in DEEP diagnostics; threshold_ns="+thresholdNanos+"; capture_limit="+limit+"\n"
                    +"Deep diagnostics remain enabled for the renderer lifetime; CSV captures are bounded by capture_limit.\n"
                    +"Snapshots are polled after successful submits. Snapshot polling cost is recorded separately from async disk export.\n"
                    +"Snapshots may include earlier frames: join by sequence and scene_revision, not poll_sequence alone.\n"
                    +"Native and Java monotonic clocks are not calibrated to each other. Use each clock only within its own domain.\n"
                    +"Native monitor acquisition skips existing events; first native frame is marked unavailable.\n"
                    +"Bounded recorder loss and native scope flags are exported without filtering.\n"
                    +"Formatting and disk writes run on a low-priority background thread.\n",
                    StandardCharsets.UTF_8,StandardOpenOption.CREATE,StandardOpenOption.TRUNCATE_EXISTING);notesWritten=true;}
                long sequence=capture.sequence(),revision=capture.revision();
                var javaSnapshot=capture.javaSnapshot();var nativeSnapshot=capture.nativeSnapshot();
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
                    .append(event.items()).append(',').append(event.bytes()).append(',').append(event.flags()).append(',').append(event.tasks()).append(',').append(Long.toUnsignedString(event.subject(),16)).append('\n');
                append("java-events.csv","poll_sequence,ordinal,sequence,scene_revision,stage,begin_ns,duration_ns,items,bytes,failed",javaRows.toString());
                append("native-events.csv","poll_sequence,generation,ordinal,sequence,scene_revision,thread_id,scope_id,parent_scope_id,stage,begin_ns,inclusive_ns,self_ns,thread_cpu_ns,thread_cpu_self_ns,items,bytes,flags,tasks,subject_hex",nativeRows.toString());
                append("slow-frames.csv","sequence,scene_revision,submit_begin_ns,submit_end_ns,submit_ns,wall_time,native_frame_available,java_lost_events,native_lost_events,native_generation,native_next_ordinal,java_events,native_events,snapshot_poll_ns",
                    sequence+","+revision+","+capture.begin()+","+capture.end()+","+(capture.end()-capture.begin())+","+capture.capturedAt()+","+capture.nativeReady()+","+javaSnapshot.lostEvents()+","+nativeSnapshot.lostEvents()+","+nativeSnapshot.generation()+","+nativeSnapshot.nextOrdinal()+","+javaSnapshot.events().size()+","+nativeSnapshot.events().size()+","+capture.snapshotPollNanos()+"\n");
            } catch(java.io.IOException|RuntimeException failure) {
                failExport(failure);
            }
        }
        private synchronized void failExport(Throwable failure) {
            if(exportFailed)return;
            exportFailed=true;
            top.ceroxe.mcvulkanrt.MCVulkanRTClient.LOG.warn("Native slow-frame diagnostic export stopped; deep recording remains enabled",failure);
        }
        private void append(String file,String header,String rows)throws java.io.IOException {
            Path path=output.resolve(file);
            if(!Files.exists(path))Files.writeString(path,header+"\n",StandardCharsets.UTF_8,StandardOpenOption.CREATE_NEW);
            if(!rows.isEmpty())Files.writeString(path,rows,StandardCharsets.UTF_8,StandardOpenOption.APPEND);
        }
        void close() {
            exporter.shutdown();
            try {
                if(!exporter.awaitTermination(10,TimeUnit.SECONDS))
                    top.ceroxe.mcvulkanrt.MCVulkanRTClient.LOG.warn("Native slow-frame diagnostic export did not drain before shutdown");
            } catch(InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }
    /** Call on the presentation thread after retiring its imported GPU resources. */
    CompletionStage<Void> closeAsync(){
        if(closed)return CompletableFuture.completedStage(null);
        if(asyncClose!=null&&!asyncClose.isDone())return asyncClose.minimalCompletionStage();
        closing=true;
        synchronized(handoff){
            if(!asyncClosing){
                // A published or synchronously retired packet is still unimported.
                // Only its consumer can transfer it back, and that operation is CPU-only.
                var packet=retiring!=null?retiring:published;
                if(packet!=null)packet.lease().transferTo(ownerThread);
                published=packet;
                retiring=null;
                asyncClosing=true;
            }
        }
        var frame=current!=null?current:displayCommit;
        current=null;displayCommit=null;offered=null;
        pending.clear();
        var completion=new CompletableFuture<Void>();
        asyncClose=completion;
        owner.execute(()->finishAsyncClose(frame,completion));
        return completion.minimalCompletionStage();
    }

    private void finishAsyncClose(Future<Packet> frame,CompletableFuture<Void> completion){
        Throwable failure=null;
        // The same executor ran this frame first. Observe its result or failure here.
        if(frame!=null)try{await(frame);}catch(CancellationException ignored){}
            catch(RuntimeException|Error e){failure=e;}
        if(discardedPacket!=null)try{discardedPacket.lease().close();discardedPacket=null;}
            catch(RuntimeException|Error e){failure=append(failure,e);}
        if(published!=null)try{published.lease().close();published=null;}
            catch(RuntimeException|Error e){failure=append(failure,e);}
        if(renderer!=null)try{renderer.close();renderer=null;}
            catch(RuntimeException|Error e){failure=append(failure,e);}
        if(slowFrames!=null)slowFrames.close();
        if(published==null&&discardedPacket==null&&renderer==null){
            sources.reset();owner.shutdown();closed=true;
        }
        if(failure==null)completion.complete(null);else completion.completeExceptionally(failure);
    }

    private static Throwable append(Throwable failure,Throwable next){
        if(failure==null)return next;
        if(failure!=next)failure.addSuppressed(next);
        return failure;
    }

    @Override public void close(){
        if(closed)return;
        if(asyncClose!=null||discarding!=null){await(closeAsync().toCompletableFuture());return;}
        closing=true;
        Throwable failure=null;
        try{retire();}catch(RuntimeException|Error e){failure=e;}
        try{
            await(owner.submit(()->{if(renderer!=null)renderer.close();return null;}));
            renderer=null;closed=true;
        }
        catch(RuntimeException|Error e){if(failure==null)failure=e;else failure.addSuppressed(e);}
        finally{
            if(slowFrames!=null)slowFrames.close();
            // A live imported consumer can legitimately prevent API shutdown.
            // Keep its owner available so completion can retire and close retry.
            if(closed){owner.shutdown();pending.clear();sources.reset();}
        }
        if(failure instanceof RuntimeException e)throw e;
        if(failure instanceof Error e)throw e;
    }
}
