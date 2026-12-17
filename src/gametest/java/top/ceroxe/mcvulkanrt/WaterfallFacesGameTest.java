package top.ceroxe.mcvulkanrt;

import java.util.List;
import java.util.Set;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.CameraType;
import net.minecraft.client.gui.screens.worldselection.WorldCreationUiState;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.Registries;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraft.world.level.material.FlowingFluid;
import top.ceroxe.mcvulkanrt.bridge.TerrainBridge;
import top.ceroxe.mcvulkanrt.bridge.WaterMediumGeometry;
import top.ceroxe.mcvulkanrt.renderer.TerrainRenderer;

/** Checks the resolved pixel mask on every face of a naturally falling column. */
final class WaterfallFacesGameTest {
    private static final BlockPos SOURCE = new BlockPos(8, -42, 8);
    private static final BlockPos MIDDLE = SOURCE.below(6);
    private static final int MIDDLE_HALF_HEIGHT = 2;
    private static final double CENTER_X = SOURCE.getX() + .5;
    private static final double CENTER_Z = SOURCE.getZ() + .5;
    private static final double SIDE_EYE_Y = MIDDLE.getY() + .5;
    private static final double SIDE_DISTANCE = 5;
    private static final List<Direction> SIDES = List.of(Direction.NORTH, Direction.SOUTH, Direction.WEST, Direction.EAST);
    private static final List<View> VIEWS = List.of(
            new View("north", CENTER_X, SIDE_EYE_Y, CENTER_Z - SIDE_DISTANCE, 0, 0),
            new View("south", CENTER_X, SIDE_EYE_Y, CENTER_Z + SIDE_DISTANCE, 180, 0),
            new View("west", CENTER_X - SIDE_DISTANCE, SIDE_EYE_Y, CENTER_Z, -90, 0),
            new View("east", CENTER_X + SIDE_DISTANCE, SIDE_EYE_Y, CENTER_Z, 90, 0),
            new View("top", CENTER_X, SOURCE.getY() + 6, CENTER_Z, 0, 90));

    private WaterfallFacesGameTest() {}

    private record View(String name, double x, double y, double z, float yaw, float pitch) {}

    static void run(ClientGameTestContext context) {
        boolean vanilla = Boolean.getBoolean("mcvulkanrt.vanillaWater");
        if (WaterMediumGeometry.ENABLED == vanilla) throw new AssertionError("Water mode differs from launch settings");
        String mode = vanilla ? "vanilla" : "effect";
        try (var world = context.worldBuilder().adjustSettings(creator -> {
            var flat = creator.getSettings().worldgenLoadContext().lookupOrThrow(Registries.WORLD_PRESET)
                    .getOrThrow(WorldPresets.FLAT);
            creator.setWorldType(new WorldCreationUiState.WorldTypeEntry(flat));
            creator.setSeed("20261206");
            creator.setGenerateStructures(false);
            creator.setAllowCommands(true);
        }).create()) {
            try {
                context.runOnClient(client -> {
                    client.options.setCameraType(CameraType.FIRST_PERSON);
                    client.options.pauseOnLostFocus = false;
                    client.options.fov().set(70);
                    client.options.fovEffectScale().set(0.0);
                    client.options.bobView().set(false);
                    client.options.renderDistance().set(Integer.getInteger("mcvulkanrt.benchmarkRenderDistance", 12));
                });
                for (String command : List.of("gamerule minecraft:spawn_mobs false", "gamerule minecraft:advance_time false",
                        "time set noon", "weather clear", "gamemode spectator @a")) world.getServer().runCommand(command);
                if (!context.computeOnClient(client -> client.gui.hud.isHidden())) {
                    context.getInput().pressKey(options -> options.keyToggleGui);
                    context.waitFor(client -> client.gui.hud.isHidden(), 120);
                }
                teleport(world, VIEWS.getFirst());
                world.getConnection().waitForChunksRender(false, 2400);
                world.getServer().runOnServer(server -> {
                    var level = server.overworld();
                    // The dry top-view sample lands on the tray, above the puddle at the foot.
                    for (int dx = -2; dx <= 2; dx++) for (int dz = -2; dz <= 2; dz++) {
                        if (dx != 0 || dz != 0) level.setBlockAndUpdate(SOURCE.offset(dx, 0, dz), Blocks.SMOOTH_STONE.defaultBlockState());
                    }
                    // Only the source is placed by the test. The column forms from vanilla fluid ticks.
                    level.setBlockAndUpdate(SOURCE, Blocks.WATER.defaultBlockState());
                });
                context.waitFor(client -> {
                    var level = client.level;
                    if (level == null || !level.getFluidState(SOURCE).isSourceOfType(net.minecraft.world.level.material.Fluids.WATER)
                            || !level.getBlockState(SOURCE.above()).isAir()) return false;
                    for (int offset = -MIDDLE_HALF_HEIGHT; offset <= MIDDLE_HALF_HEIGHT; offset++) {
                        var position = MIDDLE.offset(0, offset, 0);
                        var fluid = level.getFluidState(position);
                        if (!fluid.is(FluidTags.WATER) || fluid.isSource() || !fluid.getValue(FlowingFluid.FALLING)) return false;
                        for (var side : SIDES) if (!level.getBlockState(position.relative(side)).isAir()) return false;
                    }
                    return true;
                }, 1200);
                MCVulkanRTClient.LOG.info("WATERFALL_FIXTURE mode={} source={} middle={} fallingCells={}",
                        mode, SOURCE, MIDDLE, 2 * MIDDLE_HALF_HEIGHT + 1);
                boolean passed = true;
                for (var view : VIEWS) passed &= capture(context, world, view, mode, vanilla);
                if (!passed) throw new AssertionError("Waterfall face coverage thresholds failed. See WATERFALL_FACE and screenshots.");
                MCVulkanRTClient.LOG.info("WATERFALL_FACES_PASS mode={} views={}", mode, VIEWS.size());
            } finally {
                world.getServer().runOnServer(server -> server.halt(false));
            }
        }
    }

    private static void teleport(TestSingleplayerContext world, View view) {
        world.getServer().runOnServer(server -> {
            var player = server.getPlayerList().getPlayers().getFirst();
            player.teleportTo(server.overworld(), view.x, view.y - player.getEyeHeight(), view.z, Set.of(), view.yaw, view.pitch, true);
        });
    }

    private static boolean capture(ClientGameTestContext context, TestSingleplayerContext world, View view, String mode, boolean vanilla) {
        teleport(world, view);
        context.waitFor(client -> {
            var camera = TerrainBridge.cameraFrame();
            return camera != null && Math.abs(camera.x() - view.x) < .02 && Math.abs(camera.y() - view.y) < .02
                    && Math.abs(camera.z() - view.z) < .02 && client.player != null && !client.player.isUnderWater();
        }, 600);
        world.getConnection().waitForChunksRender(false, 2400);
        long before = context.computeOnClient(client -> TerrainRenderer.tracedFrames());
        context.waitFor(client -> {
            var status = RenderStatus.current();
            if (status.mode() == RenderStatus.Mode.FALLBACK || status.mode() == RenderStatus.Mode.DISABLED) {
                throw new AssertionError(status);
            }
            var scene = TerrainBridge.snapshot();
            return scene != null && scene.complete() && status.mode() == RenderStatus.Mode.ACTIVE
                    && TerrainRenderer.tracedFrames() >= before + 8;
        }, 12000);
        context.runOnClient(client -> WaterfallCoverage.begin(view.name));
        WaterfallCoverage.Result result;
        try {
            context.waitFor(client -> WaterfallCoverage.done(), 600);
            result = context.computeOnClient(client -> WaterfallCoverage.result());
        } finally {
            context.runOnClient(client -> WaterfallCoverage.end());
        }
        var screenshot = context.takeScreenshot("waterfall-" + mode + "-" + view.name);
        boolean passed = result.badWorldFrames() == 0 && result.dryMax() == 0
                && (vanilla ? result.waterMax() == 0 : result.missingMasks() == 0 && result.waterMin() >= .9);
        MCVulkanRTClient.LOG.info("WATERFALL_FACE mode={} view={} frames={} badWorldFrames={} missingMasks={} minCoverage={} maxCoverage={} maxDryCoverage={} pass={} screenshot={}",
                mode, view.name, result.frames(), result.badWorldFrames(), result.missingMasks(),
                result.waterMin(), result.waterMax(), result.dryMax(), passed, screenshot);
        return passed;
    }
}
