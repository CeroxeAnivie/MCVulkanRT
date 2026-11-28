package top.ceroxe.mcvulkanrt;

import com.mojang.blaze3d.opengl.GlTexture;
import com.mojang.blaze3d.textures.GpuTexture;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Locale;
import java.util.Set;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.minecraft.client.CameraType;
import net.minecraft.client.CloudStatus;
import net.minecraft.client.InactivityFpsLimit;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.client.gui.screens.worldselection.WorldCreationUiState;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.level.ParticleStatus;
import net.minecraft.world.entity.player.ChatVisiblity;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL21;
import org.lwjgl.opengl.GL45;
import org.lwjgl.system.MemoryUtil;
import top.ceroxe.mcvulkanrt.benchmark.FrameProbe;
import top.ceroxe.mcvulkanrt.benchmark.RealtimeWindow;
import top.ceroxe.mcvulkanrt.bridge.LiquidMedia;
import top.ceroxe.mcvulkanrt.bridge.OptionalLightingSignals;
import top.ceroxe.mcvulkanrt.renderer.TerrainRenderer;

/** Samples one scene per fresh client with only the exact dielectric signal switched off in the control. */
final class DielectricPerformanceChecks {
    private static final String DISABLE_DIELECTRIC = "mcvulkanrt.disableDielectricRadiance";
    private static final String SCENE_PROPERTY = "mcvulkanrt.dielectricPerformanceScene";
    private static final double CAMERA_X = 16.5, CAMERA_Y = -49.5, CAMERA_Z = 4.5;
    private static final float PITCH = 30;
    private static final Pose CAMERA = new Pose(new Vec3(CAMERA_X, CAMERA_Y, CAMERA_Z), 0, PITCH);
    private static final Pose SUBMERGED_CAMERA = new Pose(new Vec3(CAMERA_X, CAMERA_Y - 5, 7.5), 0, PITCH);
    private static final Duration SAMPLE_TIME = Duration.ofSeconds(8);
    private static final Duration WINDOW_TIMEOUT = Duration.ofSeconds(90);
    private static final int WARM_FRAMES = 120, SAMPLE_FRAMES = 300;

    private enum Scene {
        DRY("dry", 0, 0), SPARSE_GLASS("sparse-glass", .0015, .12), LARGE_WATER("large-water", .25, 1),
        SUBMERGED_FOREGROUND("submerged-foreground", 0, 0);

        final String id;
        final double minCoverage, maxCoverage;

        Scene(String id, double minCoverage, double maxCoverage) {
            this.id = id;
            this.minCoverage = minCoverage;
            this.maxCoverage = maxCoverage;
        }

        static Scene selected() {
            String id = System.getProperty(SCENE_PROPERTY);
            for (var scene : values()) if (scene.id.equals(id)) return scene;
            throw new IllegalArgumentException("Set -D" + SCENE_PROPERTY + " to dry, sparse-glass, large-water, or submerged-foreground");
        }
    }

    private DielectricPerformanceChecks() {}

    static void run(ClientGameTestContext context) {
        var scene = Scene.selected();
        boolean enabled = !Boolean.getBoolean(DISABLE_DIELECTRIC);
        if (scene == Scene.SUBMERGED_FOREGROUND && !enabled)
            throw new IllegalArgumentException("The submerged framebuffer check requires the dielectric radiance plane");
        if (enabled != (OptionalLightingSignals.DIELECTRIC_RADIANCE != null))
            throw new AssertionError("Dielectric signal availability does not match the requested mode; use a fresh client with API 8.0.0");
        if (Boolean.getBoolean("mcvulkanrt.disabled") || Boolean.getBoolean("mcvulkanrt.disableLiquidMedia")
                || Boolean.getBoolean("mcvulkanrt.disableLiquidSurface") || Boolean.getBoolean("mcvulkanrt.liquidShowNormals"))
            throw new IllegalArgumentException("Keep RT and normal liquid rendering enabled in both dielectric performance runs");
        int width = Integer.getInteger("mcvulkanrt.benchmarkWidth", 1600);
        int height = Integer.getInteger("mcvulkanrt.benchmarkHeight", 900);
        context.runOnClient(client -> {
            client.options.pauseOnLostFocus = false;
            client.options.fullscreen().set(false);
            client.getWindow().setWindowed(width, height);
            client.options.enableVsync().set(false);
            client.options.framerateLimit().set(Options.UNLIMITED_FRAMERATE_CUTOFF);
            client.options.inactivityFpsLimit().set(InactivityFpsLimit.MINIMIZED);
            client.options.renderDistance().set(5);
            client.options.simulationDistance().set(5);
            client.options.cloudStatus().set(CloudStatus.OFF);
            client.options.particles().set(ParticleStatus.MINIMAL);
            client.options.chatVisibility().set(ChatVisiblity.HIDDEN);
            client.options.improvedTransparency().set(false);
            client.options.bobView().set(false);
            client.options.vignette().set(false);
            client.options.fov().set(70);
            client.options.fovEffectScale().set(0.0);
            client.options.setCameraType(CameraType.FIRST_PERSON);
        });

        var probe = new CoverageProbe();
        var submerged = new SubmergedProbe();
        if (scene == Scene.SUBMERGED_FOREGROUND) {
            LevelRenderEvents.AFTER_SOLID_FEATURES.register(ignored -> submerged.before());
            LevelRenderEvents.AFTER_TRANSLUCENT_FEATURES.register(ignored -> submerged.after());
        } else LevelRenderEvents.END_MAIN.register(ignored -> probe.afterWorldMainPass());
        String mode = enabled ? "on" : "off";
        var csv = new StringBuilder("scene,exact_dielectric,width,height,frames,seconds,p50_ms,p99_ms,"
                + "traced_frames,reused_frames,covered_pixels_before,covered_pixels_after,coverage_before,coverage_after\n");
        try (var world = context.worldBuilder().adjustSettings(creator -> {
            var flat = creator.getSettings().worldgenLoadContext().lookupOrThrow(Registries.WORLD_PRESET)
                    .getOrThrow(WorldPresets.FLAT);
            creator.setWorldType(new WorldCreationUiState.WorldTypeEntry(flat));
            creator.setSeed("20261128");
            creator.setGenerateStructures(false);
            creator.setAllowCommands(true);
        }).create()) {
            try {
                prepareWorld(context, world);
                setScene(world, scene);
                if (scene == Scene.SUBMERGED_FOREGROUND) moveCamera(context, world, SUBMERGED_CAMERA);
                if (scene == Scene.LARGE_WATER || scene == Scene.SUBMERGED_FOREGROUND) {
                    world.getServer().waitFor(server -> server.overworld().getFluidTicks().count() == 0, 200);
                }
                world.getConnection().waitForChunksRender(false, 1200);
                warmUp(context, width, height);
                if (scene == Scene.SUBMERGED_FOREGROUND) {
                    submerged.verify(context);
                    return;
                }
                var before = probe.read(context, scene, enabled, width, height);
                // Let normal rendering resume after the synchronous mask readback, outside the sample.
                context.waitTicks(20);
                MCVulkanRTClient.LOG.info("DIELECTRIC_PERFORMANCE_READY scene={} exact={} coverage={}", scene.id, mode, before.fraction());
                var result = measure(context);
                var after = probe.read(context, scene, enabled, width, height);
                if (!before.pose.equals(after.pose)) throw new AssertionError("Camera moved during " + scene.id);
                csv.append(String.format(Locale.ROOT, "%s,%s,%d,%d,%d,%.3f,%.3f,%.3f,%d,%d,%d,%d,%.6f,%.6f%n",
                        scene.id, mode, width, height, result.frames(), result.seconds(), result.p50Ms(), result.p99Ms(),
                        result.tracedFrames(), result.reusedFrames(), before.covered, after.covered, before.fraction(), after.fraction()));
                MCVulkanRTClient.LOG.info("DIELECTRIC_PERFORMANCE scene={} exact={} coverage={}..{} {}",
                        scene.id, mode, before.fraction(), after.fraction(), result.summary());
            } finally {
                context.runOnClient(client -> { probe.pending = false; submerged.pending = false; });
                // Stop before Fabric closes the world: disconnect joins the integrated server.
                world.getServer().runOnServer(server -> server.halt(false));
            }
        }
        var output = Path.of(System.getProperty("mcvulkanrt.benchmarkOutput", "benchmark"));
        try {
            Files.createDirectories(output);
            Files.writeString(output.resolve("dielectric-performance-" + scene.id + "-" + mode + ".csv"), csv);
        } catch (IOException failure) {
            throw new UncheckedIOException("Could not write dielectric frame timings", failure);
        }
    }

    private static void prepareWorld(ClientGameTestContext context, TestSingleplayerContext world) {
        for (String command : new String[]{"gamerule minecraft:spawn_mobs false", "gamerule minecraft:advance_time false",
                "gamerule minecraft:advance_weather false", "gamerule minecraft:random_tick_speed 0",
                "time set noon", "weather clear", "gamemode spectator @a",
                "kill @e[type=!minecraft:player]"}) world.getServer().runCommand(command);
        moveCamera(context, world, CAMERA);
        world.getConnection().waitForChunksRender(false, 1200);
        for (String command : new String[]{"fill 1 -56 4 31 -56 39 minecraft:stone",
                "fill 1 -55 4 1 -53 39 minecraft:stone", "fill 31 -55 4 31 -53 39 minecraft:stone",
                "fill 2 -55 4 30 -53 4 minecraft:stone", "fill 2 -55 39 30 -49 39 minecraft:stone"})
            world.getServer().runCommand(command);
        // Visible opaque features at several distances give bent rays a nonuniform background.
        for (int z = 8; z < 39; z += 5)
            world.getServer().runCommand("fill 2 -56 " + z + " 30 -56 " + (z + 1) + " minecraft:white_concrete");
    }

    private static void moveCamera(ClientGameTestContext context, TestSingleplayerContext world, Pose pose) {
        world.getServer().runOnServer(server -> {
            var player = server.getPlayerList().getPlayers().getFirst();
            player.teleportTo(server.overworld(), pose.position.x, pose.position.y, pose.position.z, Set.of(), pose.yaw, pose.pitch, true);
            player.setDeltaMovement(0, 0, 0);
        });
        context.waitFor(client -> pose.matches(client.player.position(), client.player.getYRot(), client.player.getXRot()), 200);
    }

    private static void setScene(TestSingleplayerContext world, Scene scene) {
        switch (scene) {
            case DRY -> { }
            case SPARSE_GLASS -> world.getServer().runCommand("fill 16 -53 13 16 -51 13 minecraft:glass");
            case LARGE_WATER -> world.getServer().runCommand("fill 2 -55 5 30 -53 38 minecraft:water");
            case SUBMERGED_FOREGROUND -> {
                world.getServer().runCommand("fill 2 -55 5 30 -53 38 minecraft:water");
                // Water can occupy the cell to y=-54, but the slab's opaque top is y=-54.5.
                // That makes the receiver strictly nearer than the water exit, not a ray/triangle tie.
                world.getServer().runCommand("fill 12 -55 9 21 -55 12 minecraft:smooth_stone_slab[type=bottom,waterlogged=true]");
            }
        }
    }

    private static void warmUp(ClientGameTestContext context, int width, int height) {
        context.waitFor(client -> {
            var status = RenderStatus.current();
            if (status.mode() == RenderStatus.Mode.FALLBACK) throw new AssertionError("RT warmup failed: " + status);
            var target = client.gameRenderer.mainRenderTarget();
            return status.mode() == RenderStatus.Mode.ACTIVE && target.width == width && target.height == height;
        }, 1200);
        long first = TerrainRenderer.tracedFrames();
        context.waitFor(client -> {
            var status = RenderStatus.current();
            if (status.mode() == RenderStatus.Mode.FALLBACK) throw new AssertionError("RT warmup failed: " + status);
            return status.mode() == RenderStatus.Mode.ACTIVE && TerrainRenderer.tracedFrames() - first >= WARM_FRAMES;
        }, 1200);
    }

    private static FrameProbe.Result measure(ClientGameTestContext context) {
        context.runOnClient(client -> FrameProbe.start(true));
        try {
            long started = System.nanoTime(), first = TerrainRenderer.tracedFrames();
            RealtimeWindow.run(WINDOW_TIMEOUT, () -> System.nanoTime() - started >= SAMPLE_TIME.toNanos()
                    && TerrainRenderer.tracedFrames() - first > SAMPLE_FRAMES);
            var result = context.computeOnClient(client -> FrameProbe.stop());
            if (result.frames() < SAMPLE_FRAMES || result.tracedFrames() < SAMPLE_FRAMES
                    || result.unexpectedFrames() != 0 || result.loadedMin() != result.loadedMax()
                    || result.sectionsMin() != result.sectionsMax())
                throw new AssertionError("Invalid steady-state dielectric sample: " + result.summary());
            return result;
        } finally {
            context.runOnClient(client -> FrameProbe.stopIfRunning());
        }
    }

    private record Pose(Vec3 position, float yaw, float pitch) {
        boolean matches(Vec3 other, float otherYaw, float otherPitch) {
            return position.distanceToSqr(other) < 1e-8 && yaw == otherYaw && pitch == otherPitch;
        }
    }

    private record Coverage(Pose pose, int width, int height, int covered) {
        double fraction() { return (double) covered / ((long) width * height); }
    }

    private static final class SubmergedProbe {
        private static final int SIDE = 64;
        private boolean pending;
        private OpaqueFrame before;
        private float[] signal;
        private int gridWidth, gridHeight;
        private String result;

        void verify(ClientGameTestContext context) {
            context.runOnClient(client -> pending = true);
            context.waitFor(client -> result != null, 200);
            String stats = context.computeOnClient(client -> result);
            MCVulkanRTClient.LOG.info("DIELECTRIC_SUBMERGED_FRAMEBUFFER_PASS: {}", stats);
        }

        void before() {
            if (!pending || before != null || RenderStatus.current().mode() != RenderStatus.Mode.ACTIVE) return;
            var plane = LiquidMedia.dielectricRadiance();
            if (plane == null) return;
            if (!LiquidMedia.submerged()) throw new AssertionError("Submerged fixture camera is not in water");
            gridWidth = plane.getWidth(0);
            gridHeight = plane.getHeight(0);
            signal = readTexture(plane.texture(), 0, 0, gridWidth, gridHeight, GL11.GL_RGBA, 4);
            before = capture();
        }

        void after() {
            if (!pending || before == null) return;
            pending = false;
            var after = capture();
            if (before.width != after.width || before.height != after.height)
                throw new AssertionError("Render target resized during the submerged comparison");
            int negative = 0, informative = 0, matched = 0, untouchedDepthAlpha = 0;
            for (int y = 0; y < SIDE; y++) for (int x = 0; x < SIDE; x++) {
                int index = y * SIDE + x, rgba = index * 4;
                int gx = (int) (((before.width - SIDE) / 2 + x + .5) * gridWidth / before.width);
                int gy = (int) ((1 - ((before.height - SIDE) / 2 + y + .5) / before.height) * gridHeight);
                int source = (gy * gridWidth + gx) * 4;
                if (!(signal[source + 3] < 0) || !(before.depth[index] > 0)) continue;
                negative++;
                if (before.depth[index] == after.depth[index] && before.color[rgba + 3] == after.color[rgba + 3]) untouchedDepthAlpha++;
                boolean appreciable = false, correct = true;
                for (int c = 0; c < 3; c++) {
                    float original = before.color[rgba + c];
                    double expected = original * Math.pow(signal[source + c], 1.0 / 2.2);
                    appreciable |= original - expected > 5.0 / 255;
                    correct &= Math.abs(after.color[rgba + c] - expected) <= 1.5 / 255;
                }
                if (appreciable) {
                    informative++;
                    if (correct) matched++;
                }
            }
            String stats = "crop=" + SIDE + "x" + SIDE + ", negative=" + negative + ", informative=" + informative
                    + ", matched=" + matched + ", unchangedDepthAlpha=" + untouchedDepthAlpha;
            before = null;
            signal = null;
            if (negative < SIDE * SIDE / 2 || informative < SIDE * SIDE / 4
                    || matched * 10 < informative * 9 || untouchedDepthAlpha != negative)
                throw new AssertionError("Submerged opaque framebuffer does not match once-applied Beer transmittance: " + stats);
            result = stats;
        }

        private static OpaqueFrame capture() {
            var target = Minecraft.getInstance().gameRenderer.mainRenderTarget();
            int x = (target.width - SIDE) / 2, y = (target.height - SIDE) / 2;
            if (x < 0 || y < 0) throw new AssertionError("Opaque target is smaller than the submerged crop");
            return new OpaqueFrame(target.width, target.height,
                    readTexture(target.getColorTexture(), x, y, SIDE, SIDE, GL11.GL_RGBA, 4),
                    readTexture(target.getDepthTexture(), x, y, SIDE, SIDE, GL11.GL_DEPTH_COMPONENT, 1));
        }

        private static float[] readTexture(GpuTexture source, int x, int y, int width, int height, int format, int channels) {
            if (!(source instanceof GlTexture texture)) throw new AssertionError("Submerged framebuffer check requires OpenGL");
            float[] result = new float[Math.multiplyExact(Math.multiplyExact(width, height), channels)];
            var pixels = MemoryUtil.memAllocFloat(result.length);
            int buffer = GL11.glGetInteger(GL21.GL_PIXEL_PACK_BUFFER_BINDING);
            try (var pack = new LiquidMediaChecks.ReadbackPack()) {
                GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, 0);
                GL45.glGetTextureSubImage(texture.glId(), 0, x, y, 0, width, height, 1, format, GL11.GL_FLOAT, pixels);
                int error = GL11.glGetError();
                if (error != GL11.GL_NO_ERROR) throw new AssertionError("Submerged texture readback failed: 0x" + Integer.toHexString(error));
                pixels.get(result);
                return result;
            } finally {
                GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, buffer);
                MemoryUtil.memFree(pixels);
            }
        }

        private record OpaqueFrame(int width, int height, float[] color, float[] depth) {}
    }

    private static final class CoverageProbe {
        // Accessed on the client thread when both game threads are running.
        private boolean pending;
        private Coverage sample;

        Coverage read(ClientGameTestContext context, Scene scene, boolean enabled, int width, int height) {
            context.runOnClient(client -> { sample = null; pending = true; });
            context.waitFor(client -> sample != null, 200);
            var coverage = context.computeOnClient(client -> {
                var expectedEye = CAMERA.position.add(0, client.player.getEyeHeight(), 0);
                if (!sample.pose.matches(expectedEye, CAMERA.yaw, CAMERA.pitch))
                    throw new AssertionError("Unexpected rendered camera pose: " + sample.pose);
                return sample;
            });
            if (coverage.width != width || coverage.height != height)
                throw new AssertionError("Unexpected render extent: " + coverage.width + "x" + coverage.height);
            double min = enabled ? scene.minCoverage : 0, max = enabled ? scene.maxCoverage : 0;
            if (coverage.fraction() < min || coverage.fraction() > max)
                throw new AssertionError("Resolved dielectric coverage outside [" + min + ", " + max + "]: scene="
                        + scene.id + ", exact=" + enabled + ", fraction=" + coverage.fraction() + ", extent=" + width + "x" + height);
            return coverage;
        }

        void afterWorldMainPass() {
            if (!pending) return;
            if (RenderStatus.current().mode() != RenderStatus.Mode.ACTIVE) return;
            pending = false;
            var renderer = Minecraft.getInstance().gameRenderer;
            var state = renderer.gameRenderState().levelRenderState.cameraRenderState;
            var pose = new Pose(state.pos, state.yRot, state.xRot);
            var coverage = LiquidMedia.dielectricCoverage();
            if (coverage == null) {
                var target = renderer.mainRenderTarget();
                sample = new Coverage(pose, target.width, target.height, 0);
                return;
            }
            if (!(coverage.texture() instanceof GlTexture texture))
                throw new AssertionError("Dielectric performance coverage requires the OpenGL client");
            int width = texture.getWidth(0), height = texture.getHeight(0), size = Math.multiplyExact(width, height);
            int buffer = GL11.glGetInteger(GL21.GL_PIXEL_PACK_BUFFER_BINDING);
            var pixels = MemoryUtil.memAlloc(size);
            try (var pack = new LiquidMediaChecks.ReadbackPack()) {
                GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, 0);
                GL45.glGetTextureSubImage(texture.glId(), 0, 0, 0, 0, width, height, 1, GL11.GL_RED, GL11.GL_UNSIGNED_BYTE, pixels);
                int error = GL11.glGetError();
                if (error != GL11.GL_NO_ERROR) throw new AssertionError("Dielectric coverage readback failed: 0x" + Integer.toHexString(error));
                int covered = 0;
                for (int i = 0; i < size; i++) if (pixels.get(i) != 0) covered++;
                sample = new Coverage(pose, width, height, covered);
            } finally {
                GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, buffer);
                MemoryUtil.memFree(pixels);
            }
        }
    }
}
