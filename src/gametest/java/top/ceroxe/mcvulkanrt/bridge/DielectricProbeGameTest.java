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
    // A torch silhouette may cross the probe once. Repeated large direction reversals
    // along a one-way camera sweep expose grid-phase aliasing on the same edge.
    private static final float DYED_FLASH_STEP = 12 / 255f;

    private DielectricProbeGameTest() {}

    public static void run(ClientGameTestContext context, String scene) {
        if (!List.of("clear", "dyed", "pane", "ice", "honey", "slime").contains(scene))
            throw new AssertionError("Unknown probe scene: " + scene);
        if (!DielectricProbe.ENABLED || !top.ceroxe.mcvulkanrt.RenderSettings.DIELECTRIC_RADIANCE.enabled()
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
                    client.options.renderDistance().set(Integer.getInteger("mcvulkanrt.benchmarkRenderDistance", 12));
                    client.options.setCameraType(CameraType.FIRST_PERSON);
                    client.options.fov().set(70);
                    client.options.fovEffectScale().set(0.0);
                    client.options.bobView().set(false);
                    client.options.improvedTransparency().set(false);
                    client.options.pauseOnLostFocus = false;
                });
                var fixture = place(world, scene);

                world.getConnection().waitForChunksRender(false, WAIT_TICKS);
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
            DielectricProbe.clearMotionTarget();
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
        boolean dyed = scene.equals("dyed");
        float[] previous = null;
        float[] previousStep = new float[3];
        int[] alternatingSteps = new int[3];
        float maxDyedReversal = 0;
        try {
            for (int pose = 0; pose < 29; pose++) {
                int step = pose;
                int motion = pose < 4 || pose >= 25 ? 0 : pose <= 14 ? pose - 3 : 24 - pose;
                String phase = (pose < 4 ? "parked" : pose < 25 ? "sweep" : "settled") + "-" + pose;
                int before = context.computeOnClient(client -> {
                    var player = client.player;
                    player.setYRot(initialYaw + .32f * motion);
                    player.setXRot(initialPitch - .07f * motion);
                    // Track the same world point while the camera translates; a stationary
                    // pixel can hide temporal instability behind a changing projection.
                    player.setPos(initialPosition.x + .015 * motion, initialPosition.y,
                            initialPosition.z - .025 * motion);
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
                if (completion.sequence() == 0 || !Float.valueOf(1).equals(completion.coverage()))
                    throw new AssertionError("Visible dielectric lost coverage at " + phase + ": " + completion);
                if (pose == 3 || pose == 14 || pose == 28) context.takeScreenshot(scene + "-motion-" + pose);
                float[] rgba = completion.finalRgba();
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
        MCVulkanRTClient.LOG.info("MC_DIELECTRIC_PROBE_MOTION_DONE scene={} frames={} unlitWorldFrames={} maxDyedReversal={}",
                scene, context.computeOnClient(client -> DielectricProbe.motionFrames()), missed, maxDyedReversal);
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
        boolean oblique = !scene.equals("clear") && !scene.equals("dyed");
        String testTime = "time set midnight";
        for (String command : List.of("gamerule minecraft:spawn_mobs false", "gamerule minecraft:advance_time false",
                "gamerule minecraft:advance_weather false", testTime,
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
            fixture[0] = new Fixture(center, eye);
            player.teleportTo(level, eye.x, eye.y - player.getEyeHeight(), eye.z, Set.of(), yaw,
                    0, true);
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
