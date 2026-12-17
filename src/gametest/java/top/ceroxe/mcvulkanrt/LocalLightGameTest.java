package top.ceroxe.mcvulkanrt;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Set;
import javax.imageio.ImageIO;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.gui.screens.worldselection.WorldCreationUiState;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import top.ceroxe.mcvulkanrt.lighting.ClientBlockLights;
import top.ceroxe.mcvulkanrt.bridge.TerrainBridge;
import top.ceroxe.mcvulkanrt.renderer.TerrainRenderer;

/** A night-time enclosed room isolates local-light occlusion from sunlight. */
final class LocalLightGameTest {
    static void run(ClientGameTestContext context) {
        context.runOnClient(client -> {
            client.options.enableVsync().set(false); client.options.framerateLimit().set(260);
            client.options.renderDistance().set(Integer.getInteger("mcvulkanrt.benchmarkRenderDistance", 12)); client.options.simulationDistance().set(5);
            client.options.vignette().set(false); client.options.cloudStatus().set(net.minecraft.client.CloudStatus.OFF);
            client.options.chatVisibility().set(net.minecraft.world.entity.player.ChatVisiblity.HIDDEN);
        });
        try (var world = context.worldBuilder().adjustSettings(creator -> {
            var preset = creator.getSettings().worldgenLoadContext().lookupOrThrow(Registries.WORLD_PRESET).getOrThrow(WorldPresets.FLAT);
            creator.setWorldType(new WorldCreationUiState.WorldTypeEntry(preset)); creator.setSeed("20261026");
        }).create()) {
            int[] origin = new int[3];
            try {
                world.getServer().runOnServer(server -> {
                    var source = server.createCommandSourceStack();
                    for (String command : new String[]{"time set midnight", "gamerule minecraft:advance_time false", "gamerule minecraft:advance_weather false", "weather clear", "gamemode spectator @a"}) {
                        server.getCommands().performPrefixedCommand(source, command);
                    }
                    var player = server.getPlayerList().getPlayers().getFirst(); var level = server.overworld();
                    int x = player.blockPosition().getX(), z = player.blockPosition().getZ();
                    int y = level.getHeight(Heightmap.Types.WORLD_SURFACE, x, z);
                    origin[0] = x; origin[1] = y; origin[2] = z;
                    for (int dx = 0; dx <= 20; dx++) for (int dz = 0; dz <= 20; dz++) {
                        level.setBlockAndUpdate(new BlockPos(x + dx, y - 1, z + dz), Blocks.STONE.defaultBlockState());
                        level.setBlockAndUpdate(new BlockPos(x + dx, y + 7, z + dz), Blocks.STONE.defaultBlockState());
                    }
                    for (int h = 0; h < 7; h++) for (int a = 0; a <= 20; a++) {
                        for (BlockPos p : new BlockPos[]{new BlockPos(x, y + h, z + a), new BlockPos(x + 20, y + h, z + a),
                                new BlockPos(x + a, y + h, z), new BlockPos(x + a, y + h, z + 20)}) {
                            level.setBlockAndUpdate(p, Blocks.STONE.defaultBlockState());
                        }
                    }
                    for (int h = 0; h < 3; h++) for (int dz = 9; dz <= 11; dz++) {
                        level.setBlockAndUpdate(new BlockPos(x + 8, y + h, z + dz), Blocks.STONE.defaultBlockState());
                    }
                    for (int h = 0; h < 3; h++) level.setBlockAndUpdate(new BlockPos(x + 6, y + h, z + 10), Blocks.STONE.defaultBlockState());
                    player.teleportTo(level, x + 12.5, y + 3.5, z + 2.5, Set.of(), 0, 24, true);
                });
                world.getConnection().waitForChunksRender();
                context.runOnClient(client -> { client.player.setYRot(0); client.player.setXRot(24); });
                context.waitFor(client -> ClientBlockLights.pendingChunks() == 0 && TerrainBridge.environment().sunIntensity() == 0, 600);
                int x = origin[0] + 6, y = origin[1] + 3, z = origin[2] + 10;
                BlockPos emitter = new BlockPos(x, y, z);
                BlockState[] states = {Blocks.TORCH.defaultBlockState(), Blocks.GLOWSTONE.defaultBlockState(), Blocks.LAVA.defaultBlockState()};
                String[] names = {"torch", "glowstone", "lava"};
                for (int i = 0; i < states.length; i++) {
                    var state = states[i];
                    // Contain lava so its state remains stable and does not alter the test geometry.
                    world.getServer().runOnServer(server -> {
                        var level = server.overworld();
                        for (BlockPos side : new BlockPos[]{emitter.north(), emitter.south(), emitter.east(), emitter.west()}) {
                            level.setBlockAndUpdate(side, Blocks.AIR.defaultBlockState());
                        }
                        if (state.is(Blocks.LAVA)) for (BlockPos side : new BlockPos[]{emitter.north(), emitter.south(), emitter.east(), emitter.west()}) {
                            level.setBlockAndUpdate(side, Blocks.GLASS.defaultBlockState());
                        }
                        level.setBlockAndUpdate(emitter, state);
                    });
                    context.waitFor(client -> ClientBlockLights.index().level(x, y, z) == state.getLightEmission(), 200);
                    context.waitTicks(80);
                    context.runOnClient(client -> {
                        var terrain = TerrainBridge.snapshot();
                        int lit = 0, maximum = 0;
                        for (var section : terrain.sections()) {
                            var vertices = section.mesh().vertices();
                            for (int v = 0; v < section.mesh().vertexCount; v++) {
                                int light = Short.toUnsignedInt(vertices.getShort(v * 28 + 24));
                                if (light != 0) lit++;
                                maximum = Math.max(maximum, light);
                            }
                        }
                        MCVulkanRTClient.LOG.info("LOCAL_LIGHT_INPUT: sources={}, lightmappedVertices={}, maxBlockUv={}, snapshotComplete={}",
                                ClientBlockLights.index().sourceCount(), lit, maximum, terrain.complete());
                    });
                    System.setProperty("mcvulkanrt.localLightsDisabled", "true"); waitFrames(context);
                    Path nativeImage = context.takeScreenshot("v3-" + names[i] + "-native-lighting");
                    System.clearProperty("mcvulkanrt.localLightsDisabled"); waitFrames(context);
                    Path tracedImage = context.takeScreenshot("v3-" + names[i] + "-rt-occlusion");
                    compare(nativeImage, tracedImage, names[i]);
                    MCVulkanRTClient.LOG.info("LOCAL_LIGHT_SOURCE_OK: type={}, level={}, captured={}, pending={}", names[i],
                            state.getLightEmission(), ClientBlockLights.index().sourceCount(), ClientBlockLights.pendingChunks());
                    if (i == 0 && Boolean.getBoolean("mcvulkanrt.torchSupportCheck")) {
                        checkTorchSupport(context, world, emitter, nativeImage, tracedImage);
                        break;
                    }
                }
                world.getServer().runOnServer(server -> {
                    var level = server.overworld();
                    level.setBlockAndUpdate(emitter, Blocks.REDSTONE_LAMP.defaultBlockState());
                    level.setBlockAndUpdate(emitter.below(), Blocks.REDSTONE_BLOCK.defaultBlockState());
                });
                context.waitFor(client -> ClientBlockLights.index().level(x, y, z) == 15, 200);
                world.getServer().runOnServer(server -> server.overworld().setBlockAndUpdate(emitter.below(), Blocks.STONE.defaultBlockState()));
                context.waitFor(client -> ClientBlockLights.index().level(x, y, z) == 0, 200);
                world.getServer().runOnServer(server -> server.overworld().setBlockAndUpdate(emitter, Blocks.AIR.defaultBlockState()));
                context.waitFor(client -> ClientBlockLights.index().sourceCount() == 0, 200);
                MCVulkanRTClient.LOG.info("LOCAL_LIGHT_DYNAMIC_OK: powered lamp on/off and source removal captured; night-time hardware occlusion verified");
            } finally {
                System.clearProperty("mcvulkanrt.localLightsDisabled");
                world.getServer().runOnServer(server -> server.halt(false));
            }
        }
        context.waitFor(client -> ClientBlockLights.index().sourceCount() == 0 && ClientBlockLights.pendingChunks() == 0, 100);
    }

    private static void waitFrames(ClientGameTestContext context) {
        long before = TerrainRenderer.deliveredFrames();
        long tracedBefore = TerrainRenderer.tracedFrames();
        context.waitFor(client -> {
            if (RenderStatus.current().mode() == RenderStatus.Mode.FALLBACK) throw new AssertionError(RenderStatus.current());
            return TerrainRenderer.deliveredFrames() >= before + 8 && TerrainRenderer.tracedFrames() > tracedBefore;
        }, 600);
    }

    private static void checkTorchSupport(ClientGameTestContext context, TestSingleplayerContext world,
            BlockPos emitter, Path stoneNative, Path stoneRt) {
        world.getServer().runOnServer(server -> {
            for (int below = 1; below <= 3; below++) server.overworld().setBlockAndUpdate(
                    emitter.below(below), Blocks.GLASS.defaultBlockState());
        });
        world.getConnection().waitForChunksRender();
        context.waitTicks(80);
        context.waitFor(client -> ClientBlockLights.index().level(emitter.getX(), emitter.getY(), emitter.getZ()) == 14, 200);
        System.setProperty("mcvulkanrt.localLightsDisabled", "true"); waitFrames(context);
        Path glassNative = context.takeScreenshot("torch-glass-support-native");
        System.clearProperty("mcvulkanrt.localLightsDisabled"); waitFrames(context);
        Path glassRt = context.takeScreenshot("torch-glass-support-rt");
        compare(glassNative, glassRt, "torch-with-glass-support");
        try {
            var sn = ImageIO.read(stoneNative.toFile()); var sr = ImageIO.read(stoneRt.toFile());
            var gn = ImageIO.read(glassNative.toFile()); var gr = ImageIO.read(glassRt.toFile());
            long lifted = 0, retained = 0;
            for (int y = sn.getHeight() * 2 / 3; y < sn.getHeight() - 20; y++) {
                for (int x = sn.getWidth() / 2; x < sn.getWidth() - 20; x++) {
                    int nativeDelta = 0, stoneShadow = 0, glassShadow = 0;
                    for (int shift = 0; shift <= 16; shift += 8) {
                        int a = (sn.getRGB(x,y) >>> shift) & 255, b = (gn.getRGB(x,y) >>> shift) & 255;
                        nativeDelta = Math.max(nativeDelta, Math.abs(a-b));
                        stoneShadow = Math.max(stoneShadow, a - ((sr.getRGB(x,y) >>> shift) & 255));
                        glassShadow = Math.max(glassShadow, b - ((gr.getRGB(x,y) >>> shift) & 255));
                    }
                    // Floor only, below the support; reject pixels changed by native light propagation.
                    if (nativeDelta > 4 || stoneShadow < 10) continue;
                    if (glassShadow <= 4) lifted++;
                    else if (Math.abs(glassShadow - stoneShadow) <= 4) retained++;
                }
            }
            if (lifted < 100) throw new AssertionError("Support removal did not lift enough floor shadow pixels: " + lifted);
            MCVulkanRTClient.LOG.info("TORCH_SUPPORT_CAUSALITY_OK: emitter={}, unchangedEmission=14, liftedFloorShadowPixels={}, retainedFloorShadowPixels={}, stone={}, glass={}",
                    emitter, lifted, retained, stoneRt, glassRt);
        } catch (IOException failure) { throw new IllegalStateException(failure); }
        long tracesBeforeRestore = TerrainRenderer.tracedFrames();
        world.getServer().runOnServer(server -> {
            for (int below = 1; below <= 3; below++) server.overworld().setBlockAndUpdate(
                    emitter.below(below), Blocks.STONE.defaultBlockState());
        });
        world.getConnection().waitForChunksRender(); context.waitTicks(60);
        // The geometry change may already have traced during chunk convergence. A stable
        // camera then reuses that exact mask; requiring another trace would falsely time out.
        context.waitFor(client -> RenderStatus.current().mode() == RenderStatus.Mode.ACTIVE
                && TerrainRenderer.tracedFrames() > tracesBeforeRestore, 600);
        context.takeScreenshot("torch-stone-support-restored-rt");
    }

    private static void compare(Path before, Path after, String name) {
        try {
            var a = ImageIO.read(before.toFile()); var b = ImageIO.read(after.toFile());
            long dark = 0, bright = 0;
            for (int y = 180; y < a.getHeight() - 20; y++) for (int x = 20; x < a.getWidth() - 20; x++) {
                int pa = a.getRGB(x, y), pb = b.getRGB(x, y), decrease = 0, increase = 0;
                for (int shift = 0; shift <= 16; shift += 8) {
                    int delta = ((pb >>> shift) & 255) - ((pa >>> shift) & 255);
                    decrease = Math.max(decrease, -delta); increase = Math.max(increase, delta);
                }
                if (decrease > 6) dark++;
                if (increase > 6) bright++;
            }
            if (dark < 100) throw new AssertionError("No visible local-light shadow for " + name + ": " + dark);
            if (bright > dark / 4) throw new AssertionError("Unstable scene/lightmap in " + name + " comparison: dark=" + dark + ", bright=" + bright);
            MCVulkanRTClient.LOG.info("LOCAL_LIGHT_PIXELS_OK: {}, darkened={}, brightened={}, sunIntensity=0", name, dark, bright);
        } catch (IOException failure) { throw new IllegalStateException(failure); }
    }
}
