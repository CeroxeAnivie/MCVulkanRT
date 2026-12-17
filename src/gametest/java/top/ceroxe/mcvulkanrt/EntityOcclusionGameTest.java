package top.ceroxe.mcvulkanrt;

import java.util.List;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.worldselection.WorldCreationUiState;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.Registries;
import net.minecraft.client.renderer.chunk.CompiledSectionMesh;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.monster.Blaze;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import top.ceroxe.mcvulkanrt.lighting.ClientDynamicLights;
import top.ceroxe.mcvulkanrt.lighting.EntityLightStates;
import top.ceroxe.mcvulkanrt.renderer.TerrainRenderer;
import top.ceroxe.mcvulkanrt.terrain.TerrainVisibility;

final class EntityOcclusionGameTest {
    private static final BlockPos FRONT_WALL = new BlockPos(8, -56, 15);

    static void run(ClientGameTestContext context) {
        if (FabricLoader.getInstance().isModLoaded("indium") || RenderSettings.FRAME_GENERATION.enabled())
            throw new AssertionError("Entity occlusion requires standalone terrain rendering and FG off");
        try (var world = context.worldBuilder().adjustSettings(creator -> {
            var flat = creator.getSettings().worldgenLoadContext().lookupOrThrow(Registries.WORLD_PRESET).getOrThrow(WorldPresets.FLAT);
            creator.setWorldType(new WorldCreationUiState.WorldTypeEntry(flat));
            creator.setGenerateStructures(false);
            creator.setAllowCommands(true);
        }).create()) {
            try {
                context.runOnClient(client -> client.options.renderDistance().set(Integer.getInteger("mcvulkanrt.benchmarkRenderDistance", 12)));
                var server = world.getServer();
                server.runCommand("gamemode spectator @a");
                server.runCommand("tp @a 8.5 -56 -7.5 0 0");
                context.waitFor(client -> client.player.getZ() == -7.5, 600);
                world.getConnection().waitForChunksRender(false, 2400);
                server.runCommand("difficulty normal");
                server.runCommand("setblock 8 -58 24 minecraft:stone");
                server.runCommand("summon minecraft:blaze 8.5 -55.5 24.5 {NoAI:1b,NoGravity:1b,PersistenceRequired:1b}");
                awaitRaster(context, true);

                // The interior section sits on the world floor and has five solid neighbors.
                for (var wall : List.of("-16 -64 16 -1 -49 31", "16 -64 16 31 -49 31",
                        "0 -48 16 15 -33 31", "0 -64 0 15 -49 15", "0 -64 32 15 -49 47")) {
                    server.runCommand("fill " + wall + " minecraft:stone");
                }
                context.waitFor(client -> client.level.getBlockState(FRONT_WALL).is(Blocks.STONE), 600);
                world.getConnection().waitForChunksRender(false, 2400);
                context.waitFor(client -> {
                    var mesh = client.levelRenderer.viewArea().getRenderSectionAt(FRONT_WALL).getSectionMesh();
                    return mesh != CompiledSectionMesh.UNCOMPILED && !mesh.facesCanSeeEachother(Direction.NORTH, Direction.SOUTH);
                }, 200);
                context.runOnClient(client -> client.levelRenderer.sectionOcclusionGraph().invalidate());
                if (RenderStatus.current().mode() != RenderStatus.Mode.DISABLED) throw new AssertionError("Start with RT off");
                compareOcclusion(context);

                command(context, "rt on");
                context.waitFor(client -> {
                    var status = RenderStatus.current();
                    if (status.mode() == RenderStatus.Mode.FALLBACK) throw new AssertionError(status);
                    return status.mode() == RenderStatus.Mode.ACTIVE;
                }, 4800);
                compareOcclusion(context);
                long delivered = TerrainRenderer.deliveredFrames();
                context.waitFor(client -> RenderStatus.current().mode() == RenderStatus.Mode.ACTIVE
                        && TerrainRenderer.deliveredFrames() > delivered && ClientDynamicLights.entitySources() > 0, 600);

                server.runCommand("fill 0 -60 0 15 -49 15 minecraft:air replace minecraft:stone");
                awaitRaster(context, true);
                command(context, "entityOcclusion reset");
                command(context, "rt reset");
                MCVulkanRTClient.LOG.info("ENTITY_OCCLUSION_SMOKE_PASS");
            } finally {
                world.getServer().runOnServer(server -> server.halt(false));
            }
        }
    }

    private static void compareOcclusion(ClientGameTestContext context) {
        command(context, "entityOcclusion off");
        awaitRaster(context, true);
        command(context, "entityOcclusion on");
        awaitRaster(context, false);
        MCVulkanRTClient.LOG.info("ENTITY_OCCLUSION_RASTER_PASS mode={}", RenderStatus.current().mode());
    }

    private static void awaitRaster(ClientGameTestContext context, boolean visible) {
        try {
            context.waitFor(client -> {
                var entity = subject(client);
                return entity != null && EntityLightStates.nativeVisible(entity) == visible;
            }, 200);
        } catch (AssertionError failure) {
            context.runOnClient(client -> {
                var entity = subject(client);
                var renderer = client.levelRenderer;
                var graph = renderer.sectionOcclusionGraph();
                var camera = client.gameRenderer.mainCamera().position();
                var section = entity == null ? null : renderer.viewArea().getRenderSectionAt(entity.blockPosition());
                MCVulkanRTClient.LOG.error("Entity occlusion fixture did not reach visible={}: entity={}, camera={}, smartCull={}, graphReady={}, sectionReachable={}",
                        visible, entity, camera, client.smartCull,
                        ((TerrainVisibility) graph).mcvulkanrt$matchesCamera(camera.x, camera.y, camera.z),
                        section != null && graph.getNode(section) != null);
            });
            throw failure;
        }
    }

    private static Entity subject(Minecraft client) {
        for (var entity : client.level.entitiesForRendering()) {
            if (entity instanceof Blaze) return entity;
        }
        return null;
    }

    private static void command(ClientGameTestContext context, String command) {
        context.runOnClient(client -> client.getConnection().sendCommand("mcvulkanrt " + command));
    }
}
