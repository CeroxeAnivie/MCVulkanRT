package top.ceroxe.mcvulkanrt.bridge;

import java.time.Duration;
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
import top.ceroxe.mcvulkanrt.benchmark.RealtimeWindow;
import top.ceroxe.mcvulkanrt.renderer.TerrainRenderer;

/** A parked camera and a textured, coplanar receiver for the native/MC probe pair. */
public final class DielectricProbeGameTest {
    private static final String DISABLED = "mcvulkanrt.disabled";
    private static final int WAIT_TICKS = 2400;
    private static final Duration FIRST_PRESENT_TIMEOUT = Duration.ofMinutes(4);
    // The fixed pool-center ray moves by a fraction of one brick texel per step.
    // Allow small color changes from the host's 8-bit output and sub-texel filtering.
    private static final float MAX_WATER_STEP = 4 / 255f;
    // A torch silhouette may cross the probe once. Repeated large direction reversals
    // along a one-way camera sweep expose grid-phase aliasing on the same edge.
    private static final float DYED_FLASH_STEP = 12 / 255f;

    private DielectricProbeGameTest() {}

    public static void run(ClientGameTestContext context, String scene) {
        if (!List.of("clear", "dyed", "water", "submerged", "pane", "ice", "honey", "slime").contains(scene))
            throw new AssertionError("Unknown probe scene: " + scene);
        if (scene.equals("submerged") && !DielectricProbe.TRACKS_MOTION)
            throw new AssertionError("Set RTR_DIELECTRIC_PROBE_MOTION for submerged motion");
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
                    client.options.pauseOnLostFocus = false;
                });
                var fixture = place(world, scene);
                world.getConnection().waitForChunksRender(false, WAIT_TICKS);
                if (scene.equals("water") || scene.equals("submerged"))
                    world.getServer().waitFor(server -> server.overworld().getFluidTicks().count() == 0, 200);
                context.waitFor(client -> fixture.ready(), WAIT_TICKS);
                if (!context.computeOnClient(client -> client.gui.hud.isHidden())) {
                    context.getInput().pressKey(options -> options.keyToggleGui);
                    context.waitFor(client -> client.gui.hud.isHidden(), WAIT_TICKS);
                }
                awaitFirstPresentation(context, scene);
                if (DielectricProbe.TRACKS_MOTION) {
                    captureMotion(context, scene, fixture);
                    return;
                }
                context.waitFor(client -> {
                    if (RenderStatus.current().mode() == RenderStatus.Mode.FALLBACK)
                        throw new AssertionError("Dielectric probe lost RT: " + RenderStatus.current());
                    return DielectricProbe.completion() != null;
                }, WAIT_TICKS);
                var completion = context.computeOnClient(client -> DielectricProbe.completion());
                if (!completion.readbackOk()) throw new AssertionError("Minecraft probe readback failed at sequence " + completion.sequence());
                // The native probe polls its async staging readback on later render submissions.
                context.waitTicks(8);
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

    private static void awaitFirstPresentation(ClientGameTestContext context, String scene) {
        long started = System.nanoTime();
        long before = context.computeOnClient(client -> {
            long frames = TerrainRenderer.tracedFrames();
            System.clearProperty(DISABLED);
            return frames;
        });
        // Cold driver PSO creation runs on the native owner and counts wall time, not game ticks.
        // Only the client can increment tracedFrames after compositing a new RT result.
        try {
            RealtimeWindow.run(FIRST_PRESENT_TIMEOUT, () -> RenderStatus.current().mode() == RenderStatus.Mode.FALLBACK
                    || TerrainRenderer.tracedFrames() > before);
        } catch (IllegalStateException failure) {
            throw new AssertionError("Dielectric first-presentation wait failed: "
                    + firstPresentationDetails(scene, started, before) + "; " + failure.getMessage(), failure);
        }
        if (RenderStatus.current().mode() == RenderStatus.Mode.FALLBACK || TerrainRenderer.tracedFrames() <= before)
            throw new AssertionError("Dielectric probe did not complete a healthy first RT presentation: "
                    + firstPresentationDetails(scene, started, before));
    }

    private static String firstPresentationDetails(String scene, long started, long before) {
        var status = RenderStatus.current();
        var startup = status.startup();
        return "scene=" + scene + ", elapsedMs=" + Duration.ofNanos(System.nanoTime() - started).toMillis()
                + ", timeoutSeconds=" + FIRST_PRESENT_TIMEOUT.toSeconds()
                + ", mode=" + status.mode() + ", detail=" + status.detail()
                + ", activePso=" + (startup == null || startup.activePso().isBlank() ? "none" : startup.activePso())
                + ", tracedBefore=" + before + ", tracedNow=" + TerrainRenderer.tracedFrames();
    }

    private static void captureMotion(ClientGameTestContext context, String scene, Fixture fixture) {
        float initialYaw = context.computeOnClient(client -> client.player.getYRot());
        float initialPitch = context.computeOnClient(client -> client.player.getXRot());
        Vec3 initialPosition = context.computeOnClient(client -> client.player.position());
        long missesBefore = context.computeOnClient(client -> TerrainBridge.missedAfterTakeover());
        MCVulkanRTClient.LOG.info("MC_DIELECTRIC_PROBE_FIXTURE scene={} mediumBlock={} cameraEye={}",
                scene, fixture.medium, fixture.eye);
        boolean water = scene.equals("water");
        boolean submerged = scene.equals("submerged");
        boolean dyed = scene.equals("dyed");
        float[] previous = null;
        float[] previousStep = new float[3];
        int[] alternatingSteps = new int[3];
        float maxDyedReversal = 0;
        long checkedPixels = 0;
        try {
            for (int pose = 0; pose < 29; pose++) {
                int step = pose;
                int motion = pose < 4 || pose >= 25 ? 0 : pose <= 14 ? pose - 3 : 24 - pose;
                String phase = (pose < 4 ? "parked" : pose < 25 ? "sweep" : "settled") + "-" + pose;
                int before = context.computeOnClient(client -> {
                    var player = client.player;
                    player.setYRot(initialYaw + (water ? .45f : .32f) * motion);
                    player.setXRot(initialPitch - (water ? .32f : .07f) * motion);
                    // Keep the original stationary pool color A/B, but actually translate
                    // in the glass regression instead of checking rotation alone.
                    if (!water) player.setPos(initialPosition.x + (submerged ? .09 : .015) * motion, initialPosition.y,
                            initialPosition.z + (submerged ? .16 : -.025) * motion);
                    player.setOldPosAndRot();
                    DielectricProbe.motionPhase(phase);
                    return DielectricProbe.motionFrames();
                });
                context.waitFor(client -> {
                    if (RenderStatus.current().mode() == RenderStatus.Mode.FALLBACK)
                        throw new AssertionError("Dielectric motion probe lost RT at pose " + step);
                    return DielectricProbe.motionFrames() > before;
                }, WAIT_TICKS);
                var completion = context.computeOnClient(client -> DielectricProbe.completion());
                if (!completion.readbackOk()) throw new AssertionError("Dielectric motion readback failed at " + phase);
                if (completion.sequence() == 0 || (!submerged && !Float.valueOf(1).equals(completion.coverage())))
                    throw new AssertionError("Visible dielectric lost coverage at " + phase + ": " + completion);
                if (submerged) {
                    var transfer = completion.liquid();
                    if (transfer == null || transfer.attenuated() < transfer.pixels() / 2 || transfer.mismatched() != 0)
                        throw new AssertionError("Underwater medium transfer is inconsistent at " + phase + ": " + transfer);
                    checkedPixels += transfer.pixels();
                }
                if (pose == 3 || pose == 14 || pose == 28) context.takeScreenshot(scene + "-motion-" + pose);
                float[] rgba = completion.finalRgba();
                if (water && previous != null) {
                    for (int channel = 0; channel < 3; channel++) {
                        if (Math.abs(rgba[channel] - previous[channel]) > MAX_WATER_STEP)
                            throw new AssertionError("Pool center changed abruptly at " + phase + ": channel " + channel
                                    + " moved from " + previous[channel] + " to " + rgba[channel]);
                    }
                }
                if (dyed && pose >= 5 && pose <= 14) {
                    for (int channel = 0; channel < 3; channel++) {
                        float change = rgba[channel] - previous[channel];
                        float priorChange = previousStep[channel];
                        if (change * priorChange < 0) {
                            float reversal = Math.min(Math.abs(change), Math.abs(priorChange));
                            maxDyedReversal = Math.max(maxDyedReversal, reversal);
                            if (reversal >= DYED_FLASH_STEP && ++alternatingSteps[channel] >= 2)
                                throw new AssertionError("Dyed glass repeatedly flashed at " + phase + ": channel " + channel
                                        + " reversed by " + reversal + " on a one-way camera sweep");
                        }
                        previousStep[channel] = change;
                    }
                }
                previous = rgba;
            }
        } finally {
            context.runOnClient(client -> DielectricProbe.motionPhase(null));
        }
        context.waitTicks(8); // Let the native asynchronous staging copies drain.
        long missed = context.computeOnClient(client -> TerrainBridge.missedAfterTakeover() - missesBefore);
        if (missed != 0) throw new AssertionError("Motion made " + missed + " world frames fall back after RT takeover");
        MCVulkanRTClient.LOG.info("MC_DIELECTRIC_PROBE_MOTION_DONE scene={} frames={} unlitWorldFrames={} checkedLiquidPixels={} maxDyedReversal={}",
                scene, context.computeOnClient(client -> DielectricProbe.motionFrames()), missed, checkedPixels, maxDyedReversal);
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
        boolean submerged = scene.equals("submerged");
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
            if (submerged) {
                for (int dx = -7; dx <= 7; dx++) for (int dz = -7; dz <= 11; dz++) {
                    boolean wall = Math.abs(dx) == 7 || dz == -7 || dz == 11;
                    level.setBlock(center.offset(dx, -1, dz), (dx % 5 == 0 && dz % 4 == 0 ? Blocks.SEA_LANTERN : Blocks.STONE).defaultBlockState(), 2);
                    for (int dy = 0; dy <= 5; dy++) level.setBlock(center.offset(dx, dy, dz),
                            (wall ? Blocks.STONE : Blocks.WATER).defaultBlockState(), 2);
                }
                for (int dx = -6; dx <= 6; dx++) for (int dz = -1; dz <= 10; dz++) {
                    if (Math.floorMod(dx * 3 + dz, 4) != 1) continue;
                    int top = 1 + Math.floorMod(dx + dz, 4);
                    for (int dy = 0; dy <= top; dy++) level.setBlock(center.offset(dx, dy, dz),
                            (dy == top ? Blocks.KELP : Blocks.KELP_PLANT).defaultBlockState(), 2);
                }
                eye = new Vec3(x + .5, y + 2.5, z - 4.5);
            } else if (water) {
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
