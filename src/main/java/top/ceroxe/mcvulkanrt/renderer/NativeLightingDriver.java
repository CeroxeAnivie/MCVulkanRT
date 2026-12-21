package top.ceroxe.mcvulkanrt.renderer;

import java.time.Duration;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.locks.LockSupport;
import top.ceroxe.mcvulkanrt.RenderStatus;
import top.ceroxe.mcvulkanrt.bridge.OpticalDiagnostics;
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
    private final NativeSlowFrameCapture slowFrames=Boolean.getBoolean("mcvulkanrt.nativeSlowFrames")?new NativeSlowFrameCapture():null;
    private Renderer renderer;
    private RtxptDiagnosticAccess opticalDiagnosticAccess;
    private RtxptDiagnostics.NativeMonitor opticalNativeMonitor;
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
    private void captureOpticalNativeEvents(long frameSequence,long sceneRevision){
        if(opticalNativeMonitor==null)return;
        try{
            var snapshot=opticalNativeMonitor.poll();
            long matching=0;
            for(var event:snapshot.events())if(event.sequence()==frameSequence){
                matching++;
                top.ceroxe.mcvulkanrt.MCVulkanRTClient.LOG.info(
                        "OPTICAL_NATIVE_EVENT sequence={} revision={} stage={} scope={} parent={} thread={} beginNs={} inclusiveNs={} selfNs={} cpuNs={} cpuSelfNs={} items={} bytes={} flags={} tasks={} subject=0x{}",
                        event.sequence(),event.sceneRevision(),event.stage(),event.scopeId(),event.parentScopeId(),event.thread(),
                        event.beginNanos(),event.inclusiveNanos(),event.selfNanos(),event.threadCpuNanos(),event.threadCpuSelfNanos(),
                        event.items(),event.bytes(),event.flags(),event.tasks(),Long.toHexString(event.subject()));
            }
            top.ceroxe.mcvulkanrt.MCVulkanRTClient.LOG.info(
                    "OPTICAL_NATIVE_EVENTS sequence={} revision={} generation={} events={} matching={} lost={} cursor={}",
                    frameSequence,sceneRevision,snapshot.generation(),snapshot.events().size(),
                    matching,snapshot.lostEvents(),snapshot.nextOrdinal());
        }catch(RuntimeException failure){
            top.ceroxe.mcvulkanrt.MCVulkanRTClient.LOG.error("OPTICAL_NATIVE_EVENTS_FAILED sequence={} revision={}",
                    frameSequence,sceneRevision,failure);
            opticalNativeMonitor=null;
        }
    }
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
                if(opticalDiagnosticAccess!=null)opticalNativeMonitor=opticalDiagnosticAccess.nativeDiagnosticMonitor();
                if(slowFrames!=null)slowFrames.warmupComplete();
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
            var diagnostics=renderer.extension(RtxptDiagnosticAccess.class).orElseThrow();
            if(slowFrames!=null)slowFrames.initialize(diagnostics,owner);
            else if(!OpticalDiagnostics.ENABLED)
                diagnostics.diagnosticLevel(Boolean.getBoolean("mcvulkanrt.nativeGpuTiming")
                        ?RtxptDiagnostics.Level.SUMMARY:RtxptDiagnostics.Level.OFF);
            if(OpticalDiagnostics.ENABLED){
                diagnostics.diagnosticLevel(RtxptDiagnostics.Level.DEEP);
                opticalDiagnosticAccess=diagnostics;
            }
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
        // Both presenters commit the native submission before swapping. GL waits on this frame's ready fence.
        var offer=SCHEDULED_OUTPUT&&startupComplete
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
             if (OpticalDiagnostics.ENABLED) OpticalDiagnostics.indirectChain("submit-begin",
                    "sequence",actual.sequence(),"sceneRevision",actual.minimumSceneRevision(),
                    "plan",requested,"request",actual,"attributes",attributes,
                    "sceneTransactions",transactions.size(),"acceptedSources",accepted,
                    "blockSourceCount",blocks.size(),"dynamicSourceCount",dynamic.size(),
                    "receiverLightRange",receiverRange,"timeoutMs",timeout.toMillis(),
                    "consumerScheduling",offer==null?"renderer.trySubmit":"ORDERED lighting.trySubmitLighting");
            ComponentTiming.end("api.sceneAndAttributes",started);
            long deadline=System.nanoTime()+timeout.toNanos();
            Renderer.FrameSubmissionResult submission;
            long admissionStarted=ComponentTiming.start();
            if(timing!=null)timing.submitStart=admissionStarted;
            if(!startupComplete)startupStage(StartupStage.SUBMIT);
            int admissionAttempts=0;
            while(true){
                admissionAttempts++;
                long submitBegin=slowFrames==null?0:slowFrames.beginSubmit();
                var attempt=offer==null?renderer.trySubmit(actual):lighting.trySubmitLighting(actual,NativeLightingControl.ConsumerScheduling.ORDERED,lease->{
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
                long submitEnd=submitBegin==0?0:System.nanoTime();
                ComponentTiming.count("delivery.admissionAttempts",1);
                if(slowFrames!=null&&attempt instanceof Renderer.FrameSubmitted value)
                    slowFrames.submitted(value.submission(),submitBegin,submitEnd);
                if(attempt instanceof Renderer.FrameSubmitted value){
                    submission=value.submission();
                    // Poll while the frame submission is still the newest native
                    // work. The scheduled-output path returns through the ordered
                    // lease callback and never reaches the synchronous acquire loop.
                     if (OpticalDiagnostics.ENABLED) OpticalDiagnostics.indirectChain("submit-accepted",
                            "requestedSequence",actual.sequence(),"submission",submission,
                            "frameSequence",actual.sequence(),"sceneRevision",actual.minimumSceneRevision(),
                            "plan",requested,"admissionAttempts",admissionAttempts,
                            "submitWaitMs",(System.nanoTime()-admissionStarted)/1_000_000.0);
                    if(!startupComplete)startupStage(StartupStage.ACQUIRE);
                    break;
                }
                if(asyncClosing)throw new CancellationException("Client shutdown stopped lighting frame admission");
                pause(deadline);
            }
            ComponentTiming.end("api.traceSubmit",admissionStarted);
            if(offer!=null){
                var result=offer.join();
                // Ordered delivery bypasses acquireLightingFrame(), so collect the
                // monitor after the committed lease is available on the owner thread.
                 if (OpticalDiagnostics.ENABLED)
                     captureOpticalNativeEvents(actual.sequence(),submission.scheduledSceneRevision());
                if(submission.frameSequence()!=actual.sequence()||submission.scheduledSceneRevision()!=actual.minimumSceneRevision())
                    throw new IllegalStateException("Committed lighting frame differs from its reservation");
                if(timing!=null)timing.acquired=System.nanoTime();
                return result;
            }
            // Submission can compile a new PSO. Start the output wait budget
            // only after the native frame has actually been admitted.
            deadline=System.nanoTime()+timeout.toNanos();
            long completionStarted=ComponentTiming.start();
            int outputPolls=0;
            while(true){
                outputPolls++;
                var packet=lighting.acquireLightingFrame();ComponentTiming.count("delivery.completionPolls",1);
                if(packet.isPresent()){
                    var lease=packet.get();
                    try{
                        var frame=lease.frame();
                         if (OpticalDiagnostics.ENABLED) captureOpticalNativeEvents(frame.sequence(),frame.sceneRevision());
                         if (OpticalDiagnostics.ENABLED) OpticalDiagnostics.indirectChain("output-acquired",
                                "requestedSequence",actual.sequence(),"submitted",submission,
                                "outputSequence",frame.sequence(),"outputGeneration",frame.generation(),
                                "outputSceneRevision",frame.sceneRevision(),"outputAttributeGeneration",frame.attributeGeneration(),
                                "outputExtent",frame.width()+"x"+frame.height(),"outputEncoding",frame.encoding(),
                                "outputClock",frame.clock(),"outputPlanes",frame.planes(),
                                "readyFence",Long.toUnsignedString(frame.fenceHandle()),"readyValue",frame.readyValue(),
                                "completionValue",frame.completionValue(),"outputPolls",outputPolls,
                                "acquireWaitMs",(System.nanoTime()-completionStarted)/1_000_000.0);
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
            }catch(RuntimeException|Error failure){
                 if (OpticalDiagnostics.ENABLED) OpticalDiagnostics.indirectChain("submit-or-acquire-failed",
                        "sequence",request.sequence(),"sceneRevision",revision,"plan",requested,
                        "request",request,"exception",failure.getClass().getName()+":"+failure.getMessage());
                if(offer!=null)offer.completeExceptionally(failure);throw failure;
            }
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
            await(owner.submit(()->{
                try{if(renderer!=null)renderer.close();}
                finally{if(slowFrames!=null)slowFrames.close();}
                return null;
            }));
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
