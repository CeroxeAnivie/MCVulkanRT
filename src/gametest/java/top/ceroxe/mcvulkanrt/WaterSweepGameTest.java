package top.ceroxe.mcvulkanrt;

import com.mojang.blaze3d.opengl.GlTexture;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Set;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.CameraType;
import net.minecraft.client.CloudStatus;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ParticleStatus;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.ClipContext;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.material.FogType;
import net.minecraft.world.phys.Vec3;
import top.ceroxe.mcvulkanrt.bridge.DielectricSweepProbe;
import top.ceroxe.mcvulkanrt.bridge.MinecraftLighting;
import top.ceroxe.mcvulkanrt.bridge.TerrainBridge;
import top.ceroxe.mcvulkanrt.bridge.WaterMediumGeometry;
import top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming;

/** Fixed viewpoints in a copy of the 1122 fixture save. */
public final class WaterSweepGameTest {
    private static final int STILL_FRAMES = 12, MOVE_FRAMES = 64;
    private static final int SWEEP_FRAMES = 2 * STILL_FRAMES + MOVE_FRAMES;
    private static final int STEADY_CYCLES = Integer.getInteger("mcvulkanrt.waterSweepSteadyTimingCycles", 0);
    static final int FRAME_COUNT = Math.multiplyExact(SWEEP_FRAMES, Math.max(1, STEADY_CYCLES));
    private static final double X = -633.290256, Y = 56.22, START_Z = 235.5, END_Z = 243.5;
    private static final double POSE_TOLERANCE = .002;
    private static final boolean TIMING_ONLY = Boolean.getBoolean("mcvulkanrt.waterSweepTiming");
    private static final String MOTION = System.getProperty("mcvulkanrt.waterSweepMotion", "live");
    private static final int FIXED_POSE_FRAME = 59;
    private static long sampledWaveTime;
    private static String activeRoute;
    private static WaterSweepCapture active;
    private static WaterSweepResidency.StartBarrier visualStart;

    public record Pose(Vec3 position, float yaw, float pitch) {}

    private WaterSweepGameTest() {}

    static void run(ClientGameTestContext context, String route) {
        if (STEADY_CYCLES < 0 || STEADY_CYCLES > 32 || (STEADY_CYCLES > 0 && !TIMING_ONLY)) {
            throw new IllegalArgumentException("Steady timing requires timing-only capture and 1 to 32 sweeps");
        }
        var start = pose(route, 0);
        var end = pose(route, SWEEP_FRAMES - 1);
        try {
            context.runOnClient(client -> {
                client.options.renderDistance().set(Integer.getInteger("mcvulkanrt.benchmarkRenderDistance", 12));
                client.options.simulationDistance().set(5);
                client.options.setCameraType(CameraType.FIRST_PERSON);
                client.options.bobView().set(false);
                client.options.fov().set(70);
                client.options.fovEffectScale().set(0.0);
                client.options.screenEffectScale().set(0.0);
                client.options.vignette().set(false);
                client.options.cloudStatus().set(CloudStatus.OFF);
                client.options.particles().set(ParticleStatus.MINIMAL);
                client.options.pauseOnLostFocus = false;
                if (TIMING_ONLY) {
                    client.options.enableVsync().set(false);
                    client.options.framerateLimit().set(Options.UNLIMITED_FRAMERATE_CUTOFF);
                }
                client.createWorldOpenFlows().openWorld("water-sweep",
                        () -> { throw new AssertionError("Water sweep fixture opening was cancelled"); });
            });
            context.waitFor(client -> client.player != null && client.level != null && client.gui.screen() == null, 2400);
            prepareWorld(context, route, start);
            if (route.equals("pool-reload")) exercisePoolChunkReload(context, start);
            if (!context.computeOnClient(client -> client.gui.hud.isHidden())) {
                context.getInput().pressKey(options -> options.keyToggleGui);
                context.waitFor(client -> client.gui.hud.isHidden(), 120);
            }
            context.runOnClient(client -> activeRoute = route);
            context.waitFor(client -> {
                requireNoFallback();
                return RenderStatus.current().mode() == RenderStatus.Mode.ACTIVE
                        && hasLoadedChunk(client.level, BlockPos.containing(start.position))
                        && hasLoadedChunk(client.level, BlockPos.containing(end.position));
            }, Integer.getInteger("mcvulkanrt.waterSweepStartupTicks", 3600));
            if (Boolean.getBoolean("mcvulkanrt.verifyTerrainSectionSnapshot")) {
                context.runOnClient(client -> TerrainSectionSnapshotCheck.verify(client.level,
                        SectionPos.of(BlockPos.containing(start.position)), SectionPos.of(BlockPos.containing(end.position))));
            }
            if (!TIMING_ONLY && requiresBoundaryPhoton(route) && !DielectricSweepProbe.enabled()) {
                throw new AssertionError("Set RTR_DIELECTRIC_PROBE_MOTION to verify the water boundary photon path");
            }
            context.waitTicks(30);
            context.waitFor(client -> {
                requireNoFallback();
                var terrain = TerrainBridge.snapshot();
                if (terrain == null || !terrain.complete()) return false;
                int waterMeshes = 0;
                for (var section : terrain.optics().resident()) {
                    for (var mesh : section.media()) if (mesh.profileId().equals("water")) waterMeshes++;
                }
                if (WaterMediumGeometry.ENABLED && waterMeshes == 0) return false;
                if (!WaterMediumGeometry.ENABLED && waterMeshes != 0) throw new AssertionError("Vanilla control published RT water meshes");
                MCVulkanRTClient.LOG.info("WATER_SWEEP_MODE enabled={} residentWaterMeshes={}", WaterMediumGeometry.ENABLED, waterMeshes);
                return true;
            }, 2400);
            if (!TIMING_ONLY && (route.equals("ocean-top") || route.equals("ocean-up"))) {
                // Both routes cross the same two ocean columns. The top camera is above
                // the water, so use the submerged path height, not its air section.
                var barrier = new WaterSweepResidency.StartBarrier(
                        SectionPos.asLong(BlockPos.containing(start.position.x, Y, start.position.z)),
                        SectionPos.asLong(BlockPos.containing(end.position.x, Y, end.position.z)),
                        WaterMediumGeometry.ENABLED, Integer.getInteger("mcvulkanrt.waterSweepMinimumOpticalSections", 0),
                        System.getenv("MCVULKANRT_WATER_SWEEP_START_SHA256"));
                context.runOnClient(client -> visualStart = barrier);
                try {
                    context.waitFor(client -> { requireNoFallback(); return barrier.ready(); }, 2400);
                } finally {
                    if (!barrier.ready()) MCVulkanRTClient.LOG.warn("WATER_SWEEP_START_WAIT route={} {}", route, barrier.status());
                }
            } else if (STEADY_CYCLES > 0 || (!TIMING_ONLY && (route.equals("ocean-floor") || Boolean.getBoolean("mcvulkanrt.waterSweepStaticOccluders")))) {
                // A quiet compiler on one tick is not a fully published RT scene. Wait at the
                // starting pose, then keep recording the actual residency throughout motion.
                var scene = new WaterSweepResidency.Scene();
                String[] previous = {null};
                long[] sequence = {-1};
                int[] stable = {0};
                int minimumSections = Integer.getInteger("mcvulkanrt.waterSweepMinimumOpticalSections", 0);
                context.waitFor(client -> {
                    requireNoFallback();
                    var terrain = TerrainBridge.snapshot();
                    var camera = TerrainBridge.cameraFrame();
                    if (terrain == null || !terrain.complete() || camera == null || !client.levelRenderer.hasRenderedAllSections()
                            || terrain.optics().resident().size() < minimumSections) {
                        stable[0] = 0;
                        return false;
                    }
                    if (sequence[0] != camera.sequence) {
                        sequence[0] = camera.sequence;
                        String current = scene.sample(terrain, camera);
                        stable[0] = current.equals(previous[0]) ? stable[0] + 1 : 0;
                        previous[0] = current;
                    }
                    return stable[0] >= 30;
                }, 2400);
            }
            if (WaterSweepResidency.enabled() && Boolean.getBoolean("mcvulkanrt.waterSweepAwaitResidency")) {
                context.waitFor(client -> WaterSweepResidency.allPublished(TerrainBridge.snapshot()), 2400);
            }
            Path output = Path.of(System.getProperty("mcvulkanrt.benchmarkOutput", "benchmark"));
            Files.createDirectories(output);
            int width = Integer.getInteger("mcvulkanrt.benchmarkWidth", 960);
            int height = Integer.getInteger("mcvulkanrt.benchmarkHeight", 540);
            try (var capture = new WaterSweepCapture(output, route, width, height, TIMING_ONLY)) {
                MCVulkanRTClient.LOG.info("WATER_SWEEP_TIMING_WINDOW_BEGIN utc={}", Instant.now());
                context.runOnClient(client -> {
                    if (TIMING_ONLY) {
                        ComponentTiming.beginWindow(true, true);
                        ComponentTiming.nameWindow(route);
                    }
                    active = capture;
                });
                try {
                    context.waitFor(client -> { requireNoFallback(); return capture.frames() == FRAME_COUNT; }, 2400);
                } finally {
                    MCVulkanRTClient.LOG.info("WATER_SWEEP_TIMING_WINDOW_END utc={}", Instant.now());
                    context.runOnClient(client -> {
                        active = null;
                        DielectricSweepProbe.clear();
                    });
                }
                capture.verifyComplete(fixedPose() ? 0 : Math.max(1, STEADY_CYCLES));
            }
            MCVulkanRTClient.LOG.info("WATER_SWEEP_CAPTURE: route={}, frames={}, timingOnly={}, output={}",
                    route, FRAME_COUNT, TIMING_ONLY, output);
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        } finally {
            context.runOnClient(client -> { activeRoute = null; visualStart = null; });
            AcceptanceBenchmark.disconnectAcceptanceWorld(context);
        }
    }

    private static void prepareWorld(ClientGameTestContext context, String route, Pose start) {
        var server = context.computeOnClient(Minecraft::getSingleplayerServer);
        var setup = server.submit(() -> {
            var player = server.getPlayerList().getPlayers().getFirst();
            var p = start.position;
            player.teleportTo(server.overworld(), p.x, p.y - player.getEyeHeight(), p.z,
                    Set.of(), start.yaw, start.pitch, true);
            var commands = server.getCommands();
            var source = server.createCommandSourceStack();
            String daylight = System.getProperty("mcvulkanrt.waterSweepDaylight", "noon");
            if (!daylight.equals("day") && !daylight.equals("noon")) {
                throw new IllegalArgumentException("Unsupported water sweep daylight: " + daylight);
            }
            commands.performPrefixedCommand(source, "time set " + (route.equals("pool-shadow-top") ? "3500" : isNightRoute(route) ? "midnight" : daylight));
            commands.performPrefixedCommand(source, "weather clear");
            commands.performPrefixedCommand(source, "gamemode spectator @a");
            server.getGameRules().set(GameRules.ADVANCE_TIME, MOTION.equals("fixed-live"), server);
            server.getGameRules().set(GameRules.ADVANCE_WEATHER, false, server);
            if (Boolean.getBoolean("mcvulkanrt.waterSweepStaticOccluders")) {
                server.getGameRules().set(GameRules.SPAWN_MOBS, false, server);
                var remove = new java.util.ArrayList<net.minecraft.world.entity.Entity>();
                for (var entity : server.overworld().getAllEntities()) if (entity != player) remove.add(entity);
                remove.forEach(net.minecraft.world.entity.Entity::discard);
                server.tickRateManager().setFrozen(true);
            }
        });
        context.waitFor(client -> setup.isDone(), 120);
        setup.join();
        if (route.startsWith("pool-")) {
            // Wait for the two-by-two section footprint before mutating the isolated fixture.
            context.waitFor(client -> hasLoadedChunk(client.level, new BlockPos(-638, 68, 232))
                    && hasLoadedChunk(client.level, new BlockPos(-616, 68, 232))
                    && hasLoadedChunk(client.level, new BlockPos(-638, 68, 247))
                    && hasLoadedChunk(client.level, new BlockPos(-616, 68, 247)), 1200);
            var build = server.submit(() -> {
                var commands = server.getCommands();
                var source = server.createCommandSourceStack();
                for (String command : POOL_COMMANDS) commands.performPrefixedCommand(source, command);
                if (route.equals("pool-shadow-top")) {
                    for (String command : SHADOW_EDGE_COMMANDS) commands.performPrefixedCommand(source, command);
                }
                if (isCriticalAngleRoute(route)) {
                    commands.performPrefixedCommand(source, "fill -634 79 235 -626 79 244 minecraft:air");
                    commands.performPrefixedCommand(source, "fill -616 76 235 -616 78 244 minecraft:air");
                }
                if (route.equals("pool-up-open")) {
                    // The tracked transmitted ray hits this lip above y=75. Keep the submerged wall sealed.
                    commands.performPrefixedCommand(source, "fill -616 75 232 -616 75 247 minecraft:air");
                }
                if (route.equals("pool-up-layered")) {
                    commands.performPrefixedCommand(source, "fill -636 76 234 -620 76 246 minecraft:red_stained_glass");
                }
                if (route.equals("pool-top-open")) {
                    commands.performPrefixedCommand(source, "fill -633 79 236 -627 79 244 minecraft:air");
                }
                if (route.equals("pool-flow")) {
                    commands.performPrefixedCommand(source, "fill -638 69 237 -638 74 243 minecraft:air");
                    var flowingPosition = new BlockPos(-638, 73, 240);
                    server.overworld().setBlock(flowingPosition,
                            Blocks.WATER.defaultBlockState().setValue(LiquidBlock.LEVEL, 1), 2);
                    var fluid = server.overworld().getFluidState(flowingPosition);
                    if (!fluid.is(FluidTags.WATER) || fluid.isSource()) {
                        throw new AssertionError("Could not create a non-source water sample: " + fluid
                                + ", amount=" + fluid.getAmount() + ", ownHeight=" + fluid.getOwnHeight());
                    }
                    server.tickRateManager().setFrozen(true);
                }
                if (route.equals("pool-waterlogged")) {
                    var waterloggedPosition = new BlockPos(-633, 74, 240);
                    var waterloggedSlab = Blocks.OAK_SLAB.defaultBlockState()
                            .setValue(SlabBlock.TYPE, SlabType.BOTTOM)
                            .setValue(SlabBlock.WATERLOGGED, true);
                    if (!server.overworld().setBlock(waterloggedPosition, waterloggedSlab, 2)
                            || !server.overworld().getFluidState(waterloggedPosition).is(FluidTags.WATER)) {
                        throw new AssertionError("Could not create a waterlogged slab sample");
                    }
                    server.tickRateManager().setFrozen(true);
                }
                if (route.equals("pool-side") || route.equals("pool-reload") || route.equals("pool-waterlogged")) {
                    server.tickRateManager().setFrozen(true);
                    int y = route.equals("pool-waterlogged") ? 74 : 72;
                    int markerY = y;
                    for (int z = 239; z <= 241; z++) {
                        if (!server.overworld().setBlock(new BlockPos(-616, y, z), Blocks.AIR.defaultBlockState(), 2)
                                || !server.overworld().setBlock(new BlockPos(-615, markerY, z),
                                        Blocks.CONCRETE.pick(DyeColor.CYAN).defaultBlockState(), 2)) {
                            throw new AssertionError("Could not create the pool side optical path at z=" + z);
                        }
                    }
                }
            });
            context.waitFor(client -> build.isDone(), 120);
            build.join();
            var magentaMarker = route.equals("pool-top-open") ? new BlockPos(-634, 79, 240) : new BlockPos(-628, 79, 240);
            boolean critical = isCriticalAngleRoute(route);
            var eastMarker = new BlockPos(-616, 76, 240);
            var eastLip = new BlockPos(-616, 75, 241);
            var eastWall = eastLip.below();
            context.waitFor(client -> (critical ? client.level.getBlockState(magentaMarker).isAir()
                            && client.level.getBlockState(eastMarker).isAir()
                        : client.level.getBlockState(magentaMarker).is(Blocks.CONCRETE.pick(DyeColor.MAGENTA))
                            && client.level.getBlockState(eastMarker).is(Blocks.CONCRETE.pick(DyeColor.CYAN)))
                    && (!route.equals("pool-top-open") || client.level.getBlockState(new BlockPos(-628, 79, 240)).is(Blocks.AIR))
                    && (!route.equals("pool-shadow-top") || (client.level.getBlockState(new BlockPos(-631, 86, 240)).is(Blocks.STONE)
                            && client.level.getBlockState(new BlockPos(-631, 85, 236)).is(Blocks.OAK_FENCE)
                            && client.level.getBlockState(new BlockPos(-627, 86, 243)).is(Blocks.OAK_LEAVES)
                            && client.level.getBlockState(new BlockPos(-628, 85, 238)).is(Blocks.STAINED_GLASS.pick(DyeColor.RED))
                            && client.level.getFluidState(new BlockPos(-625, 83, 241)).is(FluidTags.WATER)))
                    && (!route.equals("pool-up-layered") || client.level.getBlockState(new BlockPos(-631, 76, 240))
                            .is(Blocks.STAINED_GLASS.pick(DyeColor.RED)))
                    && client.level.getBlockState(new BlockPos(-628, 68, 240)).is(Blocks.CONCRETE.pick(DyeColor.YELLOW))
                    && (!critical || client.level.getBlockState(eastWall).is(Blocks.STONE)
                        && client.level.getBlockState(eastLip).is(route.equals("pool-up-open") ? Blocks.AIR : Blocks.STONE))
                    && (!(route.equals("pool-side") || route.equals("pool-reload"))
                        || client.level.getBlockState(new BlockPos(-615, 72, 241))
                            .is(Blocks.CONCRETE.pick(DyeColor.CYAN)))
                    && (!route.equals("pool-waterlogged") || client.level.getBlockState(new BlockPos(-615, 74, 240))
                            .is(Blocks.CONCRETE.pick(DyeColor.CYAN)))
                    && (route.equals("pool-waterlogged")
                        ? client.level.getBlockState(new BlockPos(-633, 74, 240)).is(Blocks.OAK_SLAB)
                            && client.level.getFluidState(new BlockPos(-633, 74, 240)).is(FluidTags.WATER)
                        : client.level.getBlockState(new BlockPos(-633, 74, 240)).is(Blocks.WATER)), 600);
        }
    }

    private static void exercisePoolChunkReload(ClientGameTestContext context, Pose start) {
        var server = context.computeOnClient(Minecraft::getSingleplayerServer);
        var departed = server.submit(() -> {
            var player = server.getPlayerList().getPlayers().getFirst();
            player.teleportTo(server.overworld(), 512, 72, 512, Set.of(), start.yaw, start.pitch, true);
        });
        context.waitFor(client -> departed.isDone(), 120);
        departed.join();
        var pool = new BlockPos(-630, 74, 240);
        context.waitFor(client -> client.player.position().distanceToSqr(512, 72, 512) < 4, 600);
        context.waitFor(client -> !hasLoadedChunk(client.level, pool), 2400);
        MCVulkanRTClient.LOG.info("WATER_SWEEP_CHUNK_UNLOADED: position={}", pool);

        var returned = server.submit(() -> {
            var player = server.getPlayerList().getPlayers().getFirst();
            var p = start.position;
            player.teleportTo(server.overworld(), p.x, p.y - player.getEyeHeight(), p.z,
                    Set.of(), start.yaw, start.pitch, true);
        });
        context.waitFor(client -> returned.isDone(), 120);
        returned.join();
        context.waitFor(client -> {
            requireNoFallback();
            return client.player.position().distanceToSqr(start.position) < 4
                    && hasLoadedChunk(client.level, new BlockPos(-638, 68, 232))
                    && hasLoadedChunk(client.level, new BlockPos(-616, 68, 247))
                    && RenderStatus.current().mode() == RenderStatus.Mode.ACTIVE
                    && TerrainBridge.worldPresented();
        }, 3600);
        context.waitTicks(30);
        MCVulkanRTClient.LOG.info("WATER_SWEEP_CHUNK_RELOADED: position={}", pool);
    }

    private static boolean hasLoadedChunk(ClientLevel level, BlockPos position) {
        return level.getChunkSource().getChunk(position.getX() >> 4, position.getZ() >> 4,
                ChunkStatus.FULL, false) != null;
    }

    private static final String[] POOL_COMMANDS = {
        "fill -638 68 232 -616 75 247 minecraft:stone",
        "fill -637 69 233 -617 75 246 minecraft:air",
        "fill -637 69 233 -617 74 246 minecraft:water",
        "fill -630 68 235 -626 68 244 minecraft:yellow_concrete",
        "fill -634 79 235 -626 79 244 minecraft:magenta_concrete",
        "fill -616 76 235 -616 78 244 minecraft:cyan_concrete"
    };

    // Neutral receiver with an opaque corner, sub-texel fence, alpha cutout, dielectric and water.
    // Elevated above the pool so existing pool and submerged residency markers stay intact.
    private static final String[] SHADOW_EDGE_COMMANDS = {
        "fill -642 84 228 -611 97 254 minecraft:air",
        "fill -642 82 228 -611 83 254 minecraft:light_gray_concrete",
        "fill -631 84 240 -630 86 240 minecraft:stone",
        "fill -631 84 235 -631 85 236 minecraft:oak_fence",
        "fill -627 86 242 -626 86 244 minecraft:oak_leaves[persistent=true]",
        "fill -628 84 237 -628 85 238 minecraft:red_stained_glass",
        "fill -626 83 239 -623 83 242 minecraft:water"
    };

    public static Pose cameraPose() {
        return activeRoute == null ? null : pose(activeRoute, active == null ? 0 : active.frames());
    }

    /** Test frames share a 60 Hz timeline regardless of the cost of capture and native readback. */
    public static top.ceroxe.rt.renderer.api.FrameClock waveClock() {
        if (MOTION.equals("live") || MOTION.equals("fixed-live")) {
            return top.ceroxe.rt.renderer.api.FrameClock.system();
        }
        if (active != null && !MOTION.equals("camera") && !MOTION.equals("still")) {
            sampledWaveTime = active.frames() * 1_000_000_000L / 60;
        }
        return top.ceroxe.rt.renderer.api.FrameClock.of(sampledWaveTime, 0);
    }

    public static void traceCameraPose() {
        var capture = active;
        if (capture == null || TIMING_ONLY) return;
        if (capture.frames() >= FRAME_COUNT) {
            DielectricSweepProbe.clear();
            return;
        }
        DielectricSweepProbe.frame(activeRoute, capture.frames());
    }

    private static boolean fixedPose() {
        return MOTION.equals("waves") || MOTION.equals("still") || MOTION.equals("fixed-live");
    }

    private static Pose pose(String route, int frame) {
        if (fixedPose()) frame = FIXED_POSE_FRAME;
        else if (STEADY_CYCLES > 0) {
            // Reverse at the endpoint without teleporting or changing the per-frame camera speed.
            int step = Math.min(frame, FRAME_COUNT - 1);
            frame = (step / SWEEP_FRAMES & 1) == 0 ? step % SWEEP_FRAMES : SWEEP_FRAMES - 1 - step % SWEEP_FRAMES;
        }
        double t = Math.clamp((frame - STILL_FRAMES) / (MOVE_FRAMES - 1.0), 0.0, 1.0);
        if (route.equals("pool-shadow-top")) {
            return new Pose(new Vec3(-638.5, 90.25, Math.fma(8.0, t, START_Z)), -77, 34);
        }
        if (route.equals("ocean-shallows")) {
            return new Pose(new Vec3(-623.25, 61.8, Math.fma(1.6, t, 207.0)), -23, 54);
        }
        if (route.equals("ocean-far-top")) {
            return new Pose(new Vec3(-584.0, 66.0, Math.fma(8.0, t, 27.5)), -108, 17);
        }
        if (route.equals("pool-up-angle") || isCriticalAngleRoute(route)) {
            // Keep the same water point centered while crossing the critical
            // angle and the Z section boundary. The probe uses this world point.
            Vec3 target = new Vec3(-631.5, 74 + 3641 / 4096.0, 240.5);
            Vec3 eye = new Vec3(Math.fma(-4.0, t, target.x), 72.2, Math.fma(1.2, t, 239.4));
            Vec3 direction = target.subtract(eye);
            float yaw = (float) Math.toDegrees(Math.atan2(-direction.x, direction.z));
            float pitch = (float) -Math.toDegrees(Math.atan2(direction.y, Math.hypot(direction.x, direction.z)));
            if (isCriticalAngleRoute(route)) {
                // Avoid the exact center, which lies on four texel edges at even extents.
                // Keep the world target inside one pixel in both the coarse and display grids.
                yaw += .09f;
                pitch += .065f;
            }
            return new Pose(eye, yaw, pitch);
        }
        float pitch = switch (route) {
            case "ocean" -> 1.5f;
            case "ocean-top" -> 17;
            case "ocean-up", "pool-up", "pool-up-night" -> -80;
            case "ocean-floor", "pool-floor" -> 58;
            case "pool-top", "pool-top-open" -> 29;
            case "pool-side", "pool-reload", "pool-flow", "pool-waterlogged" -> 0;
            default -> throw new IllegalArgumentException("Unknown water sweep route: " + route);
        };
        double y = switch (route) {
            case "ocean-top" -> 64.65;
            case "pool-top", "pool-top-open" -> 76.8;
            case "pool-up", "pool-up-night" -> 72.2;
            case "pool-floor" -> 70.8;
            case "pool-side", "pool-reload" -> 72.5;
            case "pool-flow" -> 73.5;
            case "pool-waterlogged" -> 74.75;
            default -> Y;
        };
        if (route.equals("pool-side")) {
            return new Pose(new Vec3(Math.fma(7.0, t, -627.5), y, 240.5), -90, pitch);
        }
        if (route.equals("pool-reload")) {
            return new Pose(new Vec3(Math.fma(7.0, t, -627.5), 72.5, 240.5), -90, pitch);
        }
        if (route.equals("pool-flow")) {
            return new Pose(new Vec3(-640.5, 73.5, Math.fma(1.4, t, 239.8)), -90, pitch);
        }
        if (route.equals("pool-waterlogged")) {
            return new Pose(new Vec3(-635.5, 74.75, Math.fma(1.8, t, 239.1)), -90, pitch);
        }
        return new Pose(new Vec3(X, y, Math.fma(END_Z - START_Z, t, START_Z)), -108, pitch);
    }

    public static void captureWorld() {
        var capture = active;
        if (visualStart != null) {
            var client = Minecraft.getInstance();
            var view = TerrainBridge.cameraFrame();
            var start = cameraPose();
            var camera = client.gameRenderer.mainCamera();
            boolean atStart = view != null && TerrainBridge.worldPresented()
                    && start.position.distanceToSqr(view.x(), view.y(), view.z()) <= POSE_TOLERANCE * POSE_TOLERANCE
                    && Math.abs(camera.yRot() - start.yaw) < 1e-4 && Math.abs(camera.xRot() - start.pitch) < 1e-4;
            visualStart.observe(TerrainBridge.snapshot(), view, atStart, client.levelRenderer.hasRenderedAllSections(),
                    AcceptanceBenchmark.missingViewChunks(client));
            if (capture == null) return;
            if (!visualStart.ready()) throw new AssertionError("Water sweep lost start residency before frame 0 on "
                    + activeRoute + ": " + visualStart.status());
            MCVulkanRTClient.LOG.info("WATER_SWEEP_START_READY route={} cameraSequence={} {}", activeRoute, view.sequence, visualStart.status());
            visualStart = null;
        }
        if (capture == null || capture.frames() == FRAME_COUNT) return;
        requireNoFallback();
        var client = Minecraft.getInstance();
        var camera = client.gameRenderer.mainCamera();
        var view = TerrainBridge.cameraFrame();
        var expected = cameraPose();
        if (WaterSweepResidency.enabled()) WaterSweepResidency.record(capture.frames(), TerrainBridge.snapshot());
        var position = camera.position();
        if (Boolean.getBoolean("mcvulkanrt.waterSweepStaticOccluders")) {
            for (var entity : client.level.entitiesForRendering()) if (entity != client.player)
                throw new AssertionError("Static-occluder fixture contains " + entity.getType() + " at " + entity.position());
        }
        if (view == null || position.distanceToSqr(expected.position) > POSE_TOLERANCE * POSE_TOLERANCE
                || Math.abs(view.x() - position.x) > POSE_TOLERANCE || Math.abs(view.y() - position.y) > POSE_TOLERANCE
                || Math.abs(view.z() - position.z) > POSE_TOLERANCE
                || Math.abs(camera.yRot() - expected.yaw) > 1e-4 || Math.abs(camera.xRot() - expected.pitch) > 1e-4) {
            throw new AssertionError("Water sweep camera mismatch at frame " + capture.frames() + ": " + position);
        }
        FogType medium = camera.getFluidInCamera();
        if (medium != (activeRoute.endsWith("-top") || activeRoute.equals("pool-top-open") || activeRoute.equals("pool-flow")
                ? FogType.NONE : FogType.WATER)) {
            throw new AssertionError("Unexpected camera medium " + medium + " at " + position + " on " + activeRoute);
        }
        if (isSideBoundaryRoute(activeRoute)) {
            int markerY = activeRoute.equals("pool-waterlogged") ? 74 : 72;
            int markerZ = activeRoute.equals("pool-waterlogged") ? 240 : 241;
            var marker = new BlockPos(-615, markerY, markerZ);
            var ray = client.level.clip(new ClipContext(position, Vec3.atCenterOf(marker),
                    ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, client.player));
            var gap = client.level.getBlockState(marker.west());
            if (!gap.isAir() || ray.getType() != net.minecraft.world.phys.HitResult.Type.BLOCK
                    || !ray.getBlockPos().equals(marker)) {
                throw new AssertionError("Pool side opening or collision target changed at frame "
                        + capture.frames() + ": expected " + marker + ", got " + ray.getBlockPos()
                        + " at " + ray.getLocation() + ", gap=" + gap);
            }
            var target = Vec3.atCenterOf(marker);
            double rayX = target.x - position.x, rayZ = target.z - position.z;
            double expectedWaterExitDistance = (-616 - position.x) * Math.sqrt(rayX * rayX + rayZ * rayZ) / rayX;
            MCVulkanRTClient.LOG.info("WATER_SIDE_BOUNDARY_COLLIDER frame={} route={} origin={} target={} hitBlock={} hitLocation={} colliderHitDistance={} expectedPlaneDistanceOnColliderRay={}",
                    capture.frames(), activeRoute, position, marker, ray.getBlockPos(), ray.getLocation(),
                    position.distanceTo(ray.getLocation()), expectedWaterExitDistance);
        }
        if (activeRoute.equals("pool-flow")) verifyFlowingWaterRay(client.level, position, capture.frames());
        if (activeRoute.equals("pool-waterlogged")) verifyWaterloggedRay(client.level, position, capture.frames());
        if (!TerrainBridge.worldPresented()) throw new AssertionError("Water sweep has an unlit frame: " + capture.frames());
        if (activeRoute.startsWith("pool-") && !isSideBoundaryRoute(activeRoute) && !TIMING_ONLY)
            logPoolReceiverLighting(client.level, capture.frames());
        var target = client.gameRenderer.mainRenderTarget();
        if (target.width != view.width || target.height != view.height) {
            throw new AssertionError("Water sweep camera and framebuffer extents differ");
        }
        boolean sweepsAlongX = activeRoute.equals("pool-side") || activeRoute.equals("pool-reload");
        int crossedSection = SectionPos.posToSectionCoord(sweepsAlongX ? position.x : position.z);
        capture.frame(view, TIMING_ONLY ? null : (GlTexture) target.getColorTexture(), crossedSection,
                expected.yaw, expected.pitch);
        if (TIMING_ONLY && capture.frames() == FRAME_COUNT) ComponentTiming.endWindow(FRAME_COUNT);
    }

    private static boolean requiresBoundaryPhoton(String route) {
        return route.equals("pool-top") || route.equals("pool-top-open") || route.equals("pool-side")
                || route.equals("pool-flow") || route.equals("pool-waterlogged")
                || route.equals("pool-reload") || isCriticalAngleRoute(route);
    }

    private static boolean isCriticalAngleRoute(String route) {
        return route.equals("pool-up-critical") || route.equals("pool-up-critical-night")
                || route.equals("pool-up-open") || route.equals("pool-up-layered");
    }

    private static boolean isNightRoute(String route) {
        return route.equals("pool-up-night") || route.equals("pool-up-critical-night");
    }

    private static boolean isSideBoundaryRoute(String route) {
        return route.equals("pool-side") || route.equals("pool-waterlogged") || route.equals("pool-reload");
    }

    private static void verifyFlowingWaterRay(ClientLevel level, Vec3 origin, int frame) {
        var position = new BlockPos(-638, 73, 240);
        var fluid = level.getFluidState(position);
        if (!fluid.is(FluidTags.WATER) || fluid.isSource()) {
            throw new AssertionError("Flowing-water sample changed at frame " + frame + ": " + fluid);
        }
        var target = new Vec3(-637.5, 73.5, 240.5);
        var ray = level.clip(new ClipContext(origin, target, ClipContext.Block.COLLIDER,
                ClipContext.Fluid.ANY, Minecraft.getInstance().player));
        if (ray.getType() != net.minecraft.world.phys.HitResult.Type.BLOCK || !ray.getBlockPos().equals(position)) {
            throw new AssertionError("Flowing-water boundary ray missed " + position + " at frame " + frame
                    + ": hit=" + ray.getBlockPos() + " location=" + ray.getLocation());
        }
        MCVulkanRTClient.LOG.info("WATER_FLOWING_BOUNDARY_RAY frame={} fluidBlock={} fluid={} hitLocation={} distance={}",
                frame, position, fluid, ray.getLocation(), origin.distanceTo(ray.getLocation()));
    }

    private static void verifyWaterloggedRay(ClientLevel level, Vec3 origin, int frame) {
        var position = new BlockPos(-633, 74, 240);
        var state = level.getBlockState(position);
        var fluid = level.getFluidState(position);
        if (!state.is(Blocks.OAK_SLAB) || !state.getValue(SlabBlock.WATERLOGGED)
                || !fluid.is(FluidTags.WATER) || origin.y <= position.getY() + .5 || origin.y >= position.getY() + fluid.getOwnHeight()) {
            throw new AssertionError("Waterlogged ray no longer crosses the slab's water volume at frame " + frame
                    + ": block=" + state + " fluid=" + fluid + " origin=" + origin);
        }
        var marker = new BlockPos(-615, 74, 240);
        var ray = level.clip(new ClipContext(origin, Vec3.atCenterOf(marker),
                ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, Minecraft.getInstance().player));
        if (ray.getType() != net.minecraft.world.phys.HitResult.Type.BLOCK || !ray.getBlockPos().equals(marker)) {
            throw new AssertionError("Waterlogged same-medium ray was obstructed at frame " + frame
                    + ": expected=" + marker + " hit=" + ray.getBlockPos());
        }
        MCVulkanRTClient.LOG.info("WATERLOGGED_BOUNDARY_RAY frame={} slab={} fluid={} camera={} hitBlock={} hitLocation={}",
                frame, position, fluid, origin, ray.getBlockPos(), ray.getLocation());
    }

    private static void logPoolReceiverLighting(ClientLevel level, int frame) {
        boolean shadowPlatform = activeRoute.equals("pool-shadow-top");
        var receiver = shadowPlatform ? new BlockPos(-634, 83, 240) : new BlockPos(-628, 68, 240);
        var receiverBlock = Blocks.CONCRETE.pick(shadowPlatform ? DyeColor.LIGHT_GRAY : DyeColor.YELLOW);
        var state = level.getBlockState(receiver);
        var fluid = level.getFluidState(receiver);
        var camera = Minecraft.getInstance().gameRenderer.mainCamera();
        var target = Vec3.atCenterOf(receiver);
        var receiverRay = level.clip(new ClipContext(camera.position(), target,
                ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, Minecraft.getInstance().player));
        if (receiverRay.getType() != net.minecraft.world.phys.HitResult.Type.BLOCK
                || !level.getBlockState(receiverRay.getBlockPos()).is(receiverBlock)
                || (shadowPlatform && receiverRay.getBlockPos().getY() != receiver.getY())) {
            throw new AssertionError("Pool receiver is hidden at frame " + frame + " on " + activeRoute
                    + ": receiver surface=" + receiver + ", first opaque hit=" + receiverRay.getBlockPos()
                    + " state=" + level.getBlockState(receiverRay.getBlockPos()));
        }
        MCVulkanRTClient.LOG.info("WATER_POOL_RECEIVER_RAY frame={} route={} origin={} target={} hitType={} hitBlock={} hitLocation={} distance={}",
                frame, activeRoute, camera.position(), target, receiverRay.getType(), receiverRay.getBlockPos(),
                receiverRay.getLocation(), camera.position().distanceTo(receiverRay.getLocation()));
        var incidentSample = receiver.above();
        int blockLight = level.getBrightness(LightLayer.BLOCK, incidentSample);
        int skyLight = level.getBrightness(LightLayer.SKY, incidentSample);
        var response = MinecraftLighting.hostResponse();
        String hostRgb = response == null ? "unavailable" : String.format(java.util.Locale.ROOT,
                "[%.6f,%.6f,%.6f]", response.sample(0, blockLight / 15f, skyLight / 15f),
                response.sample(1, blockLight / 15f, skyLight / 15f), response.sample(2, blockLight / 15f, skyLight / 15f));
        MCVulkanRTClient.LOG.info("WATER_POOL_RECEIVER_LIGHT frame={} route={} receiver={} block={} fluid={} incidentSamplePosition={} incidentSampleBlock={} incidentSampleFluid={} blockLight={} skyLight={} hostResponseCoordinates={} hostRgb={} skyFactor={}",
                frame, activeRoute, receiver, state, fluid, incidentSample, level.getBlockState(incidentSample),
                level.getFluidState(incidentSample), blockLight, skyLight,
                String.format(java.util.Locale.ROOT, "[local=%.6f,sky=%.6f]", blockLight / 15f, skyLight / 15f),
                hostRgb, MinecraftLighting.skyFactor());
        if (frame == 0 || frame == 40 || frame == FRAME_COUNT - 1) {
            var column = new StringBuilder();
            for (int y = 82; y >= 68; y--) {
                var position = new BlockPos(receiver.getX(), y, receiver.getZ());
                int sampleBlock = level.getBrightness(LightLayer.BLOCK, position);
                int sampleSky = level.getBrightness(LightLayer.SKY, position);
                if (column.length() != 0) column.append(';');
                column.append(y).append(':').append(level.getBlockState(position).getBlock())
                        .append("/sky=").append(sampleSky)
                        .append("/block=").append(sampleBlock);
                if (response != null) column.append("/host=").append(String.format(java.util.Locale.ROOT,
                        "%.4f,%.4f,%.4f", response.sample(0, sampleBlock / 15f, sampleSky / 15f),
                        response.sample(1, sampleBlock / 15f, sampleSky / 15f),
                        response.sample(2, sampleBlock / 15f, sampleSky / 15f)));
            }
            MCVulkanRTClient.LOG.info("WATER_POOL_LIGHT_COLUMN frame={} route={} x={} z={} samples={}",
                    frame, activeRoute, receiver.getX(), receiver.getZ(), column);
        }
    }

    private static void requireNoFallback() {
        if (RenderStatus.current().mode() == RenderStatus.Mode.FALLBACK) throw new AssertionError("Water sweep lost RT");
    }
}
