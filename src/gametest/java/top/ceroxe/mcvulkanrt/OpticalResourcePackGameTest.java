package top.ceroxe.mcvulkanrt;

import com.google.gson.Gson;
import com.mojang.blaze3d.opengl.GlTexture;
import com.mojang.blaze3d.textures.GpuTexture;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.minecraft.SharedConstants;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.client.gui.screens.worldselection.WorldCreationUiState;
import net.minecraft.client.renderer.chunk.SectionMesh;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.packs.PackType;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import org.joml.Matrix4d;
import org.joml.Vector4d;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL21;
import org.lwjgl.opengl.GL45;
import org.lwjgl.system.MemoryUtil;
import top.ceroxe.mcvulkanrt.bridge.CameraFrame;
import top.ceroxe.mcvulkanrt.bridge.LiquidMedia;
import top.ceroxe.mcvulkanrt.bridge.OpticalFallbackMesh;
import top.ceroxe.mcvulkanrt.bridge.OpticalMediumMesh;
import top.ceroxe.mcvulkanrt.bridge.OptionalLightingSignals;
import top.ceroxe.mcvulkanrt.bridge.TerrainBridge;
import top.ceroxe.mcvulkanrt.bridge.TerrainFrame;
import top.ceroxe.mcvulkanrt.renderer.TerrainRenderer;
import top.ceroxe.rt.renderer.api.Medium;
import top.ceroxe.rt.renderer.api.Rgb;

/** Exercises resource reload, published volumes and the actual client color/depth path. */
final class OpticalResourcePackGameTest {
    private static final int WAIT_TICKS = 2400;
    private static final int SETTLED_DELIVERIES = 8;
    private static final int RECEIVER_BEHIND_CUBE = 4, OCCLUDER_AHEAD_OF_CUBE = 2;
    private static final double CAMERA_DISTANCE = 4;
    private static final int CROP_SIDE = 5, CROP_PIXELS = CROP_SIDE * CROP_SIDE;
    private static final int MIN_CHROMATIC_PIXELS = 4 * CROP_PIXELS / 5;
    private static final float RGB_ROUNDING = 2f / 255, MIN_CHANNEL_CONTRAST = 10f / 255;
    private static final double DEPTH_PLANE_TOLERANCE = 1.0 / 32;
    private static final Gson JSON = new Gson();
    private static final String GLASS_PROFILE = "glass", CUSTOM_PROFILE = "block:minecraft:polished_diorite";
    private static final Medium DEFAULT_GLASS = new Medium(new Rgb(.012f, .012f, .012f), 1.52f);
    private static final Medium PACK_GLASS = new Medium(new Rgb(.08f, .25f, .51f), 1.67f);
    private static final Medium PACK_CUBE = new Medium(new Rgb(.43f, .17f, .03f), 1.41f);

    private OpticalResourcePackGameTest() {}

    static void run(ClientGameTestContext context) {
        if (OptionalLightingSignals.DIELECTRIC_RADIANCE == null || Boolean.getBoolean("mcvulkanrt.disableLiquidMedia")
                || Boolean.getBoolean("mcvulkanrt.disableLiquidSurface") || Boolean.getBoolean("mcvulkanrt.liquidShowNormals"))
            throw new AssertionError("Optical resource-pack framebuffer test requires normal rendering with dielectric radiance");
        var oldView = context.computeOnClient(client -> ViewOptions.capture(client.options));
        try (var pack = createPack(context.computeOnClient(client -> client.getResourcePackDirectory()));
             var world = context.worldBuilder().adjustSettings(creator -> {
                 var flat = creator.getSettings().worldgenLoadContext().lookupOrThrow(Registries.WORLD_PRESET)
                         .getOrThrow(WorldPresets.FLAT);
                 creator.setWorldType(new WorldCreationUiState.WorldTypeEntry(flat));
                 creator.setSeed("20261128");
                 creator.setGenerateStructures(false);
                 creator.setAllowCommands(true);
             }).create()) {
            try {
                context.runOnClient(client -> new ViewOptions(CameraType.FIRST_PERSON, 70, 0, false, false).apply(client.options));
                Fixture fixture = placeFixtures(world);
                context.getInput().pressKey(options -> options.keyToggleGui);
                var probe = new FramebufferProbe(fixture);
                LevelRenderEvents.AFTER_SOLID_FEATURES.register(ignored -> probe.afterSolid());
                LevelRenderEvents.END_MAIN.register(ignored -> probe.afterWorldMain());
                var baseline = awaitMesh(context, world, fixture, "default", DEFAULT_GLASS, null, null);
                var defaultImage = probe.read(context, "default");
                context.takeScreenshot("through-clear-glass-default");
                var disabledDefault = readWithoutRt(context, probe, "disabled-default");
                selectAndReload(context, pack.id(), true);
                var enabled = awaitMesh(context, world, fixture, "enabled", PACK_GLASS, PACK_CUBE, baseline);
                var enabledImage = probe.read(context, "enabled");
                context.takeScreenshot("through-dyed-glass-scaled-radiance");
                context.runOnClient(client -> probe.pinFallbackSection(client));
                var disabledPack = readWithoutRt(context, probe, "disabled-pack-still-enabled");
                verifyFallback(disabledDefault, disabledPack);
                var resumedImage = probe.read(context, "resumed-without-recompile");
                context.runOnClient(client -> probe.fallbackSection = null);
                selectAndReload(context, pack.id(), false);
                var restored = awaitMesh(context, world, fixture, "removed", DEFAULT_GLASS, null, enabled);
                var restoredImage = probe.read(context, "removed");
                verifyFramebuffer(defaultImage, enabledImage, restoredImage);
                verifyFramebuffer(defaultImage, resumedImage, restoredImage);
                MCVulkanRTClient.LOG.info("OPTICAL_RESOURCE_PACK_FALLBACK: default={}; pack={}; resumed={}",
                        disabledDefault.describe(), disabledPack.describe(), resumedImage.describe());
                MCVulkanRTClient.LOG.info("OPTICAL_RESOURCE_PACK_FRAMEBUFFER: default={}; enabled={}; removed={}",
                        defaultImage.describe(), enabledImage.describe(), restoredImage.describe());
                MCVulkanRTClient.LOG.info("OPTICAL_RESOURCE_PACK_PASS: default={}, enabled={}, restored={}",
                        baseline.describe(), enabled.describe(), restored.describe());
            } finally {
                try {
                    if (context.computeOnClient(client -> client.getResourcePackRepository().getSelectedIds().contains(pack.id())))
                        selectAndReload(context, pack.id(), false);
                } finally {
                    try {
                        context.runOnClient(client -> {
                            oldView.apply(client.options);
                            // Server shutdown refreshes the chat filter; leave no glyphs for it to bake.
                            client.gui.hud.getChat().clearMessages(false);
                        });
                    } finally {
                        // Fabric closes the connection after the parked integrated server has stopped.
                        world.getServer().runOnServer(server -> server.halt(false));
                    }
                }
            }
        } catch (IOException failure) {
            throw new UncheckedIOException("Could not create or remove optical test resource pack", failure);
        }
    }

    private static Framebuffer readWithoutRt(ClientGameTestContext context, FramebufferProbe probe, String name) {
        String previous = System.getProperty("mcvulkanrt.disabled");
        context.runOnClient(client -> System.setProperty("mcvulkanrt.disabled", "true"));
        try {
            return probe.read(context, name, true);
        } finally {
            context.runOnClient(client -> {
                if (previous == null) System.clearProperty("mcvulkanrt.disabled");
                else System.setProperty("mcvulkanrt.disabled", previous);
            });
        }
    }

    private static void verifyFallback(Framebuffer baseline, Framebuffer failed) {
        String frames = "\n  disabled without pack: " + baseline.describe() + "\n  disabled with pack: " + failed.describe();
        for (int index = 0; index < baseline.regions().size(); ++index) {
            var original = baseline.regions().get(index);
            var fallback = failed.regions().get(index);
            require(original.after.atDepth(original.crop.surface) && fallback.after.atDepth(fallback.crop.surface),
                    "disabled: old model did not restore opaque depth at " + fallback.crop.name, frames);
            require(fallback.covered == 0 && original.after.sameRgb(fallback.after),
                    "disabled: old textured color did not return at " + fallback.crop.name, frames);
        }
    }

    private static Fixture placeFixtures(TestSingleplayerContext world) {
        for (String command : List.of("gamerule minecraft:spawn_mobs false", "gamerule minecraft:advance_time false",
                "gamerule minecraft:advance_weather false", "time set noon", "weather clear", "gamemode spectator @a")) {
            world.getServer().runCommand(command);
        }
        var result = new Fixture[1];
        world.getServer().runOnServer(server -> {
            var level = server.overworld();
            var player = server.getPlayerList().getPlayers().getFirst();
            int x = (player.blockPosition().getX() & ~15) + 6;
            int z = (player.blockPosition().getZ() & ~15) + 9;
            int y = level.getHeight(Heightmap.Types.WORLD_SURFACE, x, z) + 2;
            var glass = new BlockPos(x, y, z);
            var custom = glass.offset(2, 0, 0);
            level.setBlockAndUpdate(glass, Blocks.GLASS.defaultBlockState());
            level.setBlockAndUpdate(custom, Blocks.POLISHED_DIORITE.defaultBlockState());
            // At twice the distance, the two sampled rays land on opposite sides of the X seam.
            var receiver = custom.offset(0, 0, RECEIVER_BEHIND_CUBE);
            for (int dy = 1; dy <= 2; dy++) {
                level.setBlockAndUpdate(receiver.offset(-1, dy, 0), Blocks.CONCRETE.pick(DyeColor.RED).defaultBlockState());
                level.setBlockAndUpdate(receiver.above(dy), Blocks.CONCRETE.pick(DyeColor.BLUE).defaultBlockState());
            }
            level.setBlockAndUpdate(custom.offset(0, -1, -OCCLUDER_AHEAD_OF_CUBE), Blocks.IRON_BLOCK.defaultBlockState());
            player.teleportTo(level, custom.getX() + 1, y - .5 - player.getEyeHeight(), z - CAMERA_DISTANCE,
                    Set.of(), 0, 0, true);
            player.setDeltaMovement(0, 0, 0);
            result[0] = new Fixture(glass, custom);
        });
        return result[0];
    }

    private static void selectAndReload(ClientGameTestContext context, String id, boolean enabled) {
        var reload = context.computeOnClient(client -> {
            var repository = client.getResourcePackRepository();
            repository.reload();
            boolean changed = enabled ? repository.addPack(id) : repository.removePack(id);
            if (!changed) throw new AssertionError("Could not " + (enabled ? "enable " : "disable ") + id);
            return client.reloadResourcePacks();
        });
        context.waitFor(client -> reload.isDone(), WAIT_TICKS);
        reload.join();
        context.runOnClient(client -> {
            if (client.getResourcePackRepository().getSelectedIds().contains(id) != enabled)
                throw new AssertionError("Unexpected pack selection after reload: " + id + ", expected enabled=" + enabled);
        });
    }

    private static Published awaitMesh(ClientGameTestContext context, TestSingleplayerContext world, Fixture fixture,
            String phase, Medium glass, Medium custom, Published previous) {
        final Published[] observed = new Published[1];
        try {
            world.getConnection().waitForChunksRender(false, WAIT_TICKS);
            context.waitFor(client -> {
                if (client.level == null || !client.level.getBlockState(fixture.glass).is(Blocks.GLASS)
                        || !client.level.getBlockState(fixture.custom).is(Blocks.POLISHED_DIORITE)) return false;
                var frame = TerrainBridge.snapshot();
                if (frame == null || !frame.complete()) return false;
                var published = new Published(frame.sequence(), meshAt(frame, fixture.glass), meshAt(frame, fixture.custom));
                observed[0] = published;
                return matches(published.glass, GLASS_PROFILE, glass)
                        && (custom == null ? published.custom == null : matches(published.custom, CUSTOM_PROFILE, custom))
                        && (previous == null || (published.sequence > previous.sequence && published.glass != previous.glass));
            }, WAIT_TICKS);
        } catch (RuntimeException | AssertionError failure) {
            throw new AssertionError("Optical pack " + phase + ": expected glass=" + glass + ", custom=" + custom
                    + "; last published=" + (observed[0] == null ? "none" : observed[0].describe()), failure);
        }
        return observed[0];
    }

    private static boolean matches(OpticalMediumMesh mesh, String profile, Medium medium) {
        return mesh != null && mesh.triangleCount() > 0 && mesh.profileId().equals(profile) && mesh.medium().equals(medium);
    }

    private static OpticalMediumMesh meshAt(TerrainFrame frame, BlockPos position) {
        int x = position.getX() & ~15, y = position.getY() & ~15, z = position.getZ() & ~15;
        for (var section : frame.optics().resident()) {
            if (section.x() != x || section.y() != y || section.z() != z) continue;
            for (var mesh : section.media()) {
                if (mesh.contains(position.getX() - x + .5f, position.getY() - y + .5f, position.getZ() - z + .5f))
                    return mesh;
            }
        }
        return null;
    }

    private static void verifyFramebuffer(Framebuffer baseline, Framebuffer enabled, Framebuffer restored) {
        String frames = "\n  default: " + baseline.describe() + "\n  enabled: " + enabled.describe()
                + "\n  removed: " + restored.describe();
        for (var opaque : List.of(baseline, restored)) {
            for (var region : opaque.regions()) {
                require(region.before.atDepth(region.crop.surface) && region.after.atDepth(region.crop.surface),
                        opaque.phase + ": incorrect opaque depth at " + region.crop.name, frames);
                require(region.covered == 0 && region.before.sameRgb(region.after),
                        opaque.phase + ": dielectric composited over opaque " + region.crop.name, frames);
            }
        }
        for (int i = 0; i < 2; i++) {
            var region = enabled.regions().get(i);
            require(region.before.atDepth(region.crop.receiver),
                    "enabled: the opaque pass still hides the receiver at " + region.crop.name, frames);
            require(region.covered == CROP_PIXELS && region.after.atDepth(region.crop.surface),
                    "enabled: dielectric color/first-interface depth not resolved across the full native-resolution crop at " + region.crop.name, frames);
            require(baseline.regions().get(i).after.sameRgb(restored.regions().get(i).after),
                    "removed: displayed polished diorite RGB differs from default at " + region.crop.name, frames);
        }
        require(enabled.red.after.chromaticPixels(true) >= MIN_CHROMATIC_PIXELS
                        && enabled.blue.after.chromaticPixels(false) >= MIN_CHROMATIC_PIXELS,
                "enabled: the red/blue receiver pattern is not visible through the custom volume", frames);
        require(baseline.red.after.chromaticPixels(true) < MIN_CHROMATIC_PIXELS
                        && baseline.blue.after.chromaticPixels(false) < MIN_CHROMATIC_PIXELS
                        && restored.red.after.chromaticPixels(true) < MIN_CHROMATIC_PIXELS
                        && restored.blue.after.chromaticPixels(false) < MIN_CHROMATIC_PIXELS,
                "default/removed: the receiver pattern leaks through polished diorite", frames);
        var foreground = enabled.foreground;
        require(foreground.before.atDepth(foreground.crop.surface) && foreground.after.atDepth(foreground.crop.surface)
                        && foreground.covered == 0 && foreground.before.sameRgb(foreground.after),
                "enabled: volume altered the nearer opaque occluder", frames);
    }

    private static void require(boolean condition, String message, String frames) {
        if (!condition) throw new AssertionError("Optical pack framebuffer: " + message + frames);
    }

    private static final class FramebufferProbe {
        // Arm and read on the client thread. The two callbacks capture the same world-main pass.
        private final Fixture fixture;
        private String phase;
        private long earliestDelivery;
        private OpaquePass before;
        private Framebuffer sample;
        private boolean disabled;
        private SectionMesh fallbackSection;

        private SectionMesh fixtureSection(Minecraft client) {
            var area = client.levelRenderer.viewArea();
            var section = area == null ? null : area.getRenderSectionAt(fixture.custom);
            return section == null ? null : section.getSectionMesh();
        }

        void pinFallbackSection(Minecraft client) {
            var mesh = fixtureSection(client);
            if (!(mesh instanceof OpticalFallbackMesh.Owner owner) || owner.mcvulkanrt$opticalFallback().isEmpty())
                throw new AssertionError("Compiled optical fixture lost its original raster model");
            fallbackSection = mesh;
        }

        FramebufferProbe(Fixture fixture) { this.fixture = fixture; }

        Framebuffer read(ClientGameTestContext context, String name) {
            return read(context, name, false);
        }

        Framebuffer read(ClientGameTestContext context, String name, boolean disabled) {
            context.runOnClient(client -> {
                this.disabled = disabled;
                sample = null;
                before = null;
                earliestDelivery = TerrainRenderer.deliveredFrames() + SETTLED_DELIVERIES;
                phase = name;
            });
            try {
                context.waitFor(client -> {
                    var status = RenderStatus.current();
                    // Re-enabling RT does not update the status published by the last rendered frame.
                    // The capture still requires ACTIVE and a fresh delivery in afterSolid().
                    if (!disabled && (status.mode() == RenderStatus.Mode.FALLBACK
                            || status.mode() == RenderStatus.Mode.DISABLED && Boolean.getBoolean("mcvulkanrt.disabled")))
                        throw new AssertionError("RT unavailable: " + status);
                    return sample != null;
                }, WAIT_TICKS);
                return context.computeOnClient(client -> sample);
            } catch (RuntimeException | AssertionError failure) {
                throw new AssertionError("Optical pack " + name + ": could not capture world framebuffer", failure);
            } finally {
                context.runOnClient(client -> { phase = null; before = null; sample = null; });
            }
        }

        void afterSolid() {
            if (phase == null) return;
            if (disabled) {
                if (RenderStatus.current().mode() != RenderStatus.Mode.DISABLED || TerrainBridge.worldPresented()
                        || LiquidMedia.dielectricRadiance() != null) return;
            } else if (RenderStatus.current().mode() != RenderStatus.Mode.ACTIVE
                    || TerrainRenderer.deliveredFrames() < earliestDelivery) return;
            var camera = TerrainBridge.cameraFrame();
            if (camera == null) return;
            var cube = fixture.custom;
            double x = cube.getX(), y = cube.getY(), z = cube.getZ();
            if (Math.abs(camera.x() - (x + 1)) > .01 || Math.abs(camera.y() - (y - .5)) > .01
                    || Math.abs(camera.z() - (z - CAMERA_DISTANCE)) > .01) return;
            var clip = ClipProjection.of(camera);
            var crops = List.of(clip.crop("red", x + .25, y + .75, z, z, z + RECEIVER_BEHIND_CUBE),
                    clip.crop("blue", x + .75, y + .75, z, z, z + RECEIVER_BEHIND_CUBE),
                    clip.crop("foreground", x + .5, y + .25, z, z - OCCLUDER_AHEAD_OF_CUBE, z - OCCLUDER_AHEAD_OF_CUBE));
            before = new OpaquePass(camera, crops, readPatches(crops));
        }

        void afterWorldMain() {
            var opaque = before;
            before = null;
            if (opaque == null || opaque.camera != TerrainBridge.cameraFrame()) return;
            if (fallbackSection != null && fixtureSection(Minecraft.getInstance()) != fallbackSection)
                throw new AssertionError("Optical fallback replaced the compiled section in phase " + phase);
            var after = readPatches(opaque.crops);
            var coverage = LiquidMedia.dielectricCoverage();
            var regions = new Region[opaque.crops.size()];
            for (int i = 0; i < regions.length; i++) {
                var crop = opaque.crops.get(i);
                int covered = 0;
                if (coverage != null) {
                    var texture = coverage.texture();
                    if (texture.getWidth(0) != opaque.camera.width || texture.getHeight(0) != opaque.camera.height)
                        throw new AssertionError("Dielectric coverage extent differs from the sampled framebuffer");
                    for (float value : readTexture(texture, crop, GL11.GL_RED, 1)) if (value > .5f) covered++;
                }
                regions[i] = new Region(crop, opaque.patches.get(i), after.get(i), covered);
            }
            sample = new Framebuffer(phase, regions[0], regions[1], regions[2]);
            phase = null;
        }

        private static List<Patch> readPatches(List<Crop> crops) {
            var target = Minecraft.getInstance().gameRenderer.mainRenderTarget();
            return crops.stream().map(crop -> new Patch(readTexture(target.getColorTexture(), crop, GL11.GL_RGBA, 4),
                    readTexture(target.getDepthTexture(), crop, GL11.GL_DEPTH_COMPONENT, 1))).toList();
        }

        private static float[] readTexture(GpuTexture source, Crop crop, int format, int channels) {
            if (!(source instanceof GlTexture texture)) throw new AssertionError("Optical pack framebuffer check requires OpenGL");
            float[] result = new float[CROP_PIXELS * channels];
            int buffer = GL11.glGetInteger(GL21.GL_PIXEL_PACK_BUFFER_BINDING);
            var pixels = MemoryUtil.memAllocFloat(result.length);
            try (var pack = new LiquidMediaChecks.ReadbackPack()) {
                GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, 0);
                GL45.glGetTextureSubImage(texture.glId(), 0, crop.x, crop.y, 0, CROP_SIDE, CROP_SIDE, 1,
                        format, GL11.GL_FLOAT, pixels);
                int error = GL11.glGetError();
                if (error != GL11.GL_NO_ERROR)
                    throw new AssertionError("Optical pack readback at " + crop.name + " failed: 0x" + Integer.toHexString(error));
                pixels.get(result);
                return result;
            } finally {
                GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, buffer);
                MemoryUtil.memFree(pixels);
            }
        }
    }

    private record ClipProjection(CameraFrame camera, Matrix4d clipFromWorld) {
        static ClipProjection of(CameraFrame camera) {
            return new ClipProjection(camera, matrix(camera.projection()).mul(matrix(camera.cameraToWorld()).invert()));
        }

        private static Matrix4d matrix(double[] rowMajor) {
            var result = new Matrix4d();
            for (int row = 0; row < 4; row++)
                for (int col = 0; col < 4; col++) result.set(col, row, rowMajor[row * 4 + col]);
            return result;
        }

        private Vector4d project(double x, double y, double z) {
            var clip = clipFromWorld.transform(new Vector4d(x, y, z, 1));
            if (!(clip.w > 0)) throw new AssertionError("Optical pack fixture is behind the camera");
            return clip.div(clip.w);
        }

        Crop crop(String name, double x, double y, double z, double surfaceZ, double receiverZ) {
            var ndc = project(x, y, z);
            int pixelX = (int) ((ndc.x * .5 + .5) * camera.width) - CROP_SIDE / 2;
            int pixelY = (int) ((ndc.y * .5 + .5) * camera.height) - CROP_SIDE / 2;
            if (pixelX < 0 || pixelY < 0 || pixelX + CROP_SIDE > camera.width || pixelY + CROP_SIDE > camera.height)
                throw new AssertionError("Optical pack crop off screen: " + name + " " + pixelX + "," + pixelY);
            return new Crop(name, pixelX, pixelY, depthAt(x, y, surfaceZ), depthAt(x, y, receiverZ));
        }

        private DepthRange depthAt(double x, double y, double z) {
            // CameraFrame uses forward Z; Minecraft's actual GL attachment uses the opposite convention.
            return new DepthRange(1 - project(x, y, z + DEPTH_PLANE_TOLERANCE).z,
                    1 - project(x, y, z - DEPTH_PLANE_TOLERANCE).z);
        }
    }

    private record DepthRange(double min, double max) {}
    private record Crop(String name, int x, int y, DepthRange surface, DepthRange receiver) {}
    private record OpaquePass(CameraFrame camera, List<Crop> crops, List<Patch> patches) {}

    private record Patch(float[] rgba, float[] depth) {
        boolean atDepth(DepthRange range) {
            for (float value : depth) if (!(value >= range.min && value <= range.max)) return false;
            return true;
        }

        boolean sameRgb(Patch other) {
            for (int i = 0; i < rgba.length; i++)
                if (i % 4 != 3 && !(Math.abs(rgba[i] - other.rgba[i]) <= RGB_ROUNDING)) return false;
            return true;
        }

        int chromaticPixels(boolean red) {
            int matching = 0;
            for (int i = 0; i < rgba.length; i += 4) {
                float contrast = rgba[i] - rgba[i + 2];
                if ((red ? contrast : -contrast) >= MIN_CHANNEL_CONTRAST) matching++;
            }
            return matching;
        }

        String describe() {
            float low = Float.POSITIVE_INFINITY, high = Float.NEGATIVE_INFINITY;
            for (float value : depth) { low = Math.min(low, value); high = Math.max(high, value); }
            int center = CROP_PIXELS / 2 * 4;
            return "depth=[" + low + ", " + high + "], rgb=" + Arrays.toString(Arrays.copyOfRange(rgba, center, center + 3))
                    + ", red/blue pixels=" + chromaticPixels(true) + "/" + chromaticPixels(false);
        }
    }

    private record Region(Crop crop, Patch before, Patch after, int covered) {
        String describe() {
            return crop.name + " (before: " + before.describe() + "; after: " + after.describe() + "; coverage=" + covered + ")";
        }
    }

    private record Framebuffer(String phase, Region red, Region blue, Region foreground) {
        List<Region> regions() { return List.of(red, blue, foreground); }
        String describe() { return red.describe() + ", " + blue.describe() + ", " + foreground.describe(); }
    }

    private record ViewOptions(CameraType camera, int fov, double fovEffect, boolean bob, boolean transparency) {
        static ViewOptions capture(Options options) {
            return new ViewOptions(options.getCameraType(), options.fov().get(), options.fovEffectScale().get(),
                    options.bobView().get(), options.improvedTransparency().get());
        }

        void apply(Options options) {
            options.setCameraType(camera);
            options.fov().set(fov);
            options.fovEffectScale().set(fovEffect);
            options.bobView().set(bob);
            options.improvedTransparency().set(transparency);
        }
    }

    private static TestPack createPack(Path directory) throws IOException {
        Files.createDirectories(directory);
        var path = Files.createTempFile(directory, "mcvulkanrt-optics-test-", ".zip");
        try (var zip = new ZipOutputStream(Files.newOutputStream(path))) {
            var version = SharedConstants.getCurrentVersion().packVersion(PackType.CLIENT_RESOURCES);
            var format = List.of(version.major(), version.minor());
            entry(zip, "pack.mcmeta", Map.of("pack", Map.of("description", "MCVulkanRT optical reload test",
                    "min_format", format, "max_format", format)));
            var glass = PACK_GLASS.absorption();
            entry(zip, "assets/mcvulkanrt/mcvulkanrt/optical_presets/glass.json", Map.of(
                    "index_of_refraction", PACK_GLASS.indexOfRefraction(), "absorption", List.of(glass.red(), glass.green(), glass.blue())));
            var cube = PACK_CUBE.absorption();
            entry(zip, "assets/minecraft/mcvulkanrt/optical_blocks/polished_diorite.json", Map.of("geometry", "full_cube",
                    "index_of_refraction", PACK_CUBE.indexOfRefraction(), "absorption", List.of(cube.red(), cube.green(), cube.blue())));
        } catch (IOException | RuntimeException | Error failure) {
            try { Files.deleteIfExists(path); } catch (IOException cleanup) { failure.addSuppressed(cleanup); }
            throw failure;
        }
        return new TestPack(path);
    }

    private static void entry(ZipOutputStream zip, String name, Map<String, ?> value) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(JSON.toJson(value).getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
    }

    private record TestPack(Path path) implements AutoCloseable {
        String id() { return "file/" + path.getFileName(); }
        @Override public void close() throws IOException { Files.deleteIfExists(path); }
    }

    private record Fixture(BlockPos glass, BlockPos custom) {}

    private record Published(long sequence, OpticalMediumMesh glass, OpticalMediumMesh custom) {
        String describe() { return "frame=" + sequence + ", glass=" + describe(glass) + ", custom=" + describe(custom); }
        private static String describe(OpticalMediumMesh mesh) {
            return mesh == null ? "absent" : mesh.profileId() + " " + mesh.medium() + " triangles=" + mesh.triangleCount();
        }
    }
}
