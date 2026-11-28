package top.ceroxe.mcvulkanrt.bridge;

import java.util.List;
import java.util.Set;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.CameraType;
import net.minecraft.client.gui.screens.worldselection.WorldCreationUiState;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.WallTorchBlock;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraft.world.phys.Vec3;
import top.ceroxe.mcvulkanrt.MCVulkanRTClient;
import top.ceroxe.mcvulkanrt.RenderStatus;
import top.ceroxe.mcvulkanrt.renderer.TerrainRenderer;

/** A parked camera and a textured, coplanar receiver for the native/MC probe pair. */
public final class DielectricProbeGameTest {
    private static final String DISABLED = "mcvulkanrt.disabled";
    private static final int WAIT_TICKS = 2400;

    private DielectricProbeGameTest() {}

    public static void run(ClientGameTestContext context, String scene) {
        if (!List.of("clear", "dyed", "water", "pane", "ice", "honey", "slime").contains(scene))
            throw new AssertionError("Unknown probe scene: " + scene);
        if (!DielectricProbe.ENABLED || OptionalLightingSignals.DIELECTRIC_RADIANCE == null
                || Boolean.getBoolean("mcvulkanrt.disableLiquidMedia") || Boolean.getBoolean("mcvulkanrt.disableLiquidSurface"))
            throw new AssertionError("Set RTR_DIELECTRIC_PROBE and use normal dielectric rendering");
        String disabled = System.setProperty(DISABLED, "true");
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
                    client.options.improvedTransparency().set(false);
                });
                var fixture = place(world, scene);
                world.getConnection().waitForChunksRender(false, WAIT_TICKS);
                if (scene.equals("water")) world.getServer().waitFor(server -> server.overworld().getFluidTicks().count() == 0, 200);
                context.waitFor(client -> fixture.ready(), WAIT_TICKS);
                context.runOnClient(client -> System.clearProperty(DISABLED));
                context.waitFor(client -> {
                    if (RenderStatus.current().mode() == RenderStatus.Mode.FALLBACK)
                        throw new AssertionError("Dielectric probe lost RT: " + RenderStatus.current());
                    return DielectricProbe.completion() != null;
                }, WAIT_TICKS);
                var completion = context.computeOnClient(client -> DielectricProbe.completion());
                if (!completion.readbackOk()) throw new AssertionError("Minecraft probe readback failed at sequence " + completion.sequence());
                // The native probe polls its async staging readback on later render submissions.
                context.waitTicks(8);
                context.getInput().pressKey(options -> options.keyToggleGui);
                context.waitTicks(2);
                context.takeScreenshot("dielectric-probe-" + scene);
                for (int sample = 1; sample <= 3; sample++) {
                    context.waitTicks(1);
                    context.takeScreenshot("dielectric-probe-" + scene + "-sample-" + sample);
                }
                captureYawSweep(context, scene);
                MCVulkanRTClient.LOG.info("MC_DIELECTRIC_PROBE_FIXTURE scene={} sequence={} mediumBlock={} cameraEye={}",
                        scene, completion.sequence(), fixture.medium, fixture.eye);
            } finally {
                // Release Fabric's world only after the integrated server stops.
                world.getServer().runOnServer(server -> server.halt(false));
            }
        } finally {
            if (disabled == null) System.clearProperty(DISABLED);
            else System.setProperty(DISABLED, disabled);
        }
    }

    private static void captureYawSweep(ClientGameTestContext context, String scene) {
        float[] offsets = {-.9f, -.6f, -.3f, 0, .3f, .6f, .9f, 0};
        float initial = context.computeOnClient(client -> client.player.getYRot());
        for (int index = 0; index < offsets.length; index++) {
            float yaw = initial + offsets[index];
            long frames = context.computeOnClient(client -> {
                client.player.setYRot(yaw);
                client.player.yRotO = yaw;
                return TerrainRenderer.tracedFrames();
            });
            context.waitFor(client -> {
                var status = RenderStatus.current();
                if (status.mode() == RenderStatus.Mode.FALLBACK)
                    throw new AssertionError("Dielectric probe lost RT during yaw sweep: " + status);
                return status.mode() == RenderStatus.Mode.ACTIVE && TerrainRenderer.tracedFrames() > frames;
            }, WAIT_TICKS);
            context.takeScreenshot("dielectric-probe-" + scene + "-yaw-" + index);
        }
    }

    private static Fixture place(TestSingleplayerContext world, String scene) {
        boolean water = scene.equals("water");
        boolean oblique = !water && !scene.equals("clear") && !scene.equals("dyed");
        for (String command : List.of("gamerule minecraft:spawn_mobs false", "gamerule minecraft:advance_time false",
                "gamerule minecraft:advance_weather false", "time set midnight",
                "weather clear", "gamemode spectator @a")) world.getServer().runCommand(command);
        var fixture = new Fixture[1];
        world.getServer().runOnServer(server -> {
            var level = server.overworld();
            var player = server.getPlayerList().getPlayers().getFirst();
            int x = (player.blockPosition().getX() & ~15) + 8, z = (player.blockPosition().getZ() & ~15) + 8;
            int y = level.getHeight(Heightmap.Types.WORLD_SURFACE, x, z) + 2;
            var center = new BlockPos(x, y, z);
            Vec3 eye;
            float yaw = 0;
            if (water) {
                for (int dx = -3; dx <= 3; dx++) for (int dz = -3; dz <= 3; dz++) {
                    level.setBlockAndUpdate(center.offset(dx, -1, dz), Blocks.BRICKS.defaultBlockState());
                    boolean rim = Math.abs(dx) == 3 || Math.abs(dz) == 3;
                    for (int dy = 0; dy < 2; dy++) level.setBlockAndUpdate(center.offset(dx, dy, dz),
                            (rim ? Blocks.STONE : Blocks.WATER).defaultBlockState());
                }
                level.setBlockAndUpdate(center.offset(2, -1, 0), Blocks.SEA_LANTERN.defaultBlockState());
                eye = new Vec3(x + .5, y + 6, z + .5);
            } else {
                var material = switch (scene) {
                    case "dyed" -> Blocks.STAINED_GLASS.pick(DyeColor.BLUE);
                    case "pane" -> Blocks.GLASS_PANE;
                    case "ice" -> Blocks.ICE;
                    case "honey" -> Blocks.HONEY_BLOCK;
                    case "slime" -> Blocks.SLIME_BLOCK;
                    default -> Blocks.GLASS;
                };
                for (int dx = -1; dx <= 1; dx++) for (int dy = -1; dy <= 1; dy++) {
                    level.setBlockAndUpdate(center.offset(dx, dy, 2), Blocks.BRICKS.defaultBlockState());
                    if (!oblique)
                        level.setBlockAndUpdate(center.offset(dx, dy, 0), material.defaultBlockState());
                }
                if (oblique) level.setBlockAndUpdate(center, material.defaultBlockState());
                level.setBlockAndUpdate(center.south(), Blocks.WALL_TORCH.defaultBlockState()
                        .setValue(WallTorchBlock.FACING, Direction.NORTH));
                if (oblique) {
                    eye = new Vec3(x + 2.5, y + .5, z - 4.5);
                    yaw = (float) Math.toDegrees(Math.atan2(2, 5));
                } else {
                    eye = new Vec3(x + .5, y + .5, z - 5);
                }
            }
            fixture[0] = new Fixture(center, eye);
            player.teleportTo(level, eye.x, eye.y - player.getEyeHeight(), eye.z, Set.of(), yaw, water ? 90 : 0, true);
            player.setDeltaMovement(0, 0, 0);
        });
        return fixture[0];
    }

    private record Fixture(BlockPos medium, Vec3 eye) {
        boolean ready() {
            CameraFrame camera = TerrainBridge.cameraFrame();
            if (camera == null || eye.distanceToSqr(camera.x(), camera.y(), camera.z()) > .0001) return false;
            TerrainFrame terrain = TerrainBridge.snapshot();
            if (terrain == null || !terrain.complete()) return false;
            for (var section : terrain.optics().resident()) {
                if (section.x() != (medium.getX() & ~15) || section.y() != (medium.getY() & ~15)
                        || section.z() != (medium.getZ() & ~15)) continue;
                for (var mesh : section.media()) {
                    if (mesh.contains(medium.getX() - section.x() + .5f, medium.getY() - section.y() + .5f,
                            medium.getZ() - section.z() + .5f)) return true;
                }
            }
            return false;
        }
    }
}
