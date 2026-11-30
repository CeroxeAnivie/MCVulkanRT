package top.ceroxe.mcvulkanrt;

import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.opengl.GlTexture;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.textures.GpuTextureView;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import javax.imageio.ImageIO;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.CameraType;
import net.minecraft.client.gui.screens.worldselection.WorldCreationUiState;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector4f;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL21;
import org.lwjgl.opengl.GL45;
import org.lwjgl.system.MemoryUtil;
import top.ceroxe.mcvulkanrt.bridge.ShadowPresenter;
import top.ceroxe.mcvulkanrt.bridge.TerrainBridge;
import top.ceroxe.mcvulkanrt.renderer.TerrainRenderer;
import top.ceroxe.rt.renderer.api.NativeLightingPlan;

/** Checks that transmitted light reaches the final opaque receiver pixels. */
final class OpticalCausticGameTest {
    private static final int WAIT_TICKS = 2400;
    private static final int SETTLED_FRAMES = 4;
    private static final float MIN_RADIANCE = .015f;
    private static final int MIN_TEST_PIXELS = 64;

    private OpticalCausticGameTest() {}

    static void run(ClientGameTestContext context, boolean local) {
        if (ShadowPresenter.LIGHTING_ENCODING != NativeLightingPlan.Encoding.HDR_FLOAT16
                || Boolean.getBoolean("mcvulkanrt.disabled") || Boolean.getBoolean("mcvulkanrt.debugSpecularPlane")) {
            throw new AssertionError("Optical caustic test requires active HDR terrain lighting without the specular debug view");
        }
        try (var world = context.worldBuilder().adjustSettings(creator -> {
            var flat = creator.getSettings().worldgenLoadContext().lookupOrThrow(Registries.WORLD_PRESET)
                    .getOrThrow(WorldPresets.FLAT);
            creator.setWorldType(new WorldCreationUiState.WorldTypeEntry(flat));
            creator.setSeed("20261128");
            creator.setGenerateStructures(false);
            creator.setAllowCommands(true);
        }).create()) {
            try {
                context.runOnClient(client -> {
                    client.options.renderDistance().set(5);
                    client.options.setCameraType(CameraType.FIRST_PERSON);
                    client.options.fov().set(70);
                    client.options.fovEffectScale().set(0.0);
                    client.options.bobView().set(false);
                    client.options.vignette().set(false);
                    client.options.improvedTransparency().set(false);
                });
                var fixture = local ? placeTorch(world) : placeSun(world);
                world.getConnection().waitForChunksRender(false, WAIT_TICKS);
                context.waitFor(client -> {
                    assertRtAvailable();
                    return fixture.ready();
                }, WAIT_TICKS);
                context.getInput().pressKey(options -> options.keyToggleGui);
                waitForTraces(context);

                var presenter = context.computeOnClient(client -> PresenterTargets.find());
                var camera = context.computeOnClient(client -> TerrainBridge.cameraFrame());
                var radiance = context.computeOnClient(client -> readIndirect(presenter.indirect));
                var receiverMaterial = context.computeOnClient(client -> readIndirect((GlTexture) readField(
                        top.ceroxe.mcvulkanrt.bridge.TerrainDiffuseReceiver.class, null, "texture")));
                if (local) context.runOnClient(client -> logLocalPath(radiance));
                var lit = context.takeScreenshot(local ? "local-caustic-on" : "optical-caustic-on");
                var dark = zeroIndirectScreenshot(context, presenter);
                context.runOnClient(client -> {
                    if (!camera.sameView(TerrainBridge.cameraFrame()))
                        throw new AssertionError("Camera or framebuffer changed during the optical caustic A/B");
                });
                verify(lit, dark, radiance, receiverMaterial, camera.width, camera.height, local);
                if (local) verifyRemovedTorch(context, world, fixture, presenter);
            } finally {
                world.getServer().runOnServer(server -> server.halt(false));
            }
        }
    }

    private static Fixture placeSun(TestSingleplayerContext world) {
        for (String command : List.of("gamerule minecraft:spawn_mobs false", "gamerule minecraft:advance_time false",
                "gamerule minecraft:advance_weather false", "time set noon", "weather clear", "gamemode spectator @a")) {
            world.getServer().runCommand(command);
        }
        var fixture = new Fixture[1];
        world.getServer().runOnServer(server -> {
            var level = server.overworld();
            var player = server.getPlayerList().getPlayers().getFirst();
            int x = (player.blockPosition().getX() & ~15) + 8, z = (player.blockPosition().getZ() & ~15) + 8;
            int y = level.getHeight(Heightmap.Types.WORLD_SURFACE, x, z) + 8;
            var floor = new BlockPos(x, y, z);
            var roof = floor.above(7);
            var receiver = Blocks.CONCRETE.pick(DyeColor.LIGHT_GRAY).defaultBlockState();
            for (int dz = -9; dz <= 9; dz++) for (int dx = -9; dx <= 9; dx++) {
                level.setBlockAndUpdate(floor.offset(dx, 0, dz), receiver);
                if (Math.abs(dx) <= 1 && Math.abs(dz) <= 1)
                    level.setBlockAndUpdate(roof.offset(dx, 0, dz), Blocks.GLASS.defaultBlockState());
            }
            // The camera looks straight down from below the glass; only sunlight crosses the medium.
            var eye = new Vec3(x + .5, y + 5, z + .5);
            player.teleportTo(level, eye.x, eye.y - player.getEyeHeight(), eye.z, Set.of(), 0, 90, true);
            player.setDeltaMovement(0, 0, 0);
            fixture[0] = new Fixture(roof, eye, null);
        });
        return fixture[0];
    }

    private static Fixture placeTorch(TestSingleplayerContext world) {
        for (String command : List.of("gamerule minecraft:spawn_mobs false", "gamerule minecraft:advance_time false",
                "gamerule minecraft:advance_weather false", "time set 114000", "weather clear", "gamemode spectator @a")) {
            world.getServer().runCommand(command);
        }
        var fixture = new Fixture[1];
        world.getServer().runOnServer(server -> {
            var level = server.overworld();
            var player = server.getPlayerList().getPlayers().getFirst();
            int x = (player.blockPosition().getX() & ~15) + 8, z = (player.blockPosition().getZ() & ~15) + 8;
            int y = level.getHeight(Heightmap.Types.WORLD_SURFACE, x, z) + 4;
            var torch = new BlockPos(x, y + 1, z);
            var glass = torch.south();
            var receiver = Blocks.CONCRETE.pick(DyeColor.LIGHT_GRAY).defaultBlockState();
            for (int dx = -2; dx <= 2; ++dx) {
                for (int dz = 0; dz <= 3; ++dz) level.setBlockAndUpdate(torch.offset(dx, -1, dz), receiver);
                for (int dy = 0; dy <= 2; ++dy) level.setBlockAndUpdate(torch.offset(dx, dy, 3), receiver);
                for (int dy = 0; dy <= 1; ++dy) level.setBlockAndUpdate(glass.offset(dx, dy, 0), Blocks.GLASS.defaultBlockState());
            }
            level.setBlockAndUpdate(torch, Blocks.TORCH.defaultBlockState());
            // Look along the forward light paths, after the glass, at the opaque wall.
            var eye = new Vec3(x + .5, torch.getY() + .65, z + 2.12);
            player.teleportTo(level, eye.x, eye.y - player.getEyeHeight(), eye.z, Set.of(), 0, 0, true);
            player.setDeltaMovement(0, 0, 0);
            fixture[0] = new Fixture(glass, eye, torch);
        });
        return fixture[0];
    }

    private static void verifyRemovedTorch(ClientGameTestContext context, TestSingleplayerContext world,
            Fixture fixture, PresenterTargets presenter) {
        world.getServer().runOnServer(server -> server.overworld().setBlockAndUpdate(fixture.torch, Blocks.AIR.defaultBlockState()));
        world.getConnection().waitForChunksRender(false, WAIT_TICKS);
        context.waitFor(client -> client.level != null && client.level.getBlockState(fixture.torch).isAir(), WAIT_TICKS);
        waitForTraces(context);
        float peak = context.computeOnClient(client -> readIndirect(presenter.indirect).peak());
        if (peak != 0) throw new AssertionError("Removed torch left nonzero optical radiance: " + peak);
        MCVulkanRTClient.LOG.info("MC_LOCAL_CAUSTIC_REMOVAL_PASS: peak={}", peak);
    }

    private record Fixture(BlockPos roof, Vec3 eye, BlockPos torch) {
        boolean ready() {
            var camera = TerrainBridge.cameraFrame();
            var terrain = TerrainBridge.snapshot();
            if (camera == null || eye.distanceToSqr(camera.x(), camera.y(), camera.z()) > .0001
                    || terrain == null || !terrain.complete()) return false;
            float daylight = TerrainBridge.environment().sunIntensity();
            if (torch == null ? daylight < .9f : daylight != 0 || TerrainBridge.moonlight() != null) return false;
            for (var section : terrain.optics().resident()) {
                if (section.x() != (roof.getX() & ~15) || section.y() != (roof.getY() & ~15)
                        || section.z() != (roof.getZ() & ~15)) continue;
                for (var mesh : section.media()) {
                    if (mesh.contains(roof.getX() - section.x() + .5f, roof.getY() - section.y() + .5f,
                            roof.getZ() - section.z() + .5f)) return true;
                }
            }
            return false;
        }
    }

    private static void waitForTraces(ClientGameTestContext context) {
        long before = TerrainRenderer.tracedFrames();
        context.waitFor(client -> {
            assertRtAvailable();
            return RenderStatus.current().mode() == RenderStatus.Mode.ACTIVE
                    && TerrainRenderer.tracedFrames() >= before + SETTLED_FRAMES;
        }, WAIT_TICKS);
    }

    private static void assertRtAvailable() {
        var status = RenderStatus.current();
        if (status.mode() == RenderStatus.Mode.FALLBACK || status.mode() == RenderStatus.Mode.DISABLED)
            throw new AssertionError("Optical caustic test lost RT: " + status);
    }

    private static Path zeroIndirectScreenshot(ClientGameTestContext context, PresenterTargets presenter) {
        var zero = context.computeOnClient(client -> {
            var device = RenderSystem.getDevice();
            var texture = device.createTexture(() -> "Optical caustic test zero input",
                    GpuTexture.USAGE_TEXTURE_BINDING | GpuTexture.USAGE_RENDER_ATTACHMENT
                            | GpuTexture.USAGE_COPY_DST, GpuFormat.RGBA16_FLOAT,
                    presenter.indirect.getWidth(0), presenter.indirect.getHeight(0), 1, 1);
            GpuTextureView view = null;
            try {
                device.createCommandEncoder().clearColorTexture(texture, new Vector4f());
                view = device.createTextureView(texture);
                // Keep the real GPU import running; only substitute the composite's sampler view.
                if (presenter.view() != presenter.originalView) throw new AssertionError("Indirect view changed before control");
                presenter.setView(view);
                return view;
            } catch (RuntimeException | Error failure) {
                if (view != null) view.close();
                texture.close();
                throw failure;
            }
        });
        try {
            waitForTraces(context);
            context.runOnClient(client -> {
                if (presenter.view() != zero || !presenter.valid())
                    throw new AssertionError("Optical composite did not retain the zero-input control");
            });
            return context.takeScreenshot("optical-caustic-zero-indirect");
        } finally {
            context.runOnClient(client -> {
                try {
                    if (presenter.view() == zero) presenter.setView(presenter.originalView);
                } finally {
                    var texture = zero.texture();
                    zero.close();
                    texture.close();
                }
            });
        }
    }

    private record PresenterTargets(ShadowPresenter presenter, GlTexture indirect, GpuTextureView originalView) {
        static PresenterTargets find() {
            Object sink = readField(TerrainBridge.class, null, "sink");
            if (!(sink instanceof TerrainRenderer)) throw new AssertionError("No MC terrain renderer");
            var presenter = (ShadowPresenter) readField(TerrainRenderer.class, sink, "presenter");
            if (!Boolean.TRUE.equals(readField(ShadowPresenter.class, presenter, "indirectValid"))
                    || !(readField(ShadowPresenter.class, presenter, "indirect") instanceof GlTexture texture)) {
                throw new AssertionError("MC did not import the HDR INDIRECT_DIFFUSE/NORMAL_DISTANCE pair");
            }
            return new PresenterTargets(presenter, texture, (GpuTextureView) readField(ShadowPresenter.class, presenter, "indirectView"));
        }

        boolean valid() { return Boolean.TRUE.equals(readField(ShadowPresenter.class, presenter, "indirectValid")); }
        GpuTextureView view() { return (GpuTextureView) readField(ShadowPresenter.class, presenter, "indirectView"); }

        void setView(GpuTextureView view) {
            try {
                var field = ShadowPresenter.class.getDeclaredField("indirectView");
                field.setAccessible(true);
                field.set(presenter, view);
            } catch (ReflectiveOperationException failure) {
                throw new AssertionError("Cannot set the test-only indirect sampler control", failure);
            }
        }
    }

    private static Object readField(Class<?> owner, Object instance, String name) {
        try {
            var field = owner.getDeclaredField(name);
            field.setAccessible(true);
            return field.get(instance);
        } catch (ReflectiveOperationException failure) {
            throw new AssertionError("Cannot inspect " + owner.getSimpleName() + "." + name, failure);
        }
    }

    private static void logLocalPath(Radiance radiance) {
        var renderer = readField(TerrainBridge.class, null, "sink");
        var terrain = readField(TerrainRenderer.class, renderer, "scene");
        var atlas = (top.ceroxe.mcvulkanrt.bridge.AtlasReader) readField(TerrainRenderer.class, renderer, "atlas");
        var retained = readField(terrain.getClass(), terrain, "torchEmitters");
        var emitters = (List<?>) readField(retained.getClass(), retained, "snapshot");
        var driver = readField(TerrainRenderer.class, renderer, "driver");
        var nativeRenderer = readField(driver.getClass(), driver, "renderer");
        var accepted = (List<?>) readField(nativeRenderer.getClass(), nativeRenderer, "appliedOpticalEmitters");
        var camera = TerrainBridge.cameraFrame();
        MCVulkanRTClient.LOG.info("MC_LOCAL_CAUSTIC_TRACE: patches={}, emitters={}, accepted={}, first={}, camera=({},{},{}), peak={}, litBins={}",
                atlas.torchPatches().size(), emitters.size(), accepted.size(), emitters.isEmpty() ? null : emitters.getFirst(),
                camera.x(), camera.y(), camera.z(), radiance.peak(), radiance.litBins());
        if (Boolean.getBoolean("mcvulkanrt.localCausticStages")) {
            var counts = java.util.stream.IntStream.range(0, 9).map(x -> Math.round(radiance.rgba[x * 4] * 65536)).toArray();
            MCVulkanRTClient.LOG.info("MC_LOCAL_CAUSTIC_STAGES: {}", java.util.Arrays.toString(counts));
        }
    }

    private static Radiance readIndirect(GlTexture texture) {
        int width = texture.getWidth(0), height = texture.getHeight(0);
        var values = new float[width * height * 4];
        var pixels = MemoryUtil.memAllocFloat(values.length);
        int packBuffer = GL11.glGetInteger(GL21.GL_PIXEL_PACK_BUFFER_BINDING);
        try (var pack = new ReadbackPack()) {
            GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, 0);
            GL45.glGetTextureSubImage(texture.glId(), 0, 0, 0, 0, width, height, 1, GL11.GL_RGBA, GL11.GL_FLOAT, pixels);
            int error = GL11.glGetError();
            if (error != GL11.GL_NO_ERROR) throw new AssertionError("Indirect GPU readback failed: 0x" + Integer.toHexString(error));
            pixels.get(values);
            return new Radiance(width, height, values);
        } finally {
            GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, packBuffer);
            MemoryUtil.memFree(pixels);
        }
    }

    private static void verify(Path litPath, Path darkPath, Radiance radiance, Radiance receiverMaterial, int width, int height, boolean local) {
        var lit = readScreenshot(litPath);
        var dark = readScreenshot(darkPath);
        if (lit.getWidth() != width || dark.getWidth() != width || lit.getHeight() != height || dark.getHeight() != height)
            throw new AssertionError("Screenshot extent does not match the fixed receiver camera: " + litPath + ", " + darkPath);
        int signalPixels = 0, matched = 0, brighter = 0, controlPixels = 0, unchanged = 0;
        if (receiverMaterial.width != width || receiverMaterial.height != height)
            throw new AssertionError("Diffuse receiver material does not match the display extent");
        // Ignore UI margins; PNG rows and the API's signal rows both start at the top.
        for (int y = height / 8; y < height * 7 / 8; y++) for (int x = width / 8; x < width * 7 / 8; x++) {
            int bin = radiance.offset(x, y, width, height);
            // This attachment is rasterized by OpenGL, whose first row is the bottom of the image.
            int material = (x + (height - 1 - y) * width) * 4;
            int on = lit.getRGB(x, y), off = dark.getRGB(x, y);
            float peak = Math.max(radiance.rgba[bin], Math.max(radiance.rgba[bin + 1], radiance.rgba[bin + 2]));
            boolean additive = true, visible = false, stable = true;
            for (int channel = 0; channel < 3; channel++) {
                int shift = 16 - 8 * channel;
                int a = (on >>> shift) & 255, b = (off >>> shift) & 255;
                double tint = receiverMaterial.rgba[material + channel];
                double expected = encode(decode(b / 255.0) + radiance.rgba[bin + channel] * tint * tint) * 255;
                additive &= Math.abs(a - expected) <= 3;
                visible |= a - b >= (local ? 1 : 3);
                stable &= Math.abs(a - b) <= 1;
            }
            if (local ? peak > 0 : peak >= MIN_RADIANCE) {
                signalPixels++;
                if (additive) matched++;
                if (additive && visible) brighter++;
            } else if (peak == 0) {
                controlPixels++;
                if (stable) unchanged++;
            }
        }
        String stats = "signalPixels=" + signalPixels + ", matched=" + matched + ", brighter=" + brighter
                + ", controlPixels=" + controlPixels + ", unchanged=" + unchanged + ", framebuffer=" + width + "x" + height
                + ", indirect=" + radiance.width + "x" + radiance.height + ", on=" + litPath.toAbsolutePath()
                + ", zero=" + darkPath.toAbsolutePath();
        if (brighter < MIN_TEST_PIXELS || matched < signalPixels * .9 || (!local && brighter < signalPixels * .5)
                || controlPixels < MIN_TEST_PIXELS || unchanged < controlPixels * .95) {
            throw new AssertionError("Final receiver pixels did not show the imported optical diffuse addition: " + stats);
        }
        MCVulkanRTClient.LOG.info(local ? "MC_LOCAL_CAUSTIC_PASS: {}" : "MC_OPTICAL_CAUSTIC_PASS: {}", stats);
    }

    private static BufferedImage readScreenshot(Path path) {
        try {
            var image = ImageIO.read(path.toFile());
            if (image == null) throw new IOException("Not an image");
            return image;
        } catch (IOException failure) {
            throw new AssertionError("Cannot read final framebuffer screenshot " + path, failure);
        }
    }

    private static double decode(double srgb) {
        return srgb <= .04045 ? srgb / 12.92 : Math.pow((srgb + .055) / 1.055, 2.4);
    }

    private static double encode(double linear) {
        return Math.min(1, linear <= .0031308 ? linear * 12.92 : 1.055 * Math.pow(linear, 1 / 2.4) - .055);
    }

    private record Radiance(int width, int height, float[] rgba) {
        int litBins() {
            int count = 0;
            for (int i = 0; i < rgba.length; i += 4)
                if (Math.max(rgba[i], Math.max(rgba[i + 1], rgba[i + 2])) > 0) ++count;
            return count;
        }

        float peak() {
            float peak = 0;
            for (int i = 0; i < rgba.length; i += 4)
                peak = Math.max(peak, Math.max(rgba[i], Math.max(rgba[i + 1], rgba[i + 2])));
            return peak;
        }

        int offset(int x, int y, int targetWidth, int targetHeight) {
            int u = (int) ((x + .5) * width / targetWidth), v = (int) ((y + .5) * height / targetHeight);
            return (v * width + u) * 4;
        }
    }
}
