package top.ceroxe.mcvulkanrt;

import top.ceroxe.mcvulkanrt.renderer.TerrainRenderer;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Locale;
import java.util.Set;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.fabric.impl.client.gametest.threading.ThreadingImpl;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.worldselection.WorldCreationUiState;
import net.minecraft.client.InactivityFpsLimit;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.level.ChunkTrackingView;
import net.minecraft.util.Mth;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import top.ceroxe.mcvulkanrt.benchmark.FrameProbe;
import top.ceroxe.mcvulkanrt.benchmark.RealtimeWindow;
import top.ceroxe.mcvulkanrt.benchmark.ReflectionTrace;
import top.ceroxe.mcvulkanrt.bridge.FrameDeliveryProbe;
import top.ceroxe.mcvulkanrt.bridge.TerrainBridge;
import top.ceroxe.mcvulkanrt.bridge.TerrainFrame;

/** Reproducible, isolated world benchmark; never included in the production mod. */
final class AcceptanceBenchmark {
    private static final Path OUTPUT = Path.of(System.getProperty("mcvulkanrt.benchmarkOutput","benchmark"));
    private static final boolean VISIBLE_MOTION = Boolean.getBoolean("mcvulkanrt.visibleMotionDemo");
    private static final boolean VISIBLE_ACCEPTANCE = Boolean.getBoolean("mcvulkanrt.visibleAcceptance");
    private static final boolean MANUAL_ONLY = VISIBLE_ACCEPTANCE && Boolean.getBoolean("mcvulkanrt.manualAcceptanceOnly");
    private static final boolean FAST_FLIGHT = Boolean.getBoolean("mcvulkanrt.fastFlight");
    private static final boolean NORMAL_TERRAIN = VISIBLE_ACCEPTANCE || Boolean.getBoolean("mcvulkanrt.normalTerrain");
    private static final boolean CREATIVE_MODE = VISIBLE_ACCEPTANCE || Boolean.getBoolean("mcvulkanrt.creativeBenchmark");
    private static final int RENDER_DISTANCE = Integer.getInteger("mcvulkanrt.benchmarkRenderDistance",MCVulkanRTClient.DEFAULT_RENDER_DISTANCE);
    private static final boolean SURVIVAL_ROUTE = !VISIBLE_ACCEPTANCE && !FAST_FLIGHT && Boolean.getBoolean("mcvulkanrt.inputContract");
    private static final int MOTION_TICKS = Integer.getInteger("mcvulkanrt.benchmarkTicks",VISIBLE_MOTION ? 1200 : 300);
    private static volatile boolean motionRunning;
    private static int motionTicks;
    private static int lastFlightJumpTick;
    private static final float[] WALK_DETOURS = {0, -25, 25, -50, 50, -80, 80, -120, 120, 180};
    private static float walkHeading;
    private static float walkGoalHeading;
    private static boolean walkJump;
    private static double walkX, walkZ, walkedBlocks;
    private static int stillTicks, longestStillTicks;

    static {
        ClientTickEvents.END_CLIENT_TICK.register(AcceptanceBenchmark::moveAndTurn);
    }
    static void probeSavedWorldStartup(ClientGameTestContext context, String save) {
        if (VISIBLE_ACCEPTANCE) throw new IllegalArgumentException("The saved-world startup probe must be hidden");
        long started = System.nanoTime();
        try {
            context.runOnClient(client -> {
                client.options.renderDistance().set(RENDER_DISTANCE);
                client.options.simulationDistance().set(5);
                client.options.pauseOnLostFocus = false;
                client.createWorldOpenFlows().openWorld(save, () -> { throw new AssertionError("World opening cancelled: " + save); });
            });
            awaitStartupAndFrames(context, started);
        } finally {
            disconnectAcceptanceWorld(context);
        }
    }
    private static void awaitStartupAndFrames(ClientGameTestContext context, long started) {
        long before = TerrainRenderer.deliveredFrames();
        long[] ready = {0};
        context.waitFor(client -> {
            var status = RenderStatus.current();
            if (status.mode() == RenderStatus.Mode.FALLBACK) {
                throw new AssertionError("RTXPT startup probe fell back: " + status.detail());
            }
            if (status.mode() != RenderStatus.Mode.ACTIVE) return false;
            if (ready[0] == 0) {
                ready[0] = (System.nanoTime() - started) / 1_000_000;
                MCVulkanRTClient.LOG.info("RTXPT_STARTUP_PROBE_READY: elapsedMs={}, sections={}, extent={}x{}, view={}, deliveredFrames={}",
                        ready[0], status.sections(), client.getWindow().getWidth(), client.getWindow().getHeight(),
                        client.options.renderDistance().get(), TerrainRenderer.deliveredFrames());
            }
            return TerrainRenderer.deliveredFrames() - before >= 60;
        }, 72000);
        MCVulkanRTClient.LOG.info("RTXPT_STARTUP_PROBE_PASSED: deliveredFrames={}", TerrainRenderer.deliveredFrames() - before);
    }
    static void run(ClientGameTestContext context) {
        String previousDisabled = System.getProperty("mcvulkanrt.disabled");
        System.setProperty("mcvulkanrt.disabled", Boolean.toString(!Boolean.getBoolean("mcvulkanrt.rtOnly")));
        context.runOnClient(client -> {
            if (VISIBLE_ACCEPTANCE) {
                int width=Integer.getInteger("mcvulkanrt.benchmarkWidth",2560);
                int height=Integer.getInteger("mcvulkanrt.benchmarkHeight",1600);
                // Window.setWindowed also leaves full-screen mode. Do this before
                // showing the manual window, even when saved options used it.
                client.options.fullscreen().set(false);
                client.getWindow().setWindowed(width,height);
            }
            if (VISIBLE_MOTION || (VISIBLE_ACCEPTANCE && !MANUAL_ONLY)) {
                org.lwjgl.glfw.GLFW.glfwShowWindow(client.getWindow().handle());
                org.lwjgl.glfw.GLFW.glfwFocusWindow(client.getWindow().handle());
                client.getWindow().setTitle(VISIBLE_ACCEPTANCE ? "MCVulkanRT · 人眼验收：正在加载，自动移动后交给你操作"
                        : "MCVulkanRT · 正在加载动态移动演示，加载完成后自动巡航60秒");
                MCVulkanRTClient.LOG.info(VISIBLE_ACCEPTANCE ? "人眼验收：正在加载地形" : "动态演示：正在加载，尚未开始移动");
            }
            int benchmarkFpsLimit=net.minecraft.client.Options.UNLIMITED_FRAMERATE_CUTOFF;
            client.options.framerateLimit().set(benchmarkFpsLimit);
            client.options.enableVsync().set(false);
            MCVulkanRTClient.LOG.info("BENCHMARK_FRAME_LIMIT: requested=unlimited, configured={}, vsync={}",
                    client.options.framerateLimit().get(),client.options.enableVsync().get());
            client.options.inactivityFpsLimit().set(InactivityFpsLimit.MINIMIZED);
            client.options.renderDistance().set(RENDER_DISTANCE);
            client.options.simulationDistance().set(5);
            client.options.cloudStatus().set(net.minecraft.client.CloudStatus.OFF);
            client.options.vignette().set(false);
            client.options.chatVisibility().set(VISIBLE_ACCEPTANCE ? net.minecraft.world.entity.player.ChatVisiblity.FULL
                    : net.minecraft.world.entity.player.ChatVisiblity.HIDDEN);
            client.options.maxAnisotropyBit().set(3);
            client.options.textureFiltering().set(net.minecraft.client.TextureFilteringMethod.ANISOTROPIC);
        });
        try (var cleanup = new AcceptanceCleanup(context, context.worldBuilder().adjustSettings(creator -> {
            var preset = creator.getSettings().worldgenLoadContext().lookupOrThrow(Registries.WORLD_PRESET)
                    .getOrThrow(NORMAL_TERRAIN ? WorldPresets.NORMAL : WorldPresets.AMPLIFIED);
            creator.setWorldType(new WorldCreationUiState.WorldTypeEntry(preset));
            creator.setSeed("20261025");
            if (SURVIVAL_ROUTE || CREATIVE_MODE) {
                creator.setGameMode(SURVIVAL_ROUTE ? WorldCreationUiState.SelectedGameMode.SURVIVAL
                        : WorldCreationUiState.SelectedGameMode.CREATIVE);
                creator.setAllowCommands(true);
            }
        }).create())) {
            var world = cleanup.world();
                String gameMode=SURVIVAL_ROUTE ? "survival" : CREATIVE_MODE ? "creative" : "spectator";
                world.getServer().runCommand("gamemode "+gameMode+" @a");
                MCVulkanRTClient.LOG.info("BENCHMARK_GAME_MODE: {}",gameMode);
                world.getServer().runCommand("time set 9000");
                world.getServer().runCommand("gamerule minecraft:advance_time false");
                world.getServer().runCommand("gamerule minecraft:advance_weather false");
                world.getServer().runCommand("weather clear");
                if (Boolean.getBoolean("mcvulkanrt.rainShadowsAcceptance")) {
                    rainShadows(context, world);
                    if (VISIBLE_ACCEPTANCE) holdForVisualInspection(context);
                    return;
                }
                long startupProbeStarted = System.nanoTime();
                view(context, world, 0, 0, 135, "valley");
                if (Boolean.getBoolean("mcvulkanrt.startupCacheProbe")) {
                    awaitStartupAndFrames(context, startupProbeStarted);
                    return;
                }
                if(Boolean.getBoolean("mcvulkanrt.reloadRegression")) {
                    resourceReloadRegression(context);
                    return;
                }
                if(MANUAL_ONLY){
                    context.waitFor(client -> RenderStatus.current().mode()==RenderStatus.Mode.ACTIVE,72000);
                    holdForVisualInspection(context);
                    return;
                }
                measure(context,"stationary",Integer.getInteger("mcvulkanrt.benchmarkWidth",2560),Integer.getInteger("mcvulkanrt.benchmarkHeight",1600),true);
                if (Boolean.getBoolean("mcvulkanrt.cameraShakeOnly")) {
                    measureCameraShake(context);
                    if (VISIBLE_ACCEPTANCE && !Boolean.getBoolean("mcvulkanrt.closeAfterCameraShake"))
                        holdForVisualInspection(context);
                    return;
                }
                measureMotion(context,true);
                if(Boolean.getBoolean("mcvulkanrt.cameraShakeTest")) measureCameraShake(context);
                if(Boolean.getBoolean("mcvulkanrt.heightMotionTest")) measureHeightMotion(context);
                if(VISIBLE_ACCEPTANCE)holdForVisualInspection(context);
                MCVulkanRTClient.LOG.info("MATCHED_LOAD_COMPLETE: normal seed=20261025 creative speed=.12 ticks={} time=9000 weather=clear view={} simulation=5 native={}x{} shadow={}x{} scale={}",
                        MOTION_TICKS,RENDER_DISTANCE,Integer.getInteger("mcvulkanrt.benchmarkWidth",2560),
                        Integer.getInteger("mcvulkanrt.benchmarkHeight",1600),
                        top.ceroxe.mcvulkanrt.renderer.TerrainRenderer.shadowWidth(),top.ceroxe.mcvulkanrt.renderer.TerrainRenderer.shadowHeight(),
                        top.ceroxe.mcvulkanrt.renderer.ShadowSampling.SCALE);
        } finally {
            if (previousDisabled == null) System.clearProperty("mcvulkanrt.disabled");
            else System.setProperty("mcvulkanrt.disabled", previousDisabled);
        }
    }

    private record AcceptanceCleanup(ClientGameTestContext context, TestSingleplayerContext world) implements AutoCloseable {
        @Override public void close() {
            disconnectAcceptanceWorld(context);
        }
    }
    static void disconnectAcceptanceWorld(ClientGameTestContext context) {
        if (!ThreadingImpl.clientCanAcceptTasks || !ThreadingImpl.isClientRunning) return;
        context.runOnClient(client -> FrameProbe.stopIfRunning());
        var client = context.computeOnClient(instance -> instance);
        var disconnected = client.submit(() -> client.disconnect(new TitleScreen(), false));
        RealtimeWindow.run(Duration.ofMinutes(2), () -> disconnected.isDone() && !ThreadingImpl.isServerRunning);
        disconnected.join();
    }
    private static void rainShadows(ClientGameTestContext context, TestSingleplayerContext world) {
        world.getServer().runCommand("gamerule minecraft:send_command_feedback false");
        world.getServer().runCommand("time set 8200");
        world.getServer().runCommand("weather rain 100000");
        world.getServer().runOnServer(server -> {
            var level = server.overworld();
            var player = server.getPlayerList().getPlayers().getFirst();
            int x = player.blockPosition().getX(), z = player.blockPosition().getZ();
            int y = level.getHeight(Heightmap.Types.WORLD_SURFACE, x, z) + 22;
            var surfaces = new net.minecraft.world.level.block.state.BlockState[] {
                    Blocks.SAND.defaultBlockState(),
                    Blocks.GRASS_BLOCK.defaultBlockState(),
                    Blocks.POLISHED_DEEPSLATE.defaultBlockState(),
                    Blocks.IRON_BLOCK.defaultBlockState(),
                    Blocks.SMOOTH_STONE.defaultBlockState(),
                    Blocks.PACKED_ICE.defaultBlockState()
            };
            // Each material continues under the same roof so rain exposure is the only layout change.
            int stripWidth = 4;
            int halfWidth = surfaces.length * stripWidth / 2;
            for (int dz = -2; dz < 29; dz++) for (int dx = -halfWidth; dx < halfWidth; dx++) {
                var floor = new BlockPos(x + dx, y, z + dz);
                if (dx < -halfWidth + stripWidth) level.setBlockAndUpdate(floor.below(), Blocks.STONE.defaultBlockState());
                level.setBlockAndUpdate(floor, surfaces[(dx + halfWidth) / stripWidth]);
                if (dz >= 19) level.setBlockAndUpdate(floor.above(4), Blocks.STONE.defaultBlockState());
            }
            // Opaque blockers for the original day/night/overcast shadow comparison.
            for (int height = 1; height <= 4; height++) {
                level.setBlockAndUpdate(new BlockPos(x - 2, y + height, z + 11), Blocks.BIRCH_LOG.defaultBlockState());
                level.setBlockAndUpdate(new BlockPos(x + 2, y + height, z + 11), Blocks.BIRCH_LOG.defaultBlockState());
            }
            // Keep the reflection target in the floor's mirror ray at this camera angle.
            int[] reflectionTargets = {1, -6, -10, 6, 10};
            for (int target : reflectionTargets) {
                for (int dx = -1; dx <= 1; dx++) for (int height = 1; height <= 3; height++) {
                    var stripe = dx == 0 || height == 2 ? Blocks.WOOL.white() : Blocks.WOOL.red();
                    level.setBlockAndUpdate(new BlockPos(x + target + dx, y + height, z + 12), stripe.defaultBlockState());
                }
            }
            player.teleportTo(level, x+.1, y+2.25, z+.5, Set.of(), 0, 23, true);
        });
        awaitStable(context, "rain-shadows", 3, 2400);
        context.waitFor(client -> RenderStatus.current().mode() == RenderStatus.Mode.ACTIVE && TerrainBridge.rainAmount() > .9f, 1200);
        boolean trace = !VISIBLE_ACCEPTANCE && Boolean.getBoolean("mcvulkanrt.traceWetReflection");
        captureRain(context, trace, "on", "shadow-overcast");
        if (!VISIBLE_ACCEPTANCE && !Boolean.getBoolean("mcvulkanrt.debugSpecularPlane")) {
            context.runOnClient(client -> top.ceroxe.mcvulkanrt.bridge.ShadowPresenter.omitSpecularForComparison(true));
            try {
                context.waitTicks(2);
                captureRain(context, trace, "off", "shadow-overcast-without-specular");
            } finally {
                context.runOnClient(client -> top.ceroxe.mcvulkanrt.bridge.ShadowPresenter.omitSpecularForComparison(false));
            }
        }
        if (trace) return;
        world.getServer().runCommand("weather clear");
        context.waitTicks(110);
        context.takeScreenshot("shadow-sun");
        world.getServer().runCommand("time set 16000");
        context.waitTicks(40);
        context.takeScreenshot("shadow-moon");
        if(VISIBLE_ACCEPTANCE){
            world.getServer().runCommand("time set 8200");
            world.getServer().runCommand("weather rain 100000");
            context.waitFor(client -> RenderStatus.current().mode() == RenderStatus.Mode.ACTIVE && TerrainBridge.rainAmount() > .9f, 1200);
        }
    }

    private static void captureRain(ClientGameTestContext context, boolean trace, String state, String screenshotName) {
        if (trace) {
            context.runOnClient(client -> ReflectionTrace.arm(state));
            context.waitFor(client -> ReflectionTrace.captured(), 60);
        }
        Path screenshot = context.takeScreenshot(screenshotName);
        if (trace) ReflectionTrace.screenshot(state, screenshot, OUTPUT);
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
            double y = level.getHeight(Heightmap.Types.WORLD_SURFACE, x, z) + (SURVIVAL_ROUTE ? 1 : creativeFlight() ? 40 : 16);
            if (creativeFlight()) {
                // Creative flight must already be authoritative before the player waits
                // for terrain. Enabling it after that wait starts on the ground, where
                // LocalPlayer.aiStep immediately disables it again.
                var abilities = player.getAbilities();
                if (!abilities.mayfly) throw new IllegalStateException("Creative flight requires the server flight ability");
                abilities.flying = true;
                abilities.setFlyingSpeed(.12f);
                player.onUpdateAbilities();
            }
            float pitch = SURVIVAL_ROUTE ? 15 : 45;
            player.teleportTo(level, x + .5, y, z + .5, Set.of(), yaw, pitch, true);
            MCVulkanRTClient.LOG.info("BENCHMARK_VIEW: name={}, position=({}, {}, {}), yaw={}, pitch={}", name, x + .5, y, z + .5, yaw, pitch);
        });
        if (creativeFlight()) context.waitFor(client -> client.player.getAbilities().flying
                && !client.player.onGround() && client.player.getAbilities().getFlyingSpeed() == .12f, 200);
        awaitStable(context, name, 5, 2400);
    }
    static void awaitStable(ClientGameTestContext context, String name, int seconds, int timeoutTicks) {
        int[] previousChunks = {-1};
        long[] stableSince = {System.nanoTime()};
        long[] lastReport = {0};
        context.waitFor(client -> {
            int chunks = client.level.getChunkSource().getLoadedChunksCount();
            long now = System.nanoTime();
            boolean rendered=client.levelRenderer.hasRenderedAllSections();
            int missing=missingViewChunks(client);
            if(now-lastReport[0]>=2_000_000_000L){
                lastReport[0]=now;
                MCVulkanRTClient.LOG.info("BENCHMARK_WAIT: view={}, chunks={}, renderDistance={}, rendered={}, missingViewChunks={}",
                        name,chunks,client.options.getEffectiveRenderDistance(),rendered,missing);
            }
            if (chunks != previousChunks[0] || !rendered || missing != 0) {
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
    static int missingViewChunks(Minecraft client) {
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
    private static void measureMotion(ClientGameTestContext context, boolean rt) {
        System.setProperty("mcvulkanrt.disabled", Boolean.toString(!rt));
        context.waitFor(client -> RenderStatus.current().mode() == (rt ? RenderStatus.Mode.ACTIVE : RenderStatus.Mode.DISABLED), 600);
        Position start = context.computeOnClient(AcceptanceBenchmark::position);
        var startImage = VISIBLE_MOTION ? context.takeScreenshot("visible-motion-start") : null;
        context.runOnClient(client -> {
            if (VISIBLE_ACCEPTANCE) {
                client.getWindow().setTitle("MCVulkanRT · 人眼验收：自动前进与转向");
                MCVulkanRTClient.LOG.info("人眼验收：移动采样中，请先观察阴影边界和拖影");
            }
            if (VISIBLE_MOTION) {
                org.lwjgl.glfw.GLFW.glfwShowWindow(client.getWindow().handle());
                org.lwjgl.glfw.GLFW.glfwFocusWindow(client.getWindow().handle());
                client.getWindow().setTitle("MCVulkanRT · 动态巡航中：真实前进与转向，持续60秒");
            }
            if (!SURVIVAL_ROUTE) client.player.getAbilities().setFlyingSpeed(FAST_FLIGHT ? .12f : .04f);
            if (creativeFlight()) {
                var abilities=client.player.getAbilities();
                if (!abilities.mayfly || !abilities.flying || client.player.onGround())
                    throw new IllegalStateException("Creative flight was not ready before sampling");
            }
            client.player.setXRot(SURVIVAL_ROUTE ? 15 : FAST_FLIGHT ? 25 : 38);
            motionTicks = 0;
            lastFlightJumpTick = -8;
            walkGoalHeading = walkHeading = start.yaw();
            walkJump = false;
            walkX = start.x();
            walkZ = start.z();
            walkedBlocks = 0;
            stillTicks = longestStillTicks = 0;
            motionRunning = true;
            FrameProbe.start(rt, true);
            MCVulkanRTClient.LOG.info("MOTION_START: rt={}, position={}, loadedChunks={}, scene={}",
                    rt, position(client), client.level.getChunkSource().getLoadedChunksCount(), describeScene());
            MCVulkanRTClient.LOG.info("MOTION_ROUTE: mode={}, flyingSpeed={}, targetHeightAboveTerrain={}, ticks={}, flying={}",
                    SURVIVAL_ROUTE ? "survival-walk" : FAST_FLIGHT ? "fast-flight" : "spectator-flight",
                    client.player.getAbilities().getFlyingSpeed(), FAST_FLIGHT ? 40 : 16, MOTION_TICKS,client.player.getAbilities().flying);
        });
        try {
            RealtimeWindow.run(java.time.Duration.ofSeconds(MOTION_TICKS / 20 + 30), () -> !motionRunning);
        } finally {
            context.runOnClient(AcceptanceBenchmark::stopMotion);
        }
        Position end = context.computeOnClient(AcceptanceBenchmark::position);
        FrameProbe.Result result = context.computeOnClient(client -> FrameProbe.stop());
        int distance = (int)Math.round(Math.hypot(end.x() - start.x(), end.z() - start.z()));
        MCVulkanRTClient.LOG.info("MOTION_RESULT: rt={}, ticks={}, distanceBlocks={}, start={}, end={}, {}",
                rt, motionTicks, distance, start, end, result.summary());
        if (SURVIVAL_ROUTE) {
            MCVulkanRTClient.LOG.info("WALK_ROUTE: traveledBlocks={}, longestStillTicks={}", walkedBlocks, longestStillTicks);
            if (walkedBlocks < motionTicks * .10 || distance < motionTicks * .05 || longestStillTicks >= 40)
                throw new AssertionError("Walking route stalled: traveled=" + walkedBlocks + ", stationaryTicks=" + longestStillTicks);
        }
        write("dynamic-motion-" + (rt ? "rt" : "native"), "start=" + start + ", end=" + end
                + ", distanceBlocks=" + distance + (SURVIVAL_ROUTE ? ", traveledBlocks=" + walkedBlocks
                + ", longestStillTicks=" + longestStillTicks : ""), result);
        if (VISIBLE_MOTION) {
            var endImage = context.takeScreenshot("visible-motion-end");
            MCVulkanRTClient.LOG.info("Visible screenshot captured");
        }
        if (!SURVIVAL_ROUTE && distance < 64) throw new AssertionError("Player did not cross enough terrain during motion: " + distance + " blocks");
        if (result.unexpectedFrames() != 0 || result.fallbackFrames() != 0) {
            throw new AssertionError("Unexpected RT state during continuous movement: " + result.summary());
        }

        if (!rt || SURVIVAL_ROUTE) return;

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
    private static volatile boolean shaking;
    private static long shakeStarted;
    private static float shakeYaw;
    private static final boolean STALL_REGRESSION=Boolean.getBoolean("mcvulkanrt.stallRegression");
    private static final int SHAKE_SECONDS=STALL_REGRESSION?30:15;
    private static volatile boolean heightMoving;
    private static long heightStarted;
    private static double heightBase;
    static void updateHeightMotion(Minecraft client){
        if(!heightMoving || client.player==null)return;
        double t=(System.nanoTime()-heightStarted)/1e9;
        if(t>=15){heightMoving=false;return;}
        double y=heightBase+6*Math.sin(2*Math.PI*t/5);
        client.player.setPos(client.player.getX(),y,client.player.getZ());
        client.player.yo=y;client.player.yOld=y;
        client.player.setDeltaMovement(net.minecraft.world.phys.Vec3.ZERO);
    }
    private static void measureHeightMotion(ClientGameTestContext context){
        context.runOnClient(client->{
            stopMotion(client);client.player.setDeltaMovement(net.minecraft.world.phys.Vec3.ZERO);
            client.player.setXRot(65);client.player.xRotO=65;
            heightBase=client.player.getY();
        });
        waitSeconds(context,3);
        context.runOnClient(client->{
            heightStarted=System.nanoTime();heightMoving=true;FrameProbe.start(true,true);
            top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.nameWindow("height-rt");
            MCVulkanRTClient.LOG.info("HEIGHT_MOTION_START: seconds=15 amplitude=6 period=5 pitch=65 position={}",position(client));
        });
        try{RealtimeWindow.run(java.time.Duration.ofSeconds(35),()->!heightMoving);}
        finally{context.runOnClient(client->heightMoving=false);}
        var result=context.computeOnClient(client->FrameProbe.stop());
        write("height-motion-rt","seconds=15 amplitude=6 period=5 pitch=65",result);
        MCVulkanRTClient.LOG.info("HEIGHT_MOTION_RESULT: {}",result.summary());
        if(result.unexpectedFrames()!=0||result.fallbackFrames()!=0)throw new AssertionError("Unexpected height-motion state: "+result.summary());
    }
    static void updateCameraShake(Minecraft client){
        if(!shaking||client.player==null)return;
        double t=(System.nanoTime()-shakeStarted)/1e9;
        if(t>=SHAKE_SECONDS){shaking=false;return;}
        float yaw=shakeYaw+(float)(135*Math.sin(t*Math.PI*2*1.8));
        float pitch=15+(float)(65*Math.sin(t*Math.PI*2*1.3));
        // Leave disjoint views unchanged beyond the old 3s asset retirement grace.
        if(STALL_REGRESSION&&((t>=6&&t<10)||(t>=16&&t<20))){
            yaw=shakeYaw+(t<10?135:-135);pitch=45;
        }
        client.player.setYRot(yaw);client.player.yRotO=yaw;
        client.player.setXRot(pitch);client.player.xRotO=pitch;
    }
    private static void measureCameraShake(ClientGameTestContext context){
        context.waitFor(client->RenderStatus.current().mode()==RenderStatus.Mode.ACTIVE,600);
        if (VISIBLE_ACCEPTANCE && FrameDeliveryProbe.FG_REQUESTED) {
            context.runOnClient(client -> org.lwjgl.glfw.GLFW.glfwFocusWindow(client.getWindow().handle()));
            long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(20);
            RealtimeWindow.run(java.time.Duration.ofSeconds(22),
                    () -> FrameDeliveryProbe.isGenerating() || System.nanoTime() >= deadline);
            if (!FrameDeliveryProbe.isGenerating()) {
                MCVulkanRTClient.LOG.warn("CAMERA_SHAKE_SKIPPED: FG is not generating in the foreground");
                return;
            }
        }
        var start=context.computeOnClient(client->{
            stopMotion(client);client.player.setDeltaMovement(net.minecraft.world.phys.Vec3.ZERO);
            var sample = new ShakeStart(position(client), FrameDeliveryProbe.totals());
            shakeYaw=client.player.getYRot();shakeStarted=System.nanoTime();shaking=true;
            FrameProbe.start(true,true);
            top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.nameWindow("shake-rt");
            MCVulkanRTClient.LOG.info("CAMERA_SHAKE_START: seconds={}, stallRegression={}, yawAmplitude=135, yawHz=1.8, pitchCenter=15, pitchAmplitude=65, pitchHz=1.3, position={}",SHAKE_SECONDS,STALL_REGRESSION,position(client));
            return sample;
        });
        try{RealtimeWindow.run(java.time.Duration.ofSeconds(45),()->!shaking);}
        finally{context.runOnClient(client->shaking=false);}
        var end=context.computeOnClient(client -> new ShakeEnd(position(client), FrameDeliveryProbe.totals(), FrameProbe.stop()));
        var result=end.frames();
        if (FrameDeliveryProbe.FG_REQUESTED) {
            long focused = end.delivery().focusedPresents() - start.delivery().focusedPresents();
            long generated = end.delivery().generatedFrames() - start.delivery().generatedFrames();
            boolean valid = focused >= result.frames() * .95 && generated >= result.frames() * .95;
            MCVulkanRTClient.LOG.info("CAMERA_SHAKE_FG: focused={}, generated={}, rendered={}, valid={}",
                    focused, generated, result.frames(), valid);
        }
        write("camera-shake-rt","start="+start.position()+", end="+end.position()+", seconds="+SHAKE_SECONDS+", stallRegression="+STALL_REGRESSION+", yawAmplitude=135, yawHz=1.8, pitchAmplitude=65, pitchHz=1.3",result);
        MCVulkanRTClient.LOG.info("CAMERA_SHAKE_RESULT: {}",result.summary());
        if(result.unexpectedFrames()!=0||result.fallbackFrames()!=0)throw new AssertionError("Unexpected state during shake: "+result.summary());
    }
    private record ShakeStart(Position position, FrameDeliveryProbe.Totals delivery) {}
    private record ShakeEnd(Position position, FrameDeliveryProbe.Totals delivery, FrameProbe.Result frames) {}

    private static void moveAndTurn(Minecraft client) {
        if (!motionRunning || client.player == null || client.level == null) return;
        if (SURVIVAL_ROUTE) {
            steerGroundWalk(client);
        } else {
            client.options.keyUp.setDown(true);
            client.options.keySprint.setDown(true);
            client.player.setYRot(client.player.getYRot() + .24f);
            client.player.setXRot(FAST_FLIGHT ? 25 : 38);
        }
        if (creativeFlight()) {
            // Let vanilla flight physics and normal movement packets own position.
            // Spectator's old post-tick setPos bypasses creative collision and can
            // provoke server corrections; it is not valid creative movement.
            int x = Mth.floor(client.player.getX()), z = Mth.floor(client.player.getZ());
            double targetY = client.level.getHeight(Heightmap.Types.WORLD_SURFACE, x, z) + 40;
            boolean climb = client.player.getY() < targetY - 2;
            // Two jump edges within seven ticks toggle vanilla creative flight.
            // Keep automatic altitude changes outside that double-tap window.
            if (climb && !client.options.keyJump.isDown()) {
                climb = motionTicks - lastFlightJumpTick >= 8;
                if (climb) lastFlightJumpTick = motionTicks;
            }
            client.options.keyJump.setDown(climb);
            client.options.keyShift.setDown(client.player.getY() > targetY + 2);
            if (!client.player.getAbilities().flying)
                throw new AssertionError("Creative flight stopped during the motion sample at tick " + motionTicks);
        } else if (!SURVIVAL_ROUTE) {
            int x = Mth.floor(client.player.getX()), z = Mth.floor(client.player.getZ());
            double targetY = client.level.getHeight(Heightmap.Types.WORLD_SURFACE, x, z) + (FAST_FLIGHT ? 40 : 16);
            double nextY = client.player.getY() + Math.clamp(targetY - client.player.getY(), -1.0, 1.0);
            client.player.setPos(client.player.getX(), nextY, client.player.getZ());
        }
        if (motionTicks % 50 == 0) MCVulkanRTClient.LOG.info(
                "MOTION_POINT: tick={}, position={}, loadedChunks={}, renderedAllSections={}, scene={}, flying={}, onGround={}, collision={}, velocity={}",
                motionTicks, position(client), client.level.getChunkSource().getLoadedChunksCount(),
                client.levelRenderer.hasRenderedAllSections(), describeScene(), client.player.getAbilities().flying,
                client.player.onGround(), client.player.horizontalCollision, client.player.getDeltaMovement());
        if (++motionTicks >= MOTION_TICKS) stopMotion(client);
        if (VISIBLE_MOTION && motionTicks % 5 == 0) MCVulkanRTClient.LOG.info(String.format(Locale.ROOT,
                "自动巡航 %.1f/60s | XYZ %.1f %.1f %.1f | 朝向 %.1f°",
                motionTicks / 20.0, client.player.getX(), client.player.getY(), client.player.getZ(), client.player.getYRot()));
    }
    private static void steerGroundWalk(Minecraft client) {
        var player = client.player;
        double moved = Math.hypot(player.getX() - walkX, player.getZ() - walkZ);
        walkedBlocks += moved;
        walkX = player.getX();
        walkZ = player.getZ();
        stillTicks = moved < .04 ? stillTicks + 1 : 0;
        longestStillTicks = Math.max(longestStillTicks, stillTicks);
        if (player.getAbilities().flying) throw new AssertionError("Ground walk started flying");

        boolean canWalk = true;
        float turn = Mth.wrapDegrees(walkHeading - player.getYRot());
        if (player.onGround() && Math.abs(turn) <= 10) {
            float desired = walkHeading + Mth.clamp(Mth.wrapDegrees(walkGoalHeading - walkHeading), -.75f, .75f);
            canWalk = false;
            for (float detour : WALK_DETOURS) {
                float heading = Mth.wrapDegrees(desired + detour);
                var lane = groundLane(client, heading);
                if (lane != WalkLane.BLOCKED) {
                    walkHeading = heading;
                    walkJump = lane == WalkLane.STEP_UP;
                    canWalk = true;
                    break;
                }
            }
        }
        turn = Mth.wrapDegrees(walkHeading - player.getYRot());
        player.setYRot(player.getYRot() + Mth.clamp(turn, -10, 10));
        player.setXRot(15);
        boolean forward = canWalk && Math.abs(turn) <= 10;
        client.options.keyUp.setDown(forward);
        client.options.keySprint.setDown(false);
        client.options.keyJump.setDown(forward && player.onGround() && walkJump);
    }

    private enum WalkLane { BLOCKED, CLEAR, STEP_UP }

    private static WalkLane groundLane(Minecraft client, float heading) {
        var player = client.player;
        var bounds = player.getBoundingBox();
        double radians = Math.toRadians(heading);
        double dx = -Math.sin(radians), dz = Math.cos(radians);
        var lane = WalkLane.CLEAR;
        for (int i = 1; i <= 3; i++) {
            double distance = i * .45;
            var ahead = bounds.move(dx * distance, lane == WalkLane.STEP_UP ? 1.01 : 0, dz * distance);
            if (client.level.getBlockCollisions(player, ahead.deflate(.01)).iterator().hasNext()) {
                if (i != 1 || client.level.getBlockCollisions(player, bounds.move(0, 1.01, 0).deflate(.01)).iterator().hasNext())
                    return WalkLane.BLOCKED;
                ahead = ahead.move(0, 1.01, 0);
                if (client.level.getBlockCollisions(player, ahead.deflate(.01)).iterator().hasNext())
                    return WalkLane.BLOCKED;
                lane = WalkLane.STEP_UP;
            }
            if (!client.level.getBlockCollisions(player, ahead.move(0, -.55, 0)).iterator().hasNext())
                return WalkLane.BLOCKED;
        }
        return lane;
    }
    private static void stopMotion(Minecraft client) {
        motionRunning = false;
        client.options.keyUp.setDown(false);
        client.options.keySprint.setDown(false);
        client.options.keyJump.setDown(false);
        client.options.keyShift.setDown(false);
    }
    private static boolean creativeFlight() {
        return !SURVIVAL_ROUTE && CREATIVE_MODE;
    }
    private static Position position(Minecraft client) {
        return new Position(client.player.getX(), client.player.getY(), client.player.getZ(),
                client.player.getYRot(), client.player.getXRot());
    }
    private static void measure(ClientGameTestContext context, String view, int width, int height, boolean rt) {
        if (VISIBLE_ACCEPTANCE) context.runOnClient(client -> {
            String label = view.equals("valley") ? "谷地" : view.equals("ridge") ? "山脊" : view;
            client.getWindow().setTitle("MCVulkanRT · 人眼验收：" + label);
            MCVulkanRTClient.LOG.info("人眼验收：" + label + "采样中");
        });
        System.setProperty("mcvulkanrt.disabled", Boolean.toString(!rt));
        context.waitFor(client -> {
            var status = RenderStatus.current();
            if (status.mode() == RenderStatus.Mode.FALLBACK) throw new AssertionError("RT failed: " + status);
            return status.mode() == (rt ? RenderStatus.Mode.ACTIVE : RenderStatus.Mode.DISABLED)
                    ;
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
    private record Position(double x,double y,double z,float yaw,float pitch) {}
    private static String describeScene() {
        var terrain=TerrainBridge.snapshot();
        if(terrain==null)throw new IllegalStateException("No captured terrain");
        long triangles=0,vertices=0;
        for(var section:terrain.sections()) {
            triangles+=section.mesh().indexCount()/3;
            vertices+=section.mesh().vertexCount;
        }
        return "complete="+terrain.complete()+", meshes="+terrain.sections().size()+", triangles="+triangles+", vertices="+vertices;
    }
    private static void resourceReloadRegression(ClientGameTestContext context) {
        for(int cycle=0;cycle<2;cycle++) {
            long before=TerrainRenderer.deliveredFrames();
            var reload=context.computeOnClient(client->client.reloadResourcePacks());
            context.waitFor(client->reload.isDone(),2400);
            reload.join();
            context.waitFor(client->{
                if(RenderStatus.current().mode()==RenderStatus.Mode.FALLBACK)
                    throw new AssertionError("RT failed after resource reload: "+RenderStatus.current());
                return RenderStatus.current().mode()==RenderStatus.Mode.ACTIVE
                        && TerrainRenderer.deliveredFrames()>before+5;
            },2400);
            MCVulkanRTClient.LOG.info("RT_LANGUAGE_RELOAD_REGRESSION_OK: cycle={}, delivered={}",cycle,TerrainRenderer.deliveredFrames());
        }
    }
    private static void holdForVisualInspection(ClientGameTestContext context) {
        String releaseFile=System.getProperty("mcvulkanrt.acceptanceReleaseFile");
        if(releaseFile==null||releaseFile.isBlank())throw new IllegalArgumentException("Missing per-run release file");
        Path release=Path.of(releaseFile);
        context.runOnClient(client->{
            stopMotion(client);
            top.ceroxe.mcvulkanrt.benchmark.ManualInputControl.activate(client);
            client.mouseHandler.releaseMouse();
            client.getWindow().setTitle(MANUAL_ONLY ? "MCVulkanRT · " + System.getProperty("mcvulkanrt.acceptanceVersion", "r19") + " / API 5.0.0 · 纯人工验收" : "MCVulkanRT · V4/API 5.0.0 · 画面验收，已交还键鼠");
            RenderStatus.demonstration(MANUAL_ONLY ? "人工验收：全部操作由你控制；H 显隐 HUD" : "采样完成，点回游戏自由操作；H 显隐 HUD，看完可直接关窗口");
            if(MANUAL_ONLY){
                org.lwjgl.glfw.GLFW.glfwShowWindow(client.getWindow().handle());
                org.lwjgl.glfw.GLFW.glfwFocusWindow(client.getWindow().handle());
            }
            MCVulkanRTClient.LOG.info("MC_VISIBLE_MANUAL_CONTROL: automaticMotion={}, mouseGrabbed={}, forward={}, sprint={}",
                motionRunning,client.mouseHandler.isMouseGrabbed(),client.options.keyUp.isDown(),client.options.keySprint.isDown());
        });
        MCVulkanRTClient.LOG.info("MC_VISIBLE_INSPECTION_READY: releaseFile={}, samplesFinished={}, manualOnly={}",release,!MANUAL_ONLY,MANUAL_ONLY);
        RealtimeWindow.runManual(java.time.Duration.ofHours(12),()->Files.exists(release));
        MCVulkanRTClient.LOG.info("MC_VISIBLE_INSPECTION_FINISHED");
    }
}
