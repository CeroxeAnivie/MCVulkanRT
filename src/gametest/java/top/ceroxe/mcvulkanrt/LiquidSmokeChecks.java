package top.ceroxe.mcvulkanrt;

import com.mojang.blaze3d.opengl.GlTexture;
import com.mojang.blaze3d.textures.GpuTexture;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import javax.imageio.ImageIO;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.CameraType;
import net.minecraft.client.gui.screens.worldselection.WorldCreationUiState;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraft.client.particle.CampfireSmokeParticle;
import net.minecraft.core.particles.ParticleTypes;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL45;

/** Real world-frame regression for a vanilla after-terrain smoke particle over distant water. */
public final class LiquidSmokeChecks {
    private static final double CAMERA_X = 6.5, CAMERA_Z = 3.5, SMOKE_DISTANCE = 3;
    private static final float PITCH = 16;
    private static final int SIDE = 160, MIN_OVERLAP = 80;
    private static final float DEPTH_EPSILON = .0001f; // Reverse-Z: larger is nearer.

    // Used by the capture hooks and by runOnClient/computeOnClient only.
    private static Capture pending;
    private static Sample completed;

    private LiquidSmokeChecks() {}

    static void run(ClientGameTestContext context) {
        var output = Path.of(System.getProperty("mcvulkanrt.benchmarkOutput", "benchmark"));
        try (var world = context.worldBuilder().adjustSettings(creator -> {
            var flat = creator.getSettings().worldgenLoadContext().lookupOrThrow(Registries.WORLD_PRESET)
                    .getOrThrow(WorldPresets.FLAT);
            creator.setWorldType(new WorldCreationUiState.WorldTypeEntry(flat));
            creator.setSeed("20261117");
            creator.setGenerateStructures(false);
            creator.setAllowCommands(true);
        }).create()) {
            try {
                context.runOnClient(client -> {
                    client.options.setCameraType(CameraType.FIRST_PERSON);
                    client.options.renderDistance().set(Integer.getInteger("mcvulkanrt.benchmarkRenderDistance", 12));
                    client.options.pauseOnLostFocus = false;
                });
                for (String command : new String[]{"gamerule minecraft:spawn_mobs false", "gamerule minecraft:advance_time false",
                        "time set noon", "weather clear", "gamemode spectator @a",
                        "fill 0 -56 0 12 -49 20 minecraft:stone", "fill 1 -55 1 11 -48 19 minecraft:air",
                        "fill 1 -55 1 11 -51 19 minecraft:water", "fill 1 -55 19 11 -50 19 minecraft:white_concrete"}) {
                    world.getServer().runCommand(command);
                }
                runInPool(context, world, -55, output);
            } finally {
                world.getServer().runOnServer(server -> server.halt(false));
            }
        }
    }

    private static void runInPool(ClientGameTestContext context, TestSingleplayerContext world, int poolY, Path output) {
        String mode = System.getProperty("mcvulkanrt.liquidSmokeMode", "both");
        boolean[] paths = switch (mode) {
            case "fancy" -> new boolean[]{false};
            case "fabulous" -> new boolean[]{true};
            case "both" -> new boolean[]{false, true};
            default -> throw new IllegalArgumentException("Expected liquidSmokeMode=fancy, fabulous or both: " + mode);
        };
        boolean previousTransparency = context.computeOnClient(client -> client.options.improvedTransparency().get());
        world.getServer().runOnServer(server -> {
            var player = server.getPlayerList().getPlayers().getFirst();
            player.teleportTo(server.overworld(), CAMERA_X, poolY + 6.5, CAMERA_Z, Set.of(), 0, PITCH, true);
            player.setDeltaMovement(0, 0, 0);
        });
        context.waitTicks(12);
        world.getConnection().waitForChunksRender(false, 1200);
        world.getServer().runCommand("tick freeze");
        try {
            context.waitFor(client -> client.level.tickRateManager().isFrozen(), 100);
            for (boolean fabulous : paths) {
                context.runOnClient(client -> {
                    client.particleEngine.clearParticles();
                    client.options.improvedTransparency().set(fabulous);
                });
                context.waitFor(client -> client.gameRenderer.gameRenderState().useShaderTransparency() == fabulous, 100);
                world.getConnection().waitForChunksRender(false, 1200);
                context.waitTicks(12);
                context.waitFor(client -> {
                    var status = RenderStatus.current();
                    if (status.mode() == RenderStatus.Mode.FALLBACK) throw new AssertionError("RT unavailable: " + status);
                    return status.mode() == RenderStatus.Mode.ACTIVE;
                }, 2400);
                Sample water = capture(context, fabulous, false);
                context.runOnClient(LiquidSmokeChecks::spawnSmoke);
                Sample smoke = capture(context, fabulous, true);
                verify(fabulous ? "fabulous" : "fancy", output, water, smoke);
            }
        } finally {
            context.runOnClient(client -> {
                pending = null;
                completed = null;
                client.particleEngine.clearParticles();
                client.options.improvedTransparency().set(previousTransparency);
            });
            world.getServer().runCommand("tick unfreeze");
        }
    }

    private static void spawnSmoke(Minecraft client) {
        var eye = client.gameRenderer.gameRenderState().levelRenderState.cameraRenderState.pos;
        var particle = client.particleEngine.createParticle(ParticleTypes.CAMPFIRE_SIGNAL_SMOKE,
                eye.x, eye.y - SMOKE_DISTANCE * Math.tan(Math.toRadians(PITCH)), eye.z + SMOKE_DISTANCE, 0, 0, 0);
        if (!(particle instanceof CampfireSmokeParticle smoke)) throw new AssertionError("Vanilla campfire smoke unavailable");
        // Mark its RGB contribution without replacing the vanilla sprite, alpha, or render layer.
        smoke.setColor(1, .08f, .06f);
        client.particleEngine.tick(); // Move the spawn queue into the render group; the frozen world holds this pose.
    }

    private static Sample capture(ClientGameTestContext context, boolean fabulous, boolean smoke) {
        context.runOnClient(client -> {
            completed = null;
            pending = new Capture(fabulous, smoke);
        });
        context.waitFor(client -> completed != null, 100);
        return context.computeOnClient(client -> completed);
    }

    public static void captureDepth() {
        Capture capture = pending;
        if (capture == null || capture.depth != null) return;
        var client = Minecraft.getInstance();
        var particles = client.levelRenderer.particlesTarget();
        var translucent = client.levelRenderer.translucentTarget();
        if ((particles != null) != capture.fabulous || (translucent != null) != capture.fabulous) {
            throw new AssertionError("Expected " + (capture.fabulous ? "separate Fabulous water/particle targets" : "shared Fancy target"));
        }
        var target = capture.fabulous ? (capture.smoke ? particles : translucent) : client.gameRenderer.mainRenderTarget();
        var texture = glTexture(target.getDepthTexture());
        capture.depth = new float[SIDE * SIDE];
        try (var pack = new ReadbackPack()) {
            GL45.glGetTextureSubImage(texture.glId(), 0, origin(texture.getWidth(0)), origin(texture.getHeight(0)), 0,
                    SIDE, SIDE, 1, GL11.GL_DEPTH_COMPONENT, GL11.GL_FLOAT, capture.depth);
        }
    }

    public static void captureColor() {
        Capture capture = pending;
        if (capture == null) return;
        pending = null;
        if (capture.depth == null) throw new AssertionError("World frame did not run the after-terrain particle pass");
        if (RenderStatus.current().mode() != RenderStatus.Mode.ACTIVE) {
            throw new AssertionError("World frame did not use the active renderer: " + RenderStatus.current());
        }
        var texture = glTexture(Minecraft.getInstance().gameRenderer.mainRenderTarget().getColorTexture());
        int[] rgba = new int[SIDE * SIDE];
        try (var pack = new ReadbackPack()) {
            GL45.glGetTextureSubImage(texture.glId(), 0, origin(texture.getWidth(0)), origin(texture.getHeight(0)), 0,
                    SIDE, SIDE, 1, GL11.GL_RGBA, GL12.GL_UNSIGNED_INT_8_8_8_8_REV, rgba);
        }
        int error = GL11.glGetError();
        if (error != GL11.GL_NO_ERROR) throw new AssertionError("Smoke frame readback GL error: 0x" + Integer.toHexString(error));
        completed = new Sample(rgba, capture.depth);
    }

    private static GlTexture glTexture(GpuTexture texture) {
        if (texture instanceof GlTexture gl) return gl;
        throw new AssertionError("Liquid smoke regression requires the OpenGL render targets");
    }

    private static int origin(int extent) {
        if (extent < SIDE) throw new AssertionError("World render target smaller than smoke sample: " + extent);
        return (extent - SIDE) / 2;
    }

    private static void verify(String mode, Path output, Sample water, Sample smoke) {
        int foreground = 0;
        for (int i = 0; i < water.rgba.length; i++) {
            if (water.depth[i] > 0 && smoke.depth[i] > water.depth[i] + DEPTH_EPSILON
                    && chroma(smoke.rgba[i]) - chroma(water.rgba[i]) >= 16) foreground++;
        }
        String stats = "mode=" + mode + ", visibleForegroundPixels=" + foreground;
        try {
            Files.createDirectories(output);
            writeCrop(output, mode, "native-water", water);
            writeCrop(output, mode, "native-smoke", smoke);
            Files.writeString(output.resolve("liquid-smoke-" + mode + ".txt"), stats + "\n");
        } catch (IOException failure) {
            throw new IllegalStateException("Could not save liquid smoke evidence", failure);
        }
        if (foreground < MIN_OVERLAP) throw new AssertionError("Foreground smoke disappeared over water: " + stats);
        MCVulkanRTClient.LOG.info("LIQUID_FOREGROUND_SMOKE_PASS: {}, outputs={}", stats, output);
    }

    private static int chroma(int rgba) {
        return red(rgba) - (green(rgba) + blue(rgba)) / 2;
    }

    private static int red(int rgba) { return rgba & 255; }
    private static int green(int rgba) { return (rgba >>> 8) & 255; }
    private static int blue(int rgba) { return (rgba >>> 16) & 255; }

    private static void writeCrop(Path output, String mode, String name, Sample sample) throws IOException {
        var image = new BufferedImage(SIDE, SIDE, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < SIDE; y++) {
            for (int x = 0; x < SIDE; x++) {
                int rgba = sample.rgba[y * SIDE + x];
                image.setRGB(x, SIDE - y - 1, (red(rgba) << 16) | (green(rgba) << 8) | blue(rgba));
            }
        }
        ImageIO.write(image, "png", output.resolve("liquid-smoke-" + mode + "-" + name + ".png").toFile());
    }

    private static final class Capture {
        final boolean fabulous, smoke;
        float[] depth;

        Capture(boolean fabulous, boolean smoke) {
            this.fabulous = fabulous;
            this.smoke = smoke;
        }
    }

    private record Sample(int[] rgba, float[] depth) {}
}
