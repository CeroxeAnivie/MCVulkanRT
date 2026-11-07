package top.ceroxe.mcvulkanrt.diagnostics;

import jdk.jfr.*;
import java.nio.file.*;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import top.ceroxe.mcvulkanrt.MCVulkanRTClient;
import top.ceroxe.mcvulkanrt.bridge.TerrainBridge;
import top.ceroxe.mcvulkanrt.renderer.TerrainRenderer;
import top.ceroxe.rt.renderer.api.Renderer;

/** Bounded JFR captures retain frame provenance, CPU samples, GC and provider GPU/dispatch evidence. */
public final class CostRecording {
    private static Recording recording;
    private static long lastState;
    private static boolean announced;
    private CostRecording() {}
    public static boolean running() { return recording != null; }
    public static void start() {
        if(!RenderCosts.deep()||recording!=null) return;
        try {
            Path dir=Path.of(System.getProperty("mcvulkanrt.costDiagnosticDir","diagnostics/render-cost/"+LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")))).toAbsolutePath();
            System.setProperty("mcvulkanrt.costDiagnosticDir",dir.toString());Files.createDirectories(dir);
            recording=new Recording(Configuration.getConfiguration("default"));
            recording.setName("MCVulkanRT-render-cost");recording.setToDisk(true);
            recording.setMaxSize(64L*1024*1024);recording.setMaxAge(Duration.ofMinutes(10));
            recording.setDestination(dir.resolve("render-cost.jfr"));recording.setDumpOnExit(true);
            recording.enable("jdk.ExecutionSample").withPeriod(Duration.ofMillis(20));
            recording.enable("jdk.NativeMethodSample").withPeriod(Duration.ofMillis(20));
            recording.enable("jdk.ObjectAllocationSample").with("throttle","100/s");
            recording.enable("jdk.ThreadPark").withThreshold(Duration.ofMillis(10));
            recording.enable("jdk.JavaMonitorEnter").withThreshold(Duration.ofMillis(10));
            if (Boolean.getBoolean("mcvulkanrt.nativeMemoryProfile")) {
                recording.enable("jdk.NativeMemoryUsage").withPeriod(Duration.ofSeconds(1)).withoutStackTrace();
                recording.enable("jdk.NativeMemoryUsageTotal").withPeriod(Duration.ofSeconds(1)).withoutStackTrace();
                recording.enable("jdk.DirectBufferStatistics").withPeriod(Duration.ofSeconds(1)).withoutStackTrace();
            }
            recording.enable("top.ceroxe.rt.FrameDispatch").withoutStackTrace();
            recording.enable("mcvulkanrt.CostState").withoutStackTrace();
            recording.enable("mcvulkanrt.NativeSubmit").withoutStackTrace();
            recording.enable("mcvulkanrt.SceneChange").withoutStackTrace();
            recording.enable("mcvulkanrt.ReuseDecision").withoutStackTrace();
            recording.enable("mcvulkanrt.MediumWorker").withoutStackTrace();
            recording.enable("mcvulkanrt.ResourceChange").withoutStackTrace();
            recording.start();
            Runtime.getRuntime().addShutdownHook(new Thread(CostRecording::close,"MCVulkanRT-cost-jfr-flush"));
            MCVulkanRTClient.LOG.info("RENDER_COST_JFR: {}, bounded=64MiB/10min; GPU dispatch and CPU/GC sampled separately",dir.resolve("render-cost.jfr"));
        } catch(Exception failure) {MCVulkanRTClient.LOG.warn("Render cost JFR could not start; CSV diagnostics remain available",failure);}
    }
    public static void close() {
        var active=recording;
        if(active==null) return;
        recording=null;
        announced=false; lastState=0;
        try {active.stop();active.close();} catch(IllegalStateException ignored) {}
    }
    /** Called at most once a second, with the collection cost accounted explicitly. */
    public static void state(Renderer renderer,top.ceroxe.mcvulkanrt.bridge.CameraFrame camera) {
        if(!RenderCosts.deep()||System.nanoTime()-lastState<1_000_000_000L)return;
        state(renderer.diagnostics(),camera);
    }
    /** Immutable provider state can cross the API owner boundary; Minecraft reads remain local. */
    public static void state(top.ceroxe.rt.renderer.api.RendererDiagnostics diagnostics,top.ceroxe.mcvulkanrt.bridge.CameraFrame camera) {
        if(!RenderCosts.deep()||System.nanoTime()-lastState<1_000_000_000L) return;
        lastState=System.nanoTime();
        try(var scope=RenderCosts.begin(RenderCosts.Stage.DIAGNOSTIC_STATE)) {
            var e=new State();if(!e.isEnabled()) return;
            e.begin();
            var client=net.minecraft.client.Minecraft.getInstance();
            var medium=top.ceroxe.mcvulkanrt.medium.MediumWorld.statistics();
            var gpu=diagnostics.frameGpuTiming();
            var matrix=camera.cameraToWorld();e.x=matrix[3];e.y=matrix[7];e.z=matrix[11];e.cameraSequence=camera.sequence;
            e.sceneRevision=diagnostics.latestAcceptedSceneRevision();
            e.submittedSequence=diagnostics.latestSubmittedFrameSequence();e.completedSequence=diagnostics.latestCompletedFrameSequence();
            e.mediumRevision=top.ceroxe.mcvulkanrt.medium.MediumWorld.revision();
            e.mediumSections=medium.sections();e.mediumInterfaces=medium.interfaces();e.mediumTriangles=medium.triangles();
            e.mediumProfiles=medium.profiles();e.mediumCells=medium.cachedCells();e.mediumPending=medium.pending();e.mediumBytes=medium.ownedArrayBytes();
            var terrain=TerrainBridge.snapshot();
            if(terrain!=null) for(var s:terrain.sections()) {e.terrainTriangles+=s.mesh().indexCount()/3;e.terrainBytes+=s.mesh().ownedArrayBytes();}
            var capture=top.ceroxe.mcvulkanrt.bridge.CompiledTerrainStream.captureWork();
            e.terrainCommits=capture.commits();e.terrainExactMeshReuses=capture.exactMeshReuses();
            e.terrainUnchangedCommits=capture.unchangedCommits();
            e.residentMeshes=diagnostics.residentMeshes();e.residentInstances=diagnostics.residentInstances();
            e.traced=TerrainRenderer.tracedFrames();e.reused=TerrainRenderer.reusedFrames();
            e.blockLights=top.ceroxe.mcvulkanrt.lighting.ClientBlockLights.index().sourceCount();
            e.pendingLightChunks=top.ceroxe.mcvulkanrt.lighting.ClientBlockLights.pendingChunks();
            e.entityLights=top.ceroxe.mcvulkanrt.lighting.ClientDynamicLights.entitySources();
            e.itemLights=top.ceroxe.mcvulkanrt.lighting.ClientDynamicLights.itemSources();
            e.particleLights=top.ceroxe.mcvulkanrt.lighting.ClientDynamicLights.particleSources();
            e.layerLights=top.ceroxe.mcvulkanrt.lighting.ClientDynamicLights.layerSources();
            e.beamLights=top.ceroxe.mcvulkanrt.lighting.ClientDynamicLights.beamSources();
            e.rejectedLights=top.ceroxe.mcvulkanrt.lighting.ClientDynamicLights.rejectedSources();
            e.gpuSamples=gpu.completedSamples();e.gpuDropped=gpu.droppedSamples();e.gpuFailed=gpu.failedSamples();
            e.lifetimeTraceNs=gpu.averageTraceNanos();e.lifetimePostTraceNs=gpu.averagePostTraceNanos();e.lifetimeTotalNs=gpu.averageTotalNanos();
            e.nativeWidth=client.gameRenderer.mainRenderTarget().width;e.nativeHeight=client.gameRenderer.mainRenderTarget().height;
            e.rtWidth=TerrainRenderer.shadowWidth();e.rtHeight=TerrainRenderer.shadowHeight();
            var quality=top.ceroxe.mcvulkanrt.renderer.LightingQuality.current();
            e.giSamples=quality.indirectSamples();e.scatteringSteps=quality.mediumTransport().scatteringSteps();
            e.interfaceLimit=quality.mediumTransport().maxInterfaceEvents();e.opticalSamples=quality.mediumTransport().opticalSamples();
            e.loadedChunks=client.level==null?0:client.level.getChunkSource().getLoadedChunksCount();
            e.throttle=client.getFramerateLimitTracker().getThrottleReason().toString();
            e.focused=org.lwjgl.glfw.GLFW.glfwGetWindowAttrib(client.getWindow().handle(),org.lwjgl.glfw.GLFW.GLFW_FOCUSED)!=0;
            e.iconified=org.lwjgl.glfw.GLFW.glfwGetWindowAttrib(client.getWindow().handle(),org.lwjgl.glfw.GLFW.GLFW_ICONIFIED)!=0;
            e.cpuFrameNs=(long)(top.ceroxe.mcvulkanrt.FrameTimings.current().fps()>0?1e9/top.ceroxe.mcvulkanrt.FrameTimings.current().fps():0);
            e.end();e.commit();
            if(!announced) {MCVulkanRTClient.LOG.info("RENDER_COST_STATE_READY: includes geometry/media growth, reuse, settings, light counts, focus/throttling, per-dispatch GPU timestamps");announced=true;}
        }
    }
    @Name("mcvulkanrt.CostState") @StackTrace(false)
    public static final class State extends Event {
        public double x,y,z;
        public long cameraSequence,sceneRevision,mediumRevision,submittedSequence,completedSequence;
        public long mediumTriangles,mediumBytes,terrainTriangles,terrainBytes,residentMeshes,residentInstances,traced,reused;
        public long terrainCommits,terrainExactMeshReuses,terrainUnchangedCommits;
        public long gpuSamples,gpuDropped,gpuFailed,lifetimeTraceNs,lifetimePostTraceNs,lifetimeTotalNs,cpuFrameNs;
        public int mediumSections,mediumInterfaces,mediumProfiles,mediumCells,mediumPending,loadedChunks;
        public int blockLights,pendingLightChunks,entityLights,itemLights,particleLights,layerLights,beamLights,rejectedLights;
        public int nativeWidth,nativeHeight,rtWidth,rtHeight,giSamples,scatteringSteps,interfaceLimit,opticalSamples;
        public boolean focused,iconified;
        public String throttle;
    }
}
