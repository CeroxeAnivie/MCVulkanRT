package top.ceroxe.mcvulkanrt;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Set;
import javax.imageio.ImageIO;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.CameraType;
import net.minecraft.client.gui.screens.worldselection.WorldCreationUiState;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import top.ceroxe.mcvulkanrt.bridge.TerrainBridge;
import top.ceroxe.mcvulkanrt.lighting.ClientBlockLights;
import top.ceroxe.mcvulkanrt.renderer.TerrainRenderer;

/** Measures the real block torch's transmitted illumination on a fixed opaque receiver. */
final class StainedGlassTorchGameTest {
    private static final int PARTITION_Z = 2, RECEIVER_Z = 7, APERTURE_RADIUS = 1;
    private static final int APERTURE_BOTTOM = 1, APERTURE_TOP = 3;
    private static final int WAIT_TICKS = 1200, SETTLED_TRACED_FRAMES = 8;
    // Cold starts create two driver pipeline variants before any RT frame can be published.
    private static final int FIRST_RT_FRAME_WAIT_TICKS = 3600;
    private static final double MIN_CLEAR_CHANNEL_SIGNAL = .005;
    private static final double MIN_STAINED_CHANNEL_SIGNAL = .001;
    private static final double MIN_LUMINANCE_SIGNAL = .012;
    private static final double MIN_SELECTIVITY = .04;
    private static final BlockState SHELL = Blocks.CONCRETE.pick(DyeColor.BLACK).defaultBlockState();
    private static final BlockState RECEIVER = Blocks.CONCRETE.pick(DyeColor.WHITE).defaultBlockState();
    private static final BlockState TORCH = Blocks.TORCH.defaultBlockState();

    private StainedGlassTorchGameTest() {}

    static void run(ClientGameTestContext context) {
        if (Boolean.getBoolean("mcvulkanrt.disabled") || Boolean.getBoolean("mcvulkanrt.localLightsDisabled")) {
            throw new AssertionError("Stained-glass torch test requires active RT local lighting");
        }
        var oldOptions = context.computeOnClient(client -> new ViewOptions(client.options.getCameraType(),
                client.options.fov().get(), client.options.fovEffectScale().get(), client.options.bobView().get(),
                client.options.vignette().get(), client.options.gamma().get()));
        try (var world = context.worldBuilder().adjustSettings(creator -> {
            var flat = creator.getSettings().worldgenLoadContext().lookupOrThrow(Registries.WORLD_PRESET)
                    .getOrThrow(WorldPresets.FLAT);
            creator.setWorldType(new WorldCreationUiState.WorldTypeEntry(flat));
            creator.setSeed("20261128");
        }).create()) {
            try {
                context.runOnClient(client -> applyOptions(client.options, new ViewOptions(CameraType.FIRST_PERSON, 70, 0, false, false, .5)));
                for (String command : new String[]{"gamerule minecraft:spawn_mobs false", "gamerule minecraft:advance_time false",
                        "gamerule minecraft:advance_weather false", "time set midnight", "weather clear", "gamemode spectator @a",
                        "kill @e[type=!minecraft:player]"}) {
                    world.getServer().runCommand(command);
                }
                BlockPos origin = buildRoom(world);
                var opaque = sample(context, world, origin, "opaque", SHELL);
                var clear = sample(context, world, origin, "clear", Blocks.GLASS.defaultBlockState());
                var red = sample(context, world, origin, "red", Blocks.STAINED_GLASS.pick(DyeColor.RED).defaultBlockState());
                var blue = sample(context, world, origin, "blue", Blocks.STAINED_GLASS.pick(DyeColor.BLUE).defaultBlockState());
                var restored = sample(context, world, origin, "clear-restored", Blocks.GLASS.defaultBlockState());
                verify(opaque, clear, red, blue, restored);
            } finally {
                context.runOnClient(client -> applyOptions(client.options, oldOptions));
                // A server parked in Fabric's test phase cannot service a blocking client disconnect.
                world.getServer().runOnServer(server -> server.halt(false));
            }
        }
    }

    private static BlockPos buildRoom(TestSingleplayerContext world) {
        var result = new BlockPos[1];
        world.getServer().runOnServer(server -> {
            var level = server.overworld();
            var player = server.getPlayerList().getPlayers().getFirst();
            int x = (player.blockPosition().getX() & ~15) + 7;
            int z = (player.blockPosition().getZ() & ~15) + 6;
            int y = level.getHeight(Heightmap.Types.WORLD_SURFACE, x, z);
            var origin = new BlockPos(x, y, z);
            result[0] = origin;
            // The partition joins the floor, roof and both side walls. Its only light path is the aperture.
            for (int dz = -2; dz <= RECEIVER_Z; dz++) {
                for (int dy = -1; dy <= 6; dy++) {
                    for (int dx = -4; dx <= 4; dx++) {
                        boolean shell = Math.abs(dx) == 4 || dy == -1 || dy == 6 || dz == -2;
                        if (shell || dz == PARTITION_Z || dz == RECEIVER_Z) {
                            level.setBlockAndUpdate(origin.offset(dx, dy, dz), shell || dz == PARTITION_Z ? SHELL : RECEIVER);
                        }
                    }
                }
            }
            level.setBlockAndUpdate(origin, SHELL);
            level.setBlockAndUpdate(origin.above(), TORCH);
            // Facing +Z from the receiver side: neither the filter nor the emitter is in the viewing rays.
            player.teleportTo(level, x + .5, y + .6, z + 4.5, Set.of(), 0, 0, true);
            player.setDeltaMovement(0, 0, 0);
        });
        return result[0];
    }

    private static Sample sample(ClientGameTestContext context, TestSingleplayerContext world, BlockPos origin,
            String name, BlockState filter) {
        world.getServer().runOnServer(server -> {
            var level = server.overworld();
            for (int y = APERTURE_BOTTOM; y <= APERTURE_TOP; y++) {
                for (int x = -APERTURE_RADIUS; x <= APERTURE_RADIUS; x++) {
                    level.setBlockAndUpdate(origin.offset(x, y, PARTITION_Z), filter);
                }
            }
        });
        var torch = origin.above();
        var nearWall = origin.offset(0, 2, RECEIVER_Z - 1);
        context.waitFor(client -> client.level != null && client.player != null
                && client.level.getBlockState(origin.offset(0, 2, PARTITION_Z)).equals(filter)
                && client.level.getBlockState(torch).equals(TORCH), WAIT_TICKS);
        world.getConnection().waitForChunksRender(false, WAIT_TICKS);
        context.waitFor(client -> ClientBlockLights.pendingChunks() == 0
                && ClientBlockLights.index().level(torch.getX(), torch.getY(), torch.getZ()) == TORCH.getLightEmission()
                && TerrainBridge.environment().sunIntensity() == 0
                && client.level.getBrightness(LightLayer.SKY, nearWall) == 0
                && (client.level.getBrightness(LightLayer.BLOCK, nearWall) > 0) == !filter.equals(SHELL), WAIT_TICKS);
        long before = TerrainRenderer.tracedFrames();
        context.waitFor(client -> {
            var status = RenderStatus.current();
            if (status.mode() == RenderStatus.Mode.FALLBACK || status.mode() == RenderStatus.Mode.DISABLED) {
                throw new AssertionError("RT local lighting unavailable for " + name + ": " + status);
            }
            return status.mode() == RenderStatus.Mode.ACTIVE && TerrainRenderer.tracedFrames() >= before + SETTLED_TRACED_FRAMES;
        }, before == 0 ? FIRST_RT_FRAME_WAIT_TICKS : WAIT_TICKS);
        context.runOnClient(client -> {
            Vec3 eye = client.player.getEyePosition();
            var hit = client.level.clip(new ClipContext(eye, eye.add(client.player.getLookAngle().scale(8)),
                    ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, client.player));
            if (eye.z <= origin.getZ() + PARTITION_Z + 1 || hit.getType() != HitResult.Type.BLOCK
                    || !hit.getBlockPos().equals(origin.offset(0, 2, RECEIVER_Z))
                    || !client.level.getBlockState(hit.getBlockPos()).equals(RECEIVER)) {
                throw new AssertionError("Camera is not directly facing the fixed white receiver: " + name + ", eye=" + eye + ", hit=" + hit.getLocation());
            }
        });
        return readWall(context.takeScreenshot("torch-stained-glass-" + name));
    }

    private static Sample readWall(Path screenshot) {
        try {
            BufferedImage image = ImageIO.read(screenshot.toFile());
            if (image == null) throw new IOException("Unreadable screenshot: " + screenshot);
            double r = 0, g = 0, b = 0;
            int count = 0;
            // Centered on the white wall, above the crosshair and away from the HUD and wall edges.
            for (int y = image.getHeight() * 36 / 100; y < image.getHeight() * 44 / 100; y++) {
                for (int x = image.getWidth() * 40 / 100; x < image.getWidth() * 60 / 100; x++) {
                    int rgb = image.getRGB(x, y);
                    r += linear((rgb >>> 16) & 255);
                    g += linear((rgb >>> 8) & 255);
                    b += linear(rgb & 255);
                    count++;
                }
            }
            if (count < 100) throw new AssertionError("Too few white-wall pixels: " + count + ", " + screenshot);
            return new Sample(new Rgb(r / count, g / count, b / count), count, image.getWidth(), image.getHeight(), screenshot);
        } catch (IOException failure) {
            throw new IllegalStateException("Could not read white-wall screenshot " + screenshot, failure);
        }
    }

    private static void verify(Sample opaque, Sample clear, Sample red, Sample blue, Sample restored) {
        for (var sample : new Sample[]{clear, red, blue, restored}) {
            if (sample.width != opaque.width || sample.height != opaque.height) {
                throw new AssertionError("Framebuffer resized during the fixed-camera torch comparison: " + sample.screenshot);
            }
        }
        var unfiltered = clear.rgb.minus(opaque.rgb);
        var redSignal = red.rgb.minus(opaque.rgb);
        var blueSignal = blue.rgb.minus(opaque.rgb);
        String stats = "wallPixels=" + clear.pixels + ", opaque=" + opaque.rgb + ", clear=" + clear.rgb + ", red=" + red.rgb
                + ", blue=" + blue.rgb + ", clearRestored=" + restored.rgb + ", clearMinusOpaque=" + unfiltered
                + ", screenshots=" + opaque.screenshot.toAbsolutePath().getParent();
        if (unfiltered.luminance() < MIN_LUMINANCE_SIGNAL || unfiltered.r < MIN_CLEAR_CHANNEL_SIGNAL
                || unfiltered.g < MIN_CLEAR_CHANNEL_SIGNAL || unfiltered.b < MIN_CLEAR_CHANNEL_SIGNAL) {
            throw new AssertionError("Clear glass did not deliver measurable torch light above the sealed opaque control: " + stats);
        }
        var redRetention = redSignal.dividedBy(unfiltered);
        var blueRetention = blueSignal.dividedBy(unfiltered);
        stats += ", redRetention=" + redRetention + ", blueRetention=" + blueRetention;
        // Normalize against the clear sample: the torch is warm, so blue need not exceed red in absolute RGB.
        if (redSignal.r < MIN_STAINED_CHANNEL_SIGNAL || blueSignal.b < MIN_STAINED_CHANNEL_SIGNAL
                || redRetention.r - redRetention.b < MIN_SELECTIVITY || blueRetention.b - blueRetention.r < MIN_SELECTIVITY
                || redRetention.r - blueRetention.r < MIN_SELECTIVITY || blueRetention.b - redRetention.b < MIN_SELECTIVITY) {
            throw new AssertionError("Red and blue glass did not selectively color the torch light on the opaque white wall: " + stats);
        }
        if (restored.rgb.minus(clear.rgb).maxAbs() > Math.max(MIN_CLEAR_CHANNEL_SIGNAL, .10 * unfiltered.maxAbs())) {
            throw new AssertionError("Restoring clear glass did not restore wall illumination: " + stats);
        }
        MCVulkanRTClient.LOG.info("STAINED_GLASS_TORCH_WALL_PASS: {}", stats);
    }

    private static double linear(int channel) {
        double value = channel / 255.0;
        return value <= .04045 ? value / 12.92 : Math.pow((value + .055) / 1.055, 2.4);
    }

    private static void applyOptions(net.minecraft.client.Options options, ViewOptions view) {
        options.setCameraType(view.camera);
        options.fov().set(view.fov);
        options.fovEffectScale().set(view.fovEffect);
        options.bobView().set(view.bob);
        options.vignette().set(view.vignette);
        options.gamma().set(view.gamma);
    }

    private record ViewOptions(CameraType camera, int fov, double fovEffect, boolean bob, boolean vignette, double gamma) {}
    private record Sample(Rgb rgb, int pixels, int width, int height, Path screenshot) {}
    private record Rgb(double r, double g, double b) {
        Rgb minus(Rgb other) { return new Rgb(r - other.r, g - other.g, b - other.b); }
        Rgb dividedBy(Rgb other) { return new Rgb(r / other.r, g / other.g, b / other.b); }
        double luminance() { return .2126 * r + .7152 * g + .0722 * b; }
        double maxAbs() { return Math.max(Math.abs(r), Math.max(Math.abs(g), Math.abs(b))); }
        @Override public String toString() { return String.format(Locale.ROOT, "(%.4f, %.4f, %.4f)", r, g, b); }
    }
}
