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
import net.minecraft.client.particle.CampfireSmokeParticle;
import net.minecraft.core.particles.ParticleTypes;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL45;
import top.ceroxe.mcvulkanrt.bridge.LiquidMedia;

/** Real world-frame regression for a vanilla after-terrain smoke particle over distant water. */
public final class LiquidSmokeChecks {
    private static final String DISABLE_SURFACE = "mcvulkanrt.disableLiquidSurface";
    private static final String REQUIRE_TRACED = "mcvulkanrt.requireTracedLiquidSmoke";
    private static final double CAMERA_X = 6.5, CAMERA_Z = 3.5, SMOKE_DISTANCE = 3;
    private static final float PITCH = 16;
    private static final int SIDE = 160, MIN_OVERLAP = 80;
    private static final float DEPTH_EPSILON = .0001f; // Reverse-Z: larger is nearer.

    // Used by the capture hooks and by runOnClient/computeOnClient only.
    private static Capture pending;
    private static Sample completed;

    private LiquidSmokeChecks() {}

    static void run(ClientGameTestContext context, TestSingleplayerContext world, int poolY, Path output) {
        String mode = System.getProperty("mcvulkanrt.liquidSmokeMode", "both");
        boolean[] paths = switch (mode) {
            case "fancy" -> new boolean[]{false};
            case "fabulous" -> new boolean[]{true};
            case "both" -> new boolean[]{false, true};
            default -> throw new IllegalArgumentException("Expected liquidSmokeMode=fancy, fabulous or both: " + mode);
        };
        boolean previousTransparency = context.computeOnClient(client -> client.options.improvedTransparency().get());
        String previousSurface = System.getProperty(DISABLE_SURFACE);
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
                Sample nativeWater = capture(context, fabulous, false, false);
                Sample optWater = capture(context, fabulous, false, true);
                context.runOnClient(LiquidSmokeChecks::spawnSmoke);
                Sample nativeSmoke = capture(context, fabulous, true, false);
                Sample optSmoke = capture(context, fabulous, true, true);
                verify(fabulous ? "fabulous" : "fancy", output, nativeWater, optWater, nativeSmoke, optSmoke);
            }
        } finally {
            context.runOnClient(client -> {
                pending = null;
                completed = null;
                client.particleEngine.clearParticles();
                client.options.improvedTransparency().set(previousTransparency);
                if (previousSurface == null) System.clearProperty(DISABLE_SURFACE);
                else System.setProperty(DISABLE_SURFACE, previousSurface);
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

    private static Sample capture(ClientGameTestContext context, boolean fabulous, boolean smoke, boolean optics) {
        context.runOnClient(client -> {
            System.setProperty(DISABLE_SURFACE, Boolean.toString(!optics));
            completed = null;
            pending = new Capture(fabulous, smoke, optics && Boolean.getBoolean(REQUIRE_TRACED), LiquidMedia.compositedFrames());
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
        try (var pack = new LiquidMediaChecks.ReadbackPack()) {
            GL45.glGetTextureSubImage(texture.glId(), 0, origin(texture.getWidth(0)), origin(texture.getHeight(0)), 0,
                    SIDE, SIDE, 1, GL11.GL_DEPTH_COMPONENT, GL11.GL_FLOAT, capture.depth);
            if (capture.requireTraced) {
                var coverage = LiquidMedia.dielectricCoverage();
                if (coverage == null) throw new AssertionError("No same-frame dielectric coverage; the smoke test would only exercise fallback optics");
                var mask = glTexture(coverage.texture());
                capture.coverage = new int[SIDE * SIDE];
                GL45.glGetTextureSubImage(mask.glId(), 0, origin(mask.getWidth(0)), origin(mask.getHeight(0)), 0,
                        SIDE, SIDE, 1, GL11.GL_RED, GL11.GL_UNSIGNED_INT, capture.coverage);
            }
        }
    }

    public static void captureColor() {
        Capture capture = pending;
        if (capture == null) return;
        pending = null;
        if (capture.depth == null) throw new AssertionError("World frame did not run the after-terrain particle pass");
        if (RenderStatus.current().mode() != RenderStatus.Mode.ACTIVE || LiquidMedia.compositedFrames() <= capture.compositesBefore) {
            throw new AssertionError("World frame did not composite liquid media on the active renderer: " + RenderStatus.current());
        }
        var texture = glTexture(Minecraft.getInstance().gameRenderer.mainRenderTarget().getColorTexture());
        int[] rgba = new int[SIDE * SIDE];
        try (var pack = new LiquidMediaChecks.ReadbackPack()) {
            GL45.glGetTextureSubImage(texture.glId(), 0, origin(texture.getWidth(0)), origin(texture.getHeight(0)), 0,
                    SIDE, SIDE, 1, GL11.GL_RGBA, GL12.GL_UNSIGNED_INT_8_8_8_8_REV, rgba);
        }
        int error = GL11.glGetError();
        if (error != GL11.GL_NO_ERROR) throw new AssertionError("Smoke frame readback GL error: 0x" + Integer.toHexString(error));
        completed = new Sample(rgba, capture.depth, capture.coverage);
    }

    private static GlTexture glTexture(GpuTexture texture) {
        if (texture instanceof GlTexture gl) return gl;
        throw new AssertionError("Liquid smoke regression requires the OpenGL render targets");
    }

    private static int origin(int extent) {
        if (extent < SIDE) throw new AssertionError("World render target smaller than smoke sample: " + extent);
        return (extent - SIDE) / 2;
    }

    private static void verify(String mode, Path output, Sample water, Sample opticalWater, Sample smoke, Sample opticalSmoke) {
        int nativeForeground = 0, affectedOverlap = 0, nearerWithOptics = 0, retained = 0;
        int tracedOverlap = 0, tracedNearer = 0, tracedRetained = 0;
        double depthGap = 0;
        for (int i = 0; i < water.rgba.length; i++) {
            int nativeSignal = chroma(smoke.rgba[i]) - chroma(water.rgba[i]);
            if (!(water.depth[i] > 0 && smoke.depth[i] > water.depth[i] + DEPTH_EPSILON) || nativeSignal < 16) continue;
            nativeForeground++;
            if (opticalWater.coverage != null && opticalWater.coverage[i] != 0 && opticalSmoke.coverage[i] != 0) {
                tracedOverlap++;
                if (opticalSmoke.depth[i] > opticalWater.depth[i] + DEPTH_EPSILON) {
                    tracedNearer++;
                    if (chroma(opticalSmoke.rgba[i]) - chroma(opticalWater.rgba[i]) >= Math.max(8, nativeSignal / 3)) tracedRetained++;
                }
            }
            if (distance(water.rgba[i], opticalWater.rgba[i]) < 12) continue;
            affectedOverlap++;
            depthGap += smoke.depth[i] - water.depth[i];
            if (!(opticalSmoke.depth[i] > opticalWater.depth[i] + DEPTH_EPSILON)) continue;
            nearerWithOptics++;
            int opticalSignal = chroma(opticalSmoke.rgba[i]) - chroma(opticalWater.rgba[i]);
            if (opticalSignal >= Math.max(8, nativeSignal / 3)) retained++;
        }
        String stats = "mode=" + mode + ", nativeForeground=" + nativeForeground + ", waterOpticsOverlap=" + affectedOverlap
                + ", foregroundDepthWithOptics=" + nearerWithOptics + ", retained=" + retained
                + ", tracedOverlap=" + tracedOverlap + ", tracedNearer=" + tracedNearer + ", tracedRetained=" + tracedRetained
                + ", meanReverseDepthGap=" + depthGap / Math.max(1, affectedOverlap);
        try {
            Files.createDirectories(output);
            writeCrop(output, mode, "native-water", water);
            writeCrop(output, mode, "optical-water", opticalWater);
            writeCrop(output, mode, "native-smoke", smoke);
            writeCrop(output, mode, "optical-smoke", opticalSmoke);
            Files.writeString(output.resolve("liquid-smoke-" + mode + ".txt"), stats + "\n");
        } catch (IOException failure) {
            throw new IllegalStateException("Could not save liquid smoke evidence", failure);
        }
        if (nativeForeground < MIN_OVERLAP || affectedOverlap < MIN_OVERLAP) {
            throw new AssertionError("Smoke/water fixture did not overlap active surface optics: " + stats);
        }
        if (nearerWithOptics * 10 < affectedOverlap * 9 || retained * 4 < affectedOverlap * 3) {
            throw new AssertionError("The distant water erased foreground smoke: " + stats);
        }
        if (opticalWater.coverage != null && (tracedOverlap < MIN_OVERLAP
                || tracedNearer * 10 < tracedOverlap * 9 || tracedRetained * 4 < tracedOverlap * 3)) {
            throw new AssertionError("Traced water did not cover the smoke fixture or erased foreground smoke: " + stats);
        }
        MCVulkanRTClient.LOG.info("LIQUID_FOREGROUND_SMOKE_PASS: {}, outputs={}", stats, output);
    }

    private static int chroma(int rgba) {
        return red(rgba) - (green(rgba) + blue(rgba)) / 2;
    }

    private static int distance(int a, int b) {
        return Math.abs(red(a) - red(b)) + Math.abs(green(a) - green(b)) + Math.abs(blue(a) - blue(b));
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
        final boolean fabulous, smoke, requireTraced;
        final long compositesBefore;
        float[] depth;
        int[] coverage;

        Capture(boolean fabulous, boolean smoke, boolean requireTraced, long compositesBefore) {
            this.fabulous = fabulous;
            this.smoke = smoke;
            this.requireTraced = requireTraced;
            this.compositesBefore = compositesBefore;
        }
    }

    private record Sample(int[] rgba, float[] depth, int[] coverage) {}
}
