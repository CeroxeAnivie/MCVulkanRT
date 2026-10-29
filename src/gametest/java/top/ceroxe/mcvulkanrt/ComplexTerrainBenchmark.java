package top.ceroxe.mcvulkanrt;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Set;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.worldselection.WorldCreationUiState;
import net.minecraft.client.InactivityFpsLimit;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.level.ChunkTrackingView;
import net.minecraft.util.Mth;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import top.ceroxe.mcvulkanrt.benchmark.FrameProbe;
import top.ceroxe.mcvulkanrt.benchmark.RealtimeWindow;
import top.ceroxe.mcvulkanrt.bridge.TerrainBridge;
import top.ceroxe.mcvulkanrt.bridge.TerrainFrame;

/** Reproducible, isolated world benchmark; never included in the production mod. */
final class ComplexTerrainBenchmark {
    private static final Path OUTPUT = Path.of("benchmark");
    private static final boolean VISIBLE_MOTION = Boolean.getBoolean("mcvulkanrt.visibleMotionDemo");
    private static final int MOTION_TICKS = Integer.getInteger("mcvulkanrt.benchmarkTicks",VISIBLE_MOTION ? 1200 : 300);
    private static volatile boolean motionRunning;
    private static int motionTicks;

    static {
        ClientTickEvents.END_CLIENT_TICK.register(ComplexTerrainBenchmark::moveAndTurn);
    }
    static void run(ClientGameTestContext context) {
        String previousDisabled = System.getProperty("mcvulkanrt.disabled");
        System.setProperty("mcvulkanrt.disabled", Boolean.toString(!Boolean.getBoolean("mcvulkanrt.rtOnly")));
        context.runOnClient(client -> {
            if (VISIBLE_MOTION) {
                org.lwjgl.glfw.GLFW.glfwShowWindow(client.getWindow().handle());
                org.lwjgl.glfw.GLFW.glfwFocusWindow(client.getWindow().handle());
                client.getWindow().setTitle("MCVulkanRT · 正在加载动态移动演示，加载完成后自动巡航60秒");
                RenderStatus.demonstration("动态演示：正在加载，尚未开始移动");
            }
            int benchmarkFpsLimit=net.minecraft.client.Options.UNLIMITED_FRAMERATE_CUTOFF;
            client.options.framerateLimit().set(benchmarkFpsLimit);
            client.options.enableVsync().set(false);
            MCVulkanRTClient.LOG.info("BENCHMARK_FRAME_LIMIT: requested=unlimited, configured={}, vsync={}",
                    client.options.framerateLimit().get(),client.options.enableVsync().get());
            client.options.inactivityFpsLimit().set(InactivityFpsLimit.MINIMIZED);
            client.options.renderDistance().set(12);
            client.options.simulationDistance().set(5);
            client.options.cloudStatus().set(net.minecraft.client.CloudStatus.OFF);
            client.options.vignette().set(false);
            client.options.chatVisibility().set(net.minecraft.world.entity.player.ChatVisiblity.HIDDEN);
            client.options.maxAnisotropyBit().set(4);
            client.options.textureFiltering().set(net.minecraft.client.TextureFilteringMethod.ANISOTROPIC);
        });
        try (var world = context.worldBuilder().adjustSettings(creator -> {
            var preset = creator.getSettings().worldgenLoadContext().lookupOrThrow(Registries.WORLD_PRESET)
                    .getOrThrow(WorldPresets.AMPLIFIED);
            creator.setWorldType(new WorldCreationUiState.WorldTypeEntry(preset));
            creator.setSeed("20261025");
        }).create()) {
            try {
                world.getServer().runCommand("gamemode spectator @a");
                world.getServer().runCommand("time set 9000");
                world.getServer().runCommand("gamerule minecraft:advance_time false");
                world.getServer().runCommand("gamerule minecraft:advance_weather false");
                world.getServer().runCommand("weather clear");
                view(context, world, 0, 0, 135, "valley");
                if(Boolean.getBoolean("mcvulkanrt.cpuPerformanceCheck")) {
                    String codeSource=top.ceroxe.mcvulkanrt.bridge.AtlasReader.class.getProtectionDomain().getCodeSource().getLocation().toString();
                    boolean baseline=Boolean.getBoolean("mcvulkanrt.cpuBaseline");
                    MCVulkanRTClient.LOG.info("MC_CPU_CODE_SOURCE: baseline={}, source={}",baseline,codeSource);
                    if(baseline&&!codeSource.contains("mc-cpu-baseline-05fa8c67.jar"))
                        throw new AssertionError("Baseline must load the frozen pre-fix mod JAR: "+codeSource);
                    if(!Boolean.getBoolean("mcvulkanrt.cpuBaseline")) context.runOnClient(client->{
                        try(var atlas=new top.ceroxe.mcvulkanrt.bridge.AtlasReader()) {
                            atlas.poll(TerrainBridge.snapshot(),new top.ceroxe.mcvulkanrt.bridge.FeatureGeometry.Frame(0,0,0,java.util.List.of(),true));
                            MCVulkanRTClient.LOG.info("MC_CPU_ATLAS_EQUIVALENCE_OK: checks={}",atlas.validateLookup());
                        }
                    });
                    measure(context,"cpu-static",Integer.getInteger("mcvulkanrt.benchmarkWidth",1920),Integer.getInteger("mcvulkanrt.benchmarkHeight",1080),true);
                    measureMotion(context,true);
                    MCVulkanRTClient.LOG.info("MC_FRAME_PIPELINE: {}",top.ceroxe.mcvulkanrt.renderer.TerrainRenderer.pipelineStatistics());
                    if(Boolean.getBoolean("mcvulkanrt.cpuCorrectnessCheck")) LightingArtifactChecks.run(context,"cpu-optimized-route-end");
                    top.ceroxe.mcvulkanrt.diagnostics.CostRecording.close();
                    MCVulkanRTClient.LOG.info("MC_CPU_PERFORMANCE_CHECK_OK");return;
                }
                if(Boolean.getBoolean("mcvulkanrt.mediumCostProfile")) {
                    profileMediumCost(context);return;
                }
                if(Boolean.getBoolean("mcvulkanrt.opticalSegmentProfile")) {
                    profileOpticalSegments(context);return;
                }
                if(Boolean.getBoolean("mcvulkanrt.mixedLoadOnly")) {
                    LoadStressChecks.run(context,world);
                    return;
                }
                if(Boolean.getBoolean("mcvulkanrt.lightingArtifactCheck")) {
                    LightingArtifactChecks.run(context);
                    for(var point:new double[][]{{-55.87,81,6.48,171,38},{338.66,79,-116.44,339,38}}) {
                        System.setProperty("mcvulkanrt.disabled","true");
                        world.getServer().runOnServer(server->{
                            var player=server.getPlayerList().getPlayers().getFirst();
                            player.teleportTo(server.overworld(),point[0],point[1],point[2],Set.of(),(float)point[3],(float)point[4],true);
                        });
                        awaitStable(context,"lighting-route",3,2400);
                        LightingArtifactChecks.run(context,point[0]<0 ? "cliff" : "shore");
                    }
                    return;
                }
                if (Boolean.getBoolean("mcvulkanrt.motionProbe")) {
                    measureMotionPair(context, world);
                    if(Boolean.getBoolean("mcvulkanrt.loadStress")) LoadStressChecks.run(context,world);
                    MCVulkanRTClient.LOG.info("MCVULKANRT_MOTION_PROBE_OK");
                    return;
                }
                if (VISIBLE_MOTION) {
                    measureMotion(context, true);
                    MCVulkanRTClient.LOG.info("MCVULKANRT_VISIBLE_MOTION_OK");
                    return;
                }
                if (Boolean.getBoolean("mcvulkanrt.resizeControl")) {
                    context.runOnClient(client -> client.getWindow().setWindowed(1920, 1080));
                    context.waitFor(client -> client.gameRenderer.mainRenderTarget().width == 1920
                            && client.gameRenderer.mainRenderTarget().height == 1080, 200);
                    waitSeconds(context, 5);
                    context.takeScreenshot("complex-native-resize-control");
                    MCVulkanRTClient.LOG.info("MCVULKANRT_NATIVE_RESIZE_CONTROL_OK: renderer never opened");
                }
                int width = Integer.getInteger("mcvulkanrt.benchmarkWidth", 960);
                int height = Integer.getInteger("mcvulkanrt.benchmarkHeight", 540);
                measurePair(context, "valley", width, height);
                if (Boolean.getBoolean("mcvulkanrt.performanceProbe")) {
                    MCVulkanRTClient.LOG.info("MCVULKANRT_PERFORMANCE_PROBE_OK");
                    return;
                }
                measureMotionPair(context, world);
                System.setProperty("mcvulkanrt.disabled", "true");
                view(context, world, 96, 64, -35, "ridge");
                measurePair(context, "ridge", width, height);
                if (Boolean.getBoolean("mcvulkanrt.validateResize")) resizeRoundTrip(context, width, height);
                MCVulkanRTClient.LOG.info("MCVULKANRT_COMPLEX_BENCHMARK_OK: seed=20261025, preset=amplified, distance=12");
            } finally {
                context.runOnClient(client -> FrameProbe.stopIfRunning());
                RenderStatus.demonstration(null);
                if (previousDisabled == null) System.clearProperty("mcvulkanrt.disabled");
                else System.setProperty("mcvulkanrt.disabled", previousDisabled);
                // Stop while Fabric can still service the server-thread barrier;
                // disconnecting first can make IntegratedServer.halt wait on the test scheduler.
                world.getServer().runOnServer(server->server.halt(false));
            }
        }
    }
    private static void view(ClientGameTestContext context, TestSingleplayerContext world,
            int dx, int dz, float yaw, String name) {
        world.getServer().runOnServer(server -> {
            var player = server.getPlayerList().getPlayers().getFirst();
            int x = player.blockPosition().getX() + dx, z = player.blockPosition().getZ() + dz;
            var level = server.overworld();
            if (name.equals("ridge")) {
                int centerX = player.blockPosition().getX(), centerZ = player.blockPosition().getZ(), peak = Integer.MIN_VALUE;
                for (int sx = -128; sx <= 128; sx += 32) for (int sz = -128; sz <= 128; sz += 32) {
                    int candidateX = centerX + sx, candidateZ = centerZ + sz;
                    level.getChunk(candidateX >> 4, candidateZ >> 4);
                    int h = level.getHeight(Heightmap.Types.WORLD_SURFACE, candidateX, candidateZ);
                    if (h > peak) { peak = h; x = candidateX; z = candidateZ; }
                }
            }
            level.getChunk(x >> 4, z >> 4);
            double y = level.getHeight(Heightmap.Types.WORLD_SURFACE, x, z) + 16;
            player.teleportTo(level, x + .5, y, z + .5, Set.of(), yaw, 45, true);
            MCVulkanRTClient.LOG.info("BENCHMARK_VIEW: name={}, position=({}, {}, {}), yaw={}, pitch=45", name, x + .5, y, z + .5, yaw);
        });
        awaitStable(context, name, 5, 2400);
    }

    static void awaitStable(ClientGameTestContext context, String name, int seconds, int timeoutTicks) {
        int[] previousChunks = {-1};
        long[] stableSince = {System.nanoTime()};
        context.waitFor(client -> {
            int chunks = client.level.getChunkSource().getLoadedChunksCount();
            long now = System.nanoTime();
            if (chunks != previousChunks[0] || !client.levelRenderer.hasRenderedAllSections()
                    || chunks < 300 || missingViewChunks(client) != 0) {
                previousChunks[0] = chunks; stableSince[0] = now;
            }
            return now - stableSince[0] >= seconds * 1_000_000_000L;
        }, timeoutTicks);
        context.runOnClient(client -> MCVulkanRTClient.LOG.info(
                "BENCHMARK_READY: view={}, loadedChunks={}, renderDistance={}, hasRenderedAllSections={}, throttle={}, heapLimitMiB={}, missingViewChunks={}",
                name, client.level.getChunkSource().getLoadedChunksCount(), client.options.getEffectiveRenderDistance(),
                client.levelRenderer.hasRenderedAllSections(), client.getFramerateLimitTracker().getThrottleReason(),
                Runtime.getRuntime().maxMemory() / 1048576, missingViewChunks(client)));
    }

    private static int missingViewChunks(Minecraft client) {
        var center = client.player.chunkPosition();
        int radius = client.options.getEffectiveRenderDistance(), missing = 0;
        for (int x = center.x() - radius - 1; x <= center.x() + radius + 1; x++) {
            for (int z = center.z() - radius - 1; z <= center.z() + radius + 1; z++) {
                if (ChunkTrackingView.isInViewDistance(center.x(), center.z(), radius, x, z)
                        && client.level.getChunkSource().getChunk(x, z, ChunkStatus.FULL, false) == null) missing++;
            }
        }
        return missing;
    }

    private static void resizeRoundTrip(ClientGameTestContext context, int width, int height) {
        for (int[] extent : new int[][]{{1920, 1080}, {width, height}}) {
            context.runOnClient(client -> client.getWindow().setWindowed(extent[0], extent[1]));
            long before = top.ceroxe.mcvulkanrt.renderer.TerrainRenderer.deliveredFrames();
            context.waitFor(client -> client.gameRenderer.mainRenderTarget().width == extent[0]
                    && client.gameRenderer.mainRenderTarget().height == extent[1]
                    && top.ceroxe.mcvulkanrt.renderer.TerrainRenderer.deliveredFrames() >= before + 5
                    && RenderStatus.current().mode() == RenderStatus.Mode.ACTIVE, 600);
            MCVulkanRTClient.LOG.info("RT_RESIZE_OK: extent={}x{}, delivered={}", extent[0], extent[1],
                    top.ceroxe.mcvulkanrt.renderer.TerrainRenderer.deliveredFrames());
        }
    }

    private static void measureMotionPair(ClientGameTestContext context, TestSingleplayerContext world) {
        if (Boolean.getBoolean("mcvulkanrt.rtOnly")) {
            measureMotion(context,true);
            return;
        }
        Position origin = context.computeOnClient(ComplexTerrainBenchmark::position);
        measureMotion(context, false);
        world.getServer().runOnServer(server -> {
            var player = server.getPlayerList().getPlayers().getFirst();
            player.teleportTo(server.overworld(), origin.x(), origin.y(), origin.z(), Set.of(),
                    origin.yaw(), origin.pitch(), true);
        });
        awaitStable(context, "motion-repeat", 5, 2400);
        measureMotion(context, true);
    }

    private static void measureMotion(ClientGameTestContext context, boolean rt) {
        System.setProperty("mcvulkanrt.disabled", Boolean.toString(!rt));
        context.waitFor(client -> RenderStatus.current().mode() == (rt ? RenderStatus.Mode.ACTIVE : RenderStatus.Mode.DISABLED), 600);
        Position start = context.computeOnClient(ComplexTerrainBenchmark::position);
        var startImage = VISIBLE_MOTION ? context.takeScreenshot("visible-motion-start") : null;
        context.runOnClient(client -> {
            if (VISIBLE_MOTION) {
                org.lwjgl.glfw.GLFW.glfwShowWindow(client.getWindow().handle());
                org.lwjgl.glfw.GLFW.glfwFocusWindow(client.getWindow().handle());
                client.getWindow().setTitle("MCVulkanRT · 动态巡航中：真实前进与转向，持续60秒");
            }
            client.player.getAbilities().setFlyingSpeed(.04f);
            client.player.setXRot(38);
            motionTicks = 0;
            motionRunning = true;
            FrameProbe.start(rt, true);
            MCVulkanRTClient.LOG.info("MOTION_START: rt={}, position={}, loadedChunks={}, scene={}",
                    rt, position(client), client.level.getChunkSource().getLoadedChunksCount(), describeScene());
        });
        try {
            RealtimeWindow.run(java.time.Duration.ofSeconds(MOTION_TICKS / 20 + 30), () -> !motionRunning);
        } finally {
            context.runOnClient(ComplexTerrainBenchmark::stopMotion);
        }
        Position end = context.computeOnClient(ComplexTerrainBenchmark::position);
        FrameProbe.Result result = context.computeOnClient(client -> FrameProbe.stop());
        int distance = (int)Math.round(Math.hypot(end.x() - start.x(), end.z() - start.z()));
        MCVulkanRTClient.LOG.info("MOTION_RESULT: rt={}, ticks={}, distanceBlocks={}, start={}, end={}, {}",
                rt, motionTicks, distance, start, end, result.summary());
        write("dynamic-motion-" + (rt ? "rt" : "native"), "start=" + start + ", end=" + end + ", distanceBlocks=" + distance, result);
        if (VISIBLE_MOTION) {
            var endImage = context.takeScreenshot("visible-motion-end");
            ShadowVisualChecks.compareMovement(startImage, endImage);
        }
        if (distance < 64) throw new AssertionError("Player did not cross enough terrain during motion: " + distance + " blocks");
        if (result.unexpectedFrames() != 0 || result.fallbackFrames() != 0) {
            throw new AssertionError("Unexpected RT state during continuous movement: " + result.summary());
        }

        if (!rt) return;

        awaitStable(context, "dynamic-end", 5, 2400);
        context.waitFor(client -> RenderStatus.current().mode() == RenderStatus.Mode.ACTIVE, 600);
        String rtScene = context.computeOnClient(client -> describeScene());
        if (!rtScene.startsWith("complete=true") || RenderStatus.current().sections() == 0) {
            throw new AssertionError("RT scene did not converge to a complete loaded terrain snapshot: " + rtScene);
        }
        MCVulkanRTClient.LOG.info("DYNAMIC_END_READY: loadedChunks={}, scene={}",
                context.computeOnClient(client -> client.level.getChunkSource().getLoadedChunksCount()), rtScene);
        context.takeScreenshot("dynamic-end-rt");
        System.setProperty("mcvulkanrt.disabled", "true");
        context.waitFor(client -> RenderStatus.current().mode() == RenderStatus.Mode.DISABLED, 120);
        context.takeScreenshot("dynamic-end-native");
        System.setProperty("mcvulkanrt.disabled", "false");
        context.waitFor(client -> RenderStatus.current().mode() == RenderStatus.Mode.ACTIVE, 600);
    }

    private static void moveAndTurn(Minecraft client) {
        if (!motionRunning || client.player == null || client.level == null) return;
        client.options.keyUp.setDown(true);
        client.options.keySprint.setDown(true);
        client.player.setYRot(client.player.getYRot() + .24f);
        client.player.setXRot(38);
        int x = Mth.floor(client.player.getX()), z = Mth.floor(client.player.getZ());
        double targetY = client.level.getHeight(Heightmap.Types.WORLD_SURFACE, x, z) + 16;
        double nextY = client.player.getY() + Math.clamp(targetY - client.player.getY(), -1.0, 1.0);
        client.player.setPos(client.player.getX(), nextY, client.player.getZ());
        if (motionTicks % 50 == 0) MCVulkanRTClient.LOG.info(
                "MOTION_POINT: tick={}, position={}, loadedChunks={}, renderedAllSections={}, scene={}",
                motionTicks, position(client), client.level.getChunkSource().getLoadedChunksCount(),
                client.levelRenderer.hasRenderedAllSections(), describeScene());
        if (++motionTicks >= MOTION_TICKS) stopMotion(client);
        if (VISIBLE_MOTION && motionTicks % 5 == 0) RenderStatus.demonstration(String.format(Locale.ROOT,
                "自动巡航 %.1f/60s | XYZ %.1f %.1f %.1f | 朝向 %.1f°",
                motionTicks / 20.0, client.player.getX(), client.player.getY(), client.player.getZ(), client.player.getYRot()));
    }

    private static void stopMotion(Minecraft client) {
        motionRunning = false;
        client.options.keyUp.setDown(false);
        client.options.keySprint.setDown(false);
    }

    private static Position position(Minecraft client) {
        return new Position(client.player.getX(), client.player.getY(), client.player.getZ(),
                client.player.getYRot(), client.player.getXRot());
    }

    private record Position(double x, double y, double z, float yaw, float pitch) {}
    private static void measurePair(ClientGameTestContext context, String view, int width, int height) {
        context.waitFor(client -> client.gameRenderer.mainRenderTarget().width == width
                && client.gameRenderer.mainRenderTarget().height == height, 200);
        if (!Boolean.getBoolean("mcvulkanrt.rtOnly")) measure(context, view, width, height, false);
        measure(context, view, width, height, true);
    }
    /** Same-process full-quality comparison; no reused frames or lower-quality lanes. */
    private static void profileOpticalSegments(ClientGameTestContext context) {
        String reuse=System.getProperty("mcvulkanrt.disableMaskReuse"),unbounded=System.getProperty("mcvulkanrt.unboundedOpticalSegments"),
                reference=System.getProperty("mcvulkanrt.referenceOpticalTraversal");
        int width=Integer.getInteger("mcvulkanrt.benchmarkWidth",1920),height=Integer.getInteger("mcvulkanrt.benchmarkHeight",1080);
        try {
            System.setProperty("mcvulkanrt.disableMaskReuse","true");
            context.waitFor(client->RenderStatus.current().mode()==RenderStatus.Mode.ACTIVE&&top.ceroxe.mcvulkanrt.medium.MediumWorld.ready(),72000);
            boolean equivalent=context.computeOnClient(client->OpticalSegmentChecks.runFrozen());
            for(String lane:new String[]{"unbounded-a","bounded-a","hardware-a","unbounded-b","bounded-b","hardware-b"}) {
                System.setProperty("mcvulkanrt.unboundedOpticalSegments",Boolean.toString(lane.startsWith("unbounded")));
                System.setProperty("mcvulkanrt.referenceOpticalTraversal",Boolean.toString(!lane.startsWith("hardware")));
                MCVulkanRTClient.LOG.info("OPTICAL_SEGMENT_DIAGNOSTIC: lane={}, settings={}, everyFrameFresh=true",lane,
                        top.ceroxe.mcvulkanrt.renderer.LightingQuality.current());
                measure(context,"optical-segment-"+lane,width,height,true);
            }
            if(!equivalent) throw new AssertionError("Optical performance data was collected, but image equivalence failed; do not accept this candidate");
        } finally {
            context.runOnClient(client -> {});
            if(reuse==null) System.clearProperty("mcvulkanrt.disableMaskReuse");else System.setProperty("mcvulkanrt.disableMaskReuse",reuse);
            if(unbounded==null) System.clearProperty("mcvulkanrt.unboundedOpticalSegments");else System.setProperty("mcvulkanrt.unboundedOpticalSegments",unbounded);
            if(reference==null) System.clearProperty("mcvulkanrt.referenceOpticalTraversal");else System.setProperty("mcvulkanrt.referenceOpticalTraversal",reference);
        }
    }
    /** Diagnostic ablation only: reduced lanes are never acceptance/default performance results. */
    private static void profileMediumCost(ClientGameTestContext context) {
        var original=top.ceroxe.mcvulkanrt.renderer.LightingQuality.current();
        String reuse=System.getProperty("mcvulkanrt.disableMaskReuse");
        int width=Integer.getInteger("mcvulkanrt.benchmarkWidth",1920),height=Integer.getInteger("mcvulkanrt.benchmarkHeight",1080);
        try {
            System.setProperty("mcvulkanrt.disableMaskReuse","true");
            for(String lane:new String[]{"full","gi-zero","scatter-one","gi-zero-scatter-one"}) {
                var quality=original;
                if(lane.startsWith("gi-zero")) quality=quality.withIndirectSamples(0);
                if(lane.contains("scatter-one")) quality=quality.withMediumTransport(quality.mediumTransport().withScatteringSteps(1));
                var settings=quality;
                context.runOnClient(client->top.ceroxe.mcvulkanrt.renderer.LightingQuality.set(settings));
                MCVulkanRTClient.LOG.info("MEDIUM_COST_DIAGNOSTIC: lane={}, settings={}, defaultAcceptance=false, everyFrameFresh=true",lane,settings);
                measure(context,"medium-profile-"+lane,width,height,true);
            }
        } finally {
            context.runOnClient(client->top.ceroxe.mcvulkanrt.renderer.LightingQuality.set(original));
            if(reuse==null) System.clearProperty("mcvulkanrt.disableMaskReuse");else System.setProperty("mcvulkanrt.disableMaskReuse",reuse);
        }
    }
    private static void measure(ClientGameTestContext context, String view, int width, int height, boolean rt) {
        System.setProperty("mcvulkanrt.disabled", Boolean.toString(!rt));
        context.waitFor(client -> {
            var status = RenderStatus.current();
            if (status.mode() == RenderStatus.Mode.FALLBACK) throw new AssertionError("RT failed: " + status);
            return status.mode() == (rt ? RenderStatus.Mode.ACTIVE : RenderStatus.Mode.DISABLED)
                    &&(!rt||top.ceroxe.mcvulkanrt.medium.MediumWorld.ready());
        }, 72000);
        waitSeconds(context, 3);
        String scene = context.computeOnClient(client -> describeScene());
        context.runOnClient(client -> FrameProbe.start(rt));
        waitSeconds(context, 8);
        FrameProbe.Result result = context.computeOnClient(client -> FrameProbe.stop());
        String name = view + "-" + width + "x" + height + (rt ? "-rt" : "-native");
        MCVulkanRTClient.LOG.info("BENCHMARK_RESULT: {}, {}, {}", name, scene, result.summary());
        if (result.unexpectedFrames() != 0) throw new AssertionError("Invalid sample state: " + result.summary());
        write(name, scene, result);
        context.takeScreenshot("complex-" + name);
    }
    private static String describeScene() {
        var terrain = TerrainBridge.snapshot();
        if (terrain == null) throw new IllegalStateException("No captured terrain");
        long triangles = 0, vertices = 0;
        for (var section : terrain.sections()) {
            triangles += section.mesh().indexCount() / 3;
            vertices += section.mesh().vertexCount;
        }
        return "complete=" + terrain.complete() + ", meshes=" + terrain.sections().size()
                + ", triangles=" + triangles + ", vertices=" + vertices+", media="+top.ceroxe.mcvulkanrt.medium.MediumWorld.statistics()
;
    }
    private static void waitSeconds(ClientGameTestContext context, int seconds) {
        RealtimeWindow.waitFor(java.time.Duration.ofSeconds(seconds));
    }
    private static void write(String name, String scene, FrameProbe.Result result) {
        try {
            Files.createDirectories(OUTPUT);
            Files.writeString(OUTPUT.resolve(name + ".txt"), name + "\n" + scene + "\n" + result.summary() + "\n", StandardCharsets.UTF_8);
            StringBuilder csv = new StringBuilder("frame,interval_ms\n");
            for (int i = 0; i < result.intervalsNs().length; i++) {
                csv.append(i).append(',').append(String.format(Locale.ROOT, "%.6f", result.intervalsNs()[i] / 1e6)).append('\n');
            }
            Files.writeString(OUTPUT.resolve(name + ".csv"), csv, StandardCharsets.UTF_8);
        } catch (IOException failure) { throw new IllegalStateException("Could not save benchmark", failure); }
    }
}
