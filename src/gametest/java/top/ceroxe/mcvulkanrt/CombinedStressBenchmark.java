package top.ceroxe.mcvulkanrt;

import com.google.gson.GsonBuilder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Set;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.impl.client.gametest.threading.ThreadingImpl;
import net.minecraft.client.InactivityFpsLimit;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.worldselection.WorldCreationUiState;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.glfw.GLFW;
import top.ceroxe.mcvulkanrt.benchmark.RealtimeWindow;
import top.ceroxe.mcvulkanrt.bridge.FrameDeliveryProbe;
import top.ceroxe.mcvulkanrt.bridge.TerrainBridge;
import top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming;
import top.ceroxe.mcvulkanrt.renderer.TerrainRenderer;

/** Test-only continuous streaming/camera stress. Shared unchanged by API 5 and API 8 runs. */
public final class CombinedStressBenchmark implements FabricClientGameTest {
    private static final boolean SAVED_ROUTE = Boolean.getBoolean("mcvulkanrt.combinedStress1122");
    // Leave two blocks of clearance above the 1122 shoreline so the first landed tick cannot cancel creative flight.
    private static final Vec3 ACCEPTANCE_START = new Vec3(-856.53, 66, 107.696);
    private static final long GENERATED_SEED = 20261025;
    private static final int TICKS = Integer.getInteger("mcvulkanrt.stressTicks", 600);
    private static final int LEG_TICKS = 60;
    private static final boolean LEGACY_ROUTE = Boolean.getBoolean("mcvulkanrt.legacyCombinedStress");
    private static final double STEP_BLOCKS = SAVED_ROUTE ? 2 : Boolean.getBoolean("mcvulkanrt.checkRtContinuity") ? .65 : 6;
    private static final int[] STREAM_HEADINGS = {0, 35, 0, -35};
    private static final boolean RT_ENABLED = !Boolean.getBoolean("mcvulkanrt.stressNoRt");
    private static final float SPEED = Float.parseFloat(System.getProperty("mcvulkanrt.stressFlyingSpeed", ".18"));
    private static final int[] HEADINGS = {135, 45, 135, 225, 135, 45, 135, 225};
    private static final Path OUTPUT = Path.of(System.getProperty("mcvulkanrt.benchmarkOutput", "benchmark"));
    private static final int CAPACITY = 200_000;
    private static final long[] intervals = new long[CAPACITY], frameTimes = new long[CAPACITY];
    private static final double[] frameX = new double[CAPACITY], frameY = new double[CAPACITY], frameZ = new double[CAPACITY];
    private static final float[] frameYaw = new float[CAPACITY], framePitch = new float[CAPACITY];
    private static final int[] frameTick = new int[CAPACITY], frameChunks = new int[CAPACITY], frameSections = new int[CAPACITY], frameMode = new int[CAPACITY];
    private static final String[] frameDetail = new String[CAPACITY];
    private static final it.unimi.dsi.fastutil.longs.LongOpenHashSet visited = new it.unimi.dsi.fastutil.longs.LongOpenHashSet();
    private static volatile boolean running, finished;
    private static long started, lastFrame, tracedBefore, reusedBefore, missedBefore, missedAfter;
    private static int tick, count, hardTurns, pauseTicks, jumpEdgeTick;
    private static int movingTicks, collisionTicks;
    private static double previousX, previousZ, distance, startX, startY, startZ, minimumY;
    private static long worldSeed;
    private static Instant sampleStartedUtc, sampleEndedUtc;
    private static Window window;
    private static FrameDeliveryProbe.Totals deliveryStart, deliveryEnd;
    private static final SlowFrame slowFrame = new SlowFrame();

    @jdk.jfr.Name("mcvulkanrt.CombinedStressWindow")
    @jdk.jfr.StackTrace(false)
    static final class Window extends jdk.jfr.Event { int ticks, frames; double fps; }
    @jdk.jfr.Name("mcvulkanrt.CombinedStressSlowFrame")
    @jdk.jfr.StackTrace(false)
    static final class SlowFrame extends jdk.jfr.Event {
        int frame, tick, leg, chunks, sections; String waitingReason; double intervalMs, x, y, z; float yaw, pitch;
    }
    @jdk.jfr.Name("mcvulkanrt.CombinedStressRoutePoint")
    @jdk.jfr.StackTrace(false)
    static final class RoutePoint extends jdk.jfr.Event {
        int tick, leg, heading, chunks; boolean paused; double x, y, z, distance;
    }
    static {
        if (LEGACY_ROUTE) ClientTickEvents.START_CLIENT_TICK.register(CombinedStressBenchmark::move);
        else ClientTickEvents.END_CLIENT_TICK.register(CombinedStressBenchmark::move);
    }

    @Override public void runTest(ClientGameTestContext context) { run(context); }

    static void run(ClientGameTestContext context) {
        if (TICKS < 120 || TICKS > 3600 || !Float.isFinite(SPEED) || SPEED < .04f || SPEED > .3f)
            throw new IllegalArgumentException("Stress duration/speed outside the supported test range");
        System.setProperty("mcvulkanrt.disabled", Boolean.toString(!RT_ENABLED));
        if (!RT_ENABLED) RenderStatus.disabled();
        boolean foreground = Boolean.getBoolean("mcvulkanrt.visibleAcceptance");
        if (FrameDeliveryProbe.requested() && !foreground)
            throw new IllegalArgumentException("Frame generation stress requires a foreground window");
        int width = Integer.getInteger("mcvulkanrt.benchmarkWidth", 2560);
        int height = Integer.getInteger("mcvulkanrt.benchmarkHeight", 1494);
        int rd = Integer.getInteger("mcvulkanrt.benchmarkRenderDistance", 12);
        context.runOnClient(client -> {
            client.options.fullscreen().set(false);
            client.getWindow().setWindowed(width, height);
            client.options.framerateLimit().set(net.minecraft.client.Options.UNLIMITED_FRAMERATE_CUTOFF);
            client.options.enableVsync().set(false);
            client.options.inactivityFpsLimit().set(InactivityFpsLimit.MINIMIZED);
            client.options.renderDistance().set(rd);
            client.options.simulationDistance().set(5);
            client.options.cloudStatus().set(net.minecraft.client.CloudStatus.OFF);
            client.options.vignette().set(false);
            client.options.chatVisibility().set(net.minecraft.world.entity.player.ChatVisiblity.HIDDEN);
            if (SAVED_ROUTE) client.options.pauseOnLostFocus = false;
            client.options.maxAnisotropyBit().set(3);
            client.options.textureFiltering().set(net.minecraft.client.TextureFilteringMethod.ANISOTROPIC);
            if (foreground) {
                GLFW.glfwShowWindow(client.getWindow().handle());
                GLFW.glfwFocusWindow(client.getWindow().handle());
                client.getWindow().setTitle("MCVulkanRT | Streaming stress (FG "
                        + (FrameDeliveryProbe.requested() ? "On" : "Off") + ")");
            } else if (GLFW.glfwGetWindowAttrib(client.getWindow().handle(), GLFW.GLFW_VISIBLE) != 0) {
                throw new AssertionError("Combined automatic stress window must remain hidden");
            }
        });
        if (SAVED_ROUTE) {
            context.runOnClient(client -> client.createWorldOpenFlows().openWorld("combined-stress-fixture", () -> {
                throw new AssertionError("Combined stress fixture opening was cancelled");
            }));
            context.waitFor(client -> client.player != null && client.level != null && client.gui.screen() == null, 2400);
        } else {
            context.worldBuilder().adjustSettings(creator -> {
                creator.setWorldType(new WorldCreationUiState.WorldTypeEntry(creator.getSettings().worldgenLoadContext()
                        .lookupOrThrow(Registries.WORLD_PRESET).getOrThrow(WorldPresets.NORMAL)));
                creator.setSeed(Long.toString(GENERATED_SEED));
                creator.setGameMode(WorldCreationUiState.SelectedGameMode.CREATIVE);
                creator.setAllowCommands(true);
            }).create();
        }
        try (WorldCleanup cleanup = () -> disconnectAfterSampling(context)) {
            var server = context.computeOnClient(Minecraft::getSingleplayerServer);
            var setup = server.submit(() -> prepareWorld(server));
            context.waitFor(client -> setup.isDone(), 600);
            setup.join();
            if (SAVED_ROUTE && !context.computeOnClient(client -> client.gui.hud.isHidden())) {
                context.getInput().pressKey(options -> options.keyToggleGui);
                context.waitFor(client -> client.gui.hud.isHidden(), 120);
            }
            if (SAVED_ROUTE) {
                context.waitFor(client -> client.player.getAbilities().mayfly
                        && Math.abs(client.player.getX() - ACCEPTANCE_START.x) < .1
                        && Math.abs(client.player.getZ() - ACCEPTANCE_START.z) < .1, 600);
                context.runOnClient(client -> {
                    client.player.getAbilities().flying = true;
                    client.player.getAbilities().setFlyingSpeed(SPEED);
                    client.player.onUpdateAbilities();
                });
            }
            context.waitFor(client -> client.player.getAbilities().flying && !client.player.onGround()
                    && client.player.getAbilities().getFlyingSpeed() == SPEED, 600);
            long[] stableSince = {System.nanoTime()};
            String[] lastWait = {null};
            context.waitFor(client -> {
                var status = RenderStatus.current();
                int missing = missingChunks(client);
                boolean terrainReady = client.levelRenderer.hasRenderedAllSections();
                if (!terrainReady || missing != 0
                        || status.mode() != (RT_ENABLED ? RenderStatus.Mode.ACTIVE : RenderStatus.Mode.DISABLED)) {
                    stableSince[0] = System.nanoTime();
                    if (!status.detail().equals(lastWait[0])) {
                        lastWait[0] = status.detail();
                        MCVulkanRTClient.LOG.info("COMBINED_STRESS_WARMUP: status={}, reason={}, terrainReady={}, missingChunks={}",
                                status.mode(), status.detail(), terrainReady, missing);
                    }
                }
                return System.nanoTime() - stableSince[0] >= 3_000_000_000L;
            }, 3600);
            if (foreground) context.runOnClient(client -> GLFW.glfwFocusWindow(client.getWindow().handle()));
            if (FrameDeliveryProbe.requested()) {
                long until = System.nanoTime() + Duration.ofSeconds(20).toNanos();
                RealtimeWindow.run(Duration.ofSeconds(22),
                        () -> FrameDeliveryProbe.isGenerating() || System.nanoTime() >= until);
                if (!FrameDeliveryProbe.isGenerating())
                    throw new AssertionError("No foreground FG output before stress sample");
            }
            context.runOnClient(client -> {
                client.player.getAbilities().setFlyingSpeed(SPEED);
                tick = count = hardTurns = pauseTicks = 0;
                movingTicks = collisionTicks = 0;
                releaseKeys(client);
                client.player.setDeltaMovement(Vec3.ZERO);
                jumpEdgeTick = -100;
                distance = 0; visited.clear();
                startX = previousX = client.player.getX(); startY = client.player.getY(); startZ = previousZ = client.player.getZ();
                minimumY = client.player.getY() - 24;
                tracedBefore = RT_ENABLED ? TerrainRenderer.tracedFrames() : 0; reusedBefore = RT_ENABLED ? TerrainRenderer.reusedFrames() : 0;
                missedBefore = TerrainBridge.missedAfterTakeover();
                finished = false; lastFrame = 0; started = System.nanoTime();
                sampleStartedUtc = Instant.now();
                ComponentTiming.beginWindow(RT_ENABLED, true);
                ComponentTiming.nameWindow("combined-stress");
                deliveryStart = FrameDeliveryProbe.totals();
                window = new Window(); window.begin(); running = true;
                MCVulkanRTClient.LOG.info("COMBINED_STRESS_TIMING_WINDOW_BEGIN utc={}", sampleStartedUtc);
                MCVulkanRTClient.LOG.info("COMBINED_STRESS_START: route={}, ticks={}, blocksPerTick={}, legacyFlyingSpeed={}, legTicks={}, pauseTicksPerLeg={}, yawAmplitude=135, yawHz=3.2, pitchHz=2.7, snapEverySeconds=.75, extent={}x{}, RD={}, heapMiB={}, seed={}, initialChunks={}, x={}, y={}, z={}",
                        routeName(), TICKS, LEGACY_ROUTE ? null : STEP_BLOCKS, LEGACY_ROUTE ? SPEED : null,
                        LEG_TICKS, LEGACY_ROUTE ? 5 : 0, width, height, rd, Runtime.getRuntime().maxMemory()/1048576,
                        worldSeed, client.level.getChunkSource().getLoadedChunksCount(), startX, startY, startZ);
            });
            try { RealtimeWindow.run(Duration.ofSeconds(TICKS / 20 + 120), () -> finished); }
            finally { context.runOnClient(client -> {
                deliveryEnd = FrameDeliveryProbe.totals();
                missedAfter = TerrainBridge.missedAfterTakeover();
                sampleEndedUtc = Instant.now();
                running = false;
                releaseKeys(client);
                ComponentTiming.endWindow(lastFrame == 0 ? 0 : count + 1);
                MCVulkanRTClient.LOG.info("COMBINED_STRESS_TIMING_WINDOW_END utc={}", sampleEndedUtc);
            }); }
            context.runOnClient(client -> { try { save(client, width, height, rd); } catch (java.io.IOException failure) { throw new java.io.UncheckedIOException(failure); } });
        } finally { running = false; }
    }

    private static void prepareWorld(MinecraftServer server) {
        var player = server.getPlayerList().getPlayers().getFirst();
        var level = server.overworld();
        worldSeed = level.getSeed();
        var commands = server.getCommands();
        var source = server.createCommandSourceStack();
        commands.performPrefixedCommand(source, "gamemode creative @a");
        commands.performPrefixedCommand(source, "time set 9000");
        commands.performPrefixedCommand(source, "weather clear");
        server.getGameRules().set(GameRules.ADVANCE_TIME, false, server);
        server.getGameRules().set(GameRules.ADVANCE_WEATHER, false, server);
        int x = LEGACY_ROUTE ? player.blockPosition().getX() : 0;
        int z = LEGACY_ROUTE ? player.blockPosition().getZ() : 112;
        Vec3 start = ACCEPTANCE_START;
        if (!SAVED_ROUTE) {
            level.getChunk(x >> 4, z >> 4);
            start = new Vec3(x + .5, level.getHeight(Heightmap.Types.WORLD_SURFACE, x, z) + 64, z + .5);
        }
        player.getAbilities().flying = true;
        player.getAbilities().setFlyingSpeed(SPEED);
        player.onUpdateAbilities();
        player.teleportTo(level, start.x, start.y, start.z, Set.of(), 135, 25, true);
    }

    private static void disconnectAfterSampling(ClientGameTestContext context) {
        var client = context.computeOnClient(instance -> instance);
        // Submit from the test thread so the client queues the disconnect instead of running it inline.
        var disconnected = client.submit(() -> client.disconnect(new TitleScreen(), false));
        RealtimeWindow.run(Duration.ofMinutes(2), () -> {
            if (!disconnected.isDone()) return false;
            disconnected.join();
            return !ThreadingImpl.isServerRunning;
        });
    }

    @FunctionalInterface
    private interface WorldCleanup extends AutoCloseable {
        @Override void close();
    }

    private static void move(Minecraft client) {
        if (!running || client.player == null || client.level == null) return;
        double x = client.player.getX(), z = client.player.getZ();
        double step = Math.hypot(x - previousX, z - previousZ);
        distance += step; previousX = x; previousZ = z;
        if (step >= STEP_BLOCKS * .9) movingTicks++;
        visited.add(((long)client.player.chunkPosition().x() & 0xffffffffL) | ((long)client.player.chunkPosition().z() << 32));
        if (tick >= TICKS) { finished = true; releaseKeys(client); return; }
        if (!client.player.getAbilities().flying) throw new AssertionError("Creative flight stopped at stress tick " + tick);
        camera(client);
        if (!LEGACY_ROUTE) {
            int heading = STREAM_HEADINGS[(tick / LEG_TICKS) % STREAM_HEADINGS.length];
            if (tick % LEG_TICKS == 0) recordRoutePoint(client, heading, false);
            double radians = Math.toRadians(heading);
            double dx = -Math.sin(radians) * STEP_BLOCKS;
            double dz = Math.cos(radians) * STEP_BLOCKS;
            double targetY = minimumY;
            // Read only loaded terrain and start climbing before reaching taller sections.
            for (int stepsAhead = 0; stepsAhead <= 12; stepsAhead += 2) {
                int sx = Mth.floor(x + dx * stepsAhead), sz = Mth.floor(z + dz * stepsAhead);
                if (client.level.getChunkSource().hasChunk(sx >> 4, sz >> 4)) {
                    targetY = Math.max(targetY, client.level.getHeight(Heightmap.Types.WORLD_SURFACE, sx, sz) + 48);
                }
            }
            double dy = Mth.clamp(targetY - client.player.getY(), -.75, 2.5);
            // Apply through the ordinary collision path. The next player tick sends the position packet.
            client.player.move(MoverType.SELF, new Vec3(dx, dy, dz));
            if (client.player.horizontalCollision) collisionTicks++;
            tick++;
            return;
        }
        int heading = HEADINGS[(tick / LEG_TICKS) % HEADINGS.length];
        boolean paused = tick % LEG_TICKS >= LEG_TICKS - 5;
        double relative = Math.toRadians(Mth.wrapDegrees(heading - client.player.getYRot()));
        double forward = Math.cos(relative), left = -Math.sin(relative);
        client.options.keyUp.setDown(!paused && forward > .382683432365);
        client.options.keyDown.setDown(!paused && forward < -.382683432365);
        client.options.keyLeft.setDown(!paused && left > .382683432365);
        client.options.keyRight.setDown(!paused && left < -.382683432365);
        client.options.keySprint.setDown(!paused);
        if (paused) pauseTicks++;
        int ground = client.level.getHeight(Heightmap.Types.WORLD_SURFACE, Mth.floor(x), Mth.floor(z));
        double targetY = Math.max(minimumY, ground + 64);
        boolean climb = client.player.getY() < targetY - 3;
        if (climb && !client.options.keyJump.isDown()) {
            climb = tick - jumpEdgeTick >= 8;
            if (climb) jumpEdgeTick = tick;
        }
        client.options.keyJump.setDown(climb);
        client.options.keyShift.setDown(client.player.getY() > targetY + 3);
        if (tick % LEG_TICKS == 0) recordRoutePoint(client, heading, paused);
        tick++;
    }

    private static void recordRoutePoint(Minecraft client, int heading, boolean paused) {
        if (tick != 0) hardTurns++;
        RoutePoint event = new RoutePoint();
        event.tick = tick;
        event.leg = tick / LEG_TICKS;
        event.heading = heading;
        event.chunks = client.level.getChunkSource().getLoadedChunksCount();
        event.paused = paused;
        event.x = client.player.getX();
        event.y = client.player.getY();
        event.z = client.player.getZ();
        event.distance = distance;
        event.commit();
        MCVulkanRTClient.LOG.info("COMBINED_STRESS_POINT: tick={}, leg={}, heading={}, distance={}, visitedChunks={}, loadedChunks={}, missingViewChunks={}, x={}, y={}, z={}",
                tick, event.leg, heading, Math.round(distance), visited.size(), event.chunks, missingChunks(client), event.x, event.y, event.z);
    }

    public static void beforeFrame(Minecraft client) { if (running && client.player != null) camera(client); }
    private static void camera(Minecraft client) {
        double seconds = LEGACY_ROUTE ? (System.nanoTime() - started) / 1e9
                : (tick + client.getDeltaTracker().getGameTimeDeltaPartialTick(false)) / 20.0;
        int heading = LEGACY_ROUTE ? HEADINGS[(Math.min(tick, TICKS - 1) / LEG_TICKS) % HEADINGS.length] : 0;
        float snap = ((int)(seconds / .75) & 1) == 0 ? 90 : -90;
        float yaw = heading + snap + (float)(135 * Math.sin(seconds * Math.PI * 2 * 3.2));
        float pitch = 22 + (float)(55 * Math.sin(seconds * Math.PI * 2 * 2.7));
        client.player.setYRot(yaw); client.player.yRotO = yaw;
        client.player.setXRot(pitch); client.player.xRotO = pitch;
    }
    public static void afterFrame(Minecraft client) {
        if (!running || client.player == null || client.level == null) return;
        long now = System.nanoTime();
        ComponentTiming.traceFrame(lastFrame == 0 ? 0 : now - lastFrame, client.player.getYRot(), client.player.getXRot());
        if (lastFrame != 0) {
            if (count >= CAPACITY) throw new AssertionError("Combined stress frame buffer full");
            long duration = now - lastFrame;
            intervals[count]=duration; frameTimes[count]=now; frameTick[count]=tick;
            frameX[count]=client.player.getX(); frameY[count]=client.player.getY(); frameZ[count]=client.player.getZ();
            frameYaw[count]=client.player.getYRot(); framePitch[count]=client.player.getXRot();
            frameChunks[count]=client.level.getChunkSource().getLoadedChunksCount();
            var status=RenderStatus.current();frameSections[count]=status.sections(); frameMode[count]=status.mode().ordinal();
            if(status.mode()==RenderStatus.Mode.WAITING)frameDetail[count]=status.detail();
            if (duration >= 8_000_000L && slowFrame.isEnabled()) {
                slowFrame.end(); slowFrame.frame=count; slowFrame.tick=tick; slowFrame.leg=tick/LEG_TICKS;
                slowFrame.intervalMs=duration/1e6; slowFrame.chunks=frameChunks[count]; slowFrame.sections=frameSections[count];
                slowFrame.x=frameX[count]; slowFrame.y=frameY[count]; slowFrame.z=frameZ[count];
                slowFrame.yaw=frameYaw[count]; slowFrame.pitch=framePitch[count]; slowFrame.waitingReason=frameDetail[count];slowFrame.commit();
            }
            count++;
        }
        lastFrame=now; if(slowFrame.isEnabled()) slowFrame.begin();
    }
    private static void releaseKeys(Minecraft client) {
        client.options.keyUp.setDown(false); client.options.keyDown.setDown(false);
        client.options.keyLeft.setDown(false); client.options.keyRight.setDown(false);
        client.options.keyJump.setDown(false); client.options.keyShift.setDown(false); client.options.keySprint.setDown(false);
    }
    private static int missingChunks(Minecraft client) {
        var center=client.player.chunkPosition(); int rd=client.options.getEffectiveRenderDistance(), missing=0;
        for(int x=center.x()-rd-1;x<=center.x()+rd+1;x++) for(int z=center.z()-rd-1;z<=center.z()+rd+1;z++)
            if(net.minecraft.server.level.ChunkTrackingView.isInViewDistance(center.x(),center.z(),rd,x,z)
                    &&client.level.getChunkSource().getChunk(x,z,ChunkStatus.FULL,false)==null) missing++;
        return missing;
    }
    private static void save(Minecraft client, int width, int height, int rd) throws java.io.IOException {
        if(count<2) throw new AssertionError("Insufficient stress frames");
        long[] sorted=Arrays.copyOf(intervals,count); Arrays.sort(sorted);
        long total=0; int over16=0,over25=0,over33=0,over50=0,over100=0,waiting=0,fallback=0,unexpected=0,run=0,longest=0;
        int loadedMin=Integer.MAX_VALUE,loadedMax=0,sectionMin=Integer.MAX_VALUE,sectionMax=0;
        var csv=new StringBuilder("frame,monotonic_ns,elapsed_seconds,interval_ms,route_tick,leg,x,y,z,yaw,pitch,loaded_chunks,rt_sections,mode,waiting_reason\n");
        for(int i=0;i<count;i++) {
            long ns=intervals[i]; total+=ns;
            if(ns>16_666_667L){over16++;longest=Math.max(longest,++run);}else run=0;
            if(ns>25_000_000L)over25++; if(ns>33_333_333L)over33++; if(ns>50_000_000L)over50++; if(ns>100_000_000L)over100++;
            int mode=frameMode[i]; if(mode==RenderStatus.Mode.WAITING.ordinal())waiting++;
            else if(mode!=(RT_ENABLED ? RenderStatus.Mode.ACTIVE : RenderStatus.Mode.DISABLED).ordinal())unexpected++;
            if(mode==RenderStatus.Mode.FALLBACK.ordinal())fallback++;
            loadedMin=Math.min(loadedMin,frameChunks[i]);loadedMax=Math.max(loadedMax,frameChunks[i]);
            sectionMin=Math.min(sectionMin,frameSections[i]);sectionMax=Math.max(sectionMax,frameSections[i]);
            csv.append(i).append(',').append(frameTimes[i]).append(',').append((frameTimes[i]-started)/1e9).append(',').append(ns/1e6).append(',')
                .append(frameTick[i]).append(',').append(Math.min(frameTick[i],TICKS-1)/LEG_TICKS).append(',')
                .append(frameX[i]).append(',').append(frameY[i]).append(',').append(frameZ[i]).append(',')
                .append(frameYaw[i]).append(',').append(framePitch[i]).append(',').append(frameChunks[i]).append(',').append(frameSections[i]).append(',')
                .append(RenderStatus.Mode.values()[mode].name()).append(',').append(frameDetail[i]==null?"":frameDetail[i]).append('\n');
        }
        double fps=count*1e9/total;
        window.ticks=tick;window.frames=count;window.fps=fps;window.end();window.commit();
        var result=new LinkedHashMap<String,Object>();
        result.put("schema",1);result.put("route",routeName());result.put("seed",worldSeed);
        result.put("blocksPerTick", LEGACY_ROUTE ? null : STEP_BLOCKS);
        result.put("ticks",tick);result.put("seconds",total/1e9);result.put("frames",count);result.put("fps",fps);result.put("meanMs",total/1e6/count);
        result.put("p50Ms",percentile(sorted,.5));result.put("p95Ms",percentile(sorted,.95));result.put("p99Ms",percentile(sorted,.99));result.put("p999Ms",percentile(sorted,.999));result.put("maxMs",sorted[count-1]/1e6);
        result.put("over16ms",over16);result.put("over25ms",over25);result.put("over33ms",over33);result.put("over50ms",over50);result.put("over100ms",over100);result.put("longestSlowRun",longest);
        var waitingReasons=new LinkedHashMap<String,Integer>();
        for(int i=0;i<count;i++)if(frameDetail[i]!=null)waitingReasons.merge(frameDetail[i],1,Integer::sum);
        result.put("waitingReasons",waitingReasons);result.put("waiting",waiting);result.put("fallback",fallback);result.put("unexpected",unexpected);
        result.put("rayTracing",RT_ENABLED);result.put("traced",RT_ENABLED ? TerrainRenderer.tracedFrames()-tracedBefore : 0);result.put("reused",RT_ENABLED ? TerrainRenderer.reusedFrames()-reusedBefore : 0);
        double netDistance = Math.hypot(client.player.getX() - startX, client.player.getZ() - startZ);
        double wallSeconds = (frameTimes[count - 1] - started) / 1e9;
        result.put("distanceBlocks",distance);result.put("netDistanceBlocks",netDistance);result.put("visitedChunks",visited.size());result.put("hardTurns",hardTurns);result.put("pauseTicks",pauseTicks);
        result.put("movingTicks", movingTicks);
        result.put("collisionTicks", collisionTicks);
        result.put("horizontalBlocksPerSecond", distance / wallSeconds);
        result.put("startX", startX);
        result.put("startY", startY);
        result.put("startZ", startZ);
        result.put("sampleStartedUtc", sampleStartedUtc.toString());
        result.put("sampleEndedUtc", sampleEndedUtc.toString());
        result.put("loadedMin",loadedMin);result.put("loadedMax",loadedMax);result.put("sectionsMin",sectionMin);result.put("sectionsMax",sectionMax);
        result.put("width",width);result.put("height",height);result.put("renderDistance",rd);
        if (LEGACY_ROUTE) result.put("flyingSpeed", SPEED);
        else result.put("targetBlocksPerTick", STEP_BLOCKS);
        long focused = deliveryEnd.focusedPresents() - deliveryStart.focusedPresents();
        long generated = deliveryEnd.generatedFrames() - deliveryStart.generatedFrames();
        boolean validFg = !FrameDeliveryProbe.requested() || (focused >= count * .95 && generated >= count * .95);
        result.put("frameGeneration", FrameDeliveryProbe.requested());
        if (FrameDeliveryProbe.requested()) {
            result.put("focusedPresents", focused); result.put("generatedFrames", generated);
            result.put("sdkOutputFps", (count + generated) * 1e9 / total);
        }
        boolean routeValid = LEGACY_ROUTE ? distance > 1000 && visited.size() > 50
                : distance >= TICKS * STEP_BLOCKS * .98 && netDistance >= TICKS * STEP_BLOCKS * .88
                    && movingTicks >= TICKS * .98 && collisionTicks == 0 && visited.size() >= TICKS * STEP_BLOCKS / 20;
        result.put("routeValid", routeValid);
        result.put("waitingFrames",waiting);
        result.put("unlitWorldFrames",missedAfter-missedBefore);
        result.put("valid",tick==TICKS && routeValid && waiting==0 && fallback==0 && unexpected==0 && missedAfter==missedBefore && validFg);
        Files.createDirectories(OUTPUT);
        Files.writeString(OUTPUT.resolve("combined-stress-rt.csv"),csv,StandardCharsets.UTF_8);
        Files.writeString(OUTPUT.resolve("combined-stress-rt.json"),new GsonBuilder().setPrettyPrinting().create().toJson(result)+"\n",StandardCharsets.UTF_8);
        MCVulkanRTClient.LOG.info("COMBINED_STRESS_RESULT: {}",result);
        if(!Boolean.TRUE.equals(result.get("valid")))throw new AssertionError("Invalid combined stress sample: "+result);
    }
    private static String routeName() {
        if (SAVED_ROUTE) return "1122-combined-stress";
        return LEGACY_ROUTE ? "combined-stream-turn-shake-v1" :
                Boolean.getBoolean("mcvulkanrt.checkRtContinuity") ? "combined-rt-continuity" : "combined-fast-traverse-v2";
    }
    private static double percentile(long[] sorted,double fraction){return sorted[(int)Math.ceil(count*fraction)-1]/1e6;}
}
