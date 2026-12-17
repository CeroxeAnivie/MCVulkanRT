package top.ceroxe.mcvulkanrt;

import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.PrioritizeChunkUpdates;
import net.minecraft.client.gui.screens.worldselection.WorldCreationUiState;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.SectionMesh;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.lighting.ChunkSkyLightSources;
import top.ceroxe.mcvulkanrt.bridge.CompiledTerrain;
import top.ceroxe.mcvulkanrt.bridge.TerrainBridge;
import top.ceroxe.mcvulkanrt.bridge.TerrainMesh;
import top.ceroxe.mcvulkanrt.lighting.ClientBlockLights;
import top.ceroxe.mcvulkanrt.renderer.TerrainRenderer;
import top.ceroxe.mcvulkanrt.terrain.ChunkUpdateLatency;

public final class ChunkBuildGameTest {
    private static final BlockPos MARKER = new BlockPos(4, -59, 9);
    private static final BlockPos EMPTY_SECTION_MARKER = new BlockPos(4, -47, 9);
    private static final BlockPos BORDER_SOURCE = new BlockPos(15,-59,9);
    private static final BlockPos BORDER_RECEIVER = BORDER_SOURCE.east();
    private static final BlockPos BORDER_ROOF = BORDER_RECEIVER.above(50);
    private static final BlockPos RELOAD_MARKER = new BlockPos(8, -58, 9);
    private static int frame;
    private static DeadlineCheck deadlineCheck;

    static void run(ClientGameTestContext context) {
        if (FabricLoader.getInstance().isModLoaded("indium") || RenderSettings.FRAME_GENERATION.enabled())
            throw new AssertionError("Chunk build verification requires standalone terrain rendering and FG off");
        try (var world = context.worldBuilder().adjustSettings(creator -> {
            var flat = creator.getSettings().worldgenLoadContext().lookupOrThrow(Registries.WORLD_PRESET).getOrThrow(WorldPresets.FLAT);
            creator.setWorldType(new WorldCreationUiState.WorldTypeEntry(flat));
            creator.setSeed("20261025");
            creator.setGenerateStructures(false);
            creator.setAllowCommands(true);
        }).create()) {
            try {
                context.runOnClient(client -> {
                    client.options.renderDistance().set(Integer.getInteger("mcvulkanrt.benchmarkRenderDistance", 12));
                    client.options.prioritizeChunkUpdates().set(PrioritizeChunkUpdates.NEARBY);
                });
                world.getServer().runCommand("gamemode spectator @a");
                world.getServer().runCommand("tp @a 4.5 -56 2.5 0 25");
                world.getConnection().waitForChunksRender(false, 2400);
                var mode = RenderStatus.current().mode();
                if (mode != RenderStatus.Mode.DISABLED) throw new AssertionError("Start with -Pdisabled=true: " + mode);
                updateAndVerify(context, world, "stone", 1, ChunkUpdateLatency.DEFERRED);
                updateAndVerify(context, world, "copper_block", 2, ChunkUpdateLatency.IMMEDIATE);
                updateAndVerify(context, world, "iron_block", 1, ChunkUpdateLatency.SOON);

                command(context, "rt on");
                context.waitFor(client -> {
                    var status = RenderStatus.current();
                    if (status.mode() == RenderStatus.Mode.FALLBACK) throw new AssertionError(status);
                    return status.mode() == RenderStatus.Mode.ACTIVE;
                }, 4800);
                updateAndVerify(context, world, "gold_block", 2, ChunkUpdateLatency.SOON);
                updateAndVerify(context, world, "diamond_block", 0, ChunkUpdateLatency.IMMEDIATE);
                command(context, "chunkUpdateLatency soon");
                verifyDeadline(context, world, EMPTY_SECTION_MARKER, "stone", ChunkUpdateLatency.SOON, false);
                verifyDeadline(context, world, EMPTY_SECTION_MARKER, "air", ChunkUpdateLatency.SOON, true);
                verifyChunkRoundTrip(context,world);

                command(context, "rt off");
                context.waitFor(client -> RenderStatus.current().mode() == RenderStatus.Mode.DISABLED, 100);
                updateAndVerify(context, world, "emerald_block", 1, ChunkUpdateLatency.VANILLA);
                command(context, "chunkBuildThreads reset");
                command(context, "chunkUpdateLatency reset");
                command(context, "rt reset");
                MCVulkanRTClient.LOG.info("CHUNK_BUILD_SMOKE_PASS");
            } finally {
                world.getServer().runOnServer(server -> server.halt(false));
            }
        }
    }

    private static void verifyChunkRoundTrip(ClientGameTestContext context,TestSingleplayerContext world) {
        world.getServer().runCommand("setblock 15 -60 9 minecraft:stone");
        world.getServer().runCommand("setblock 15 -59 9 minecraft:torch");
        world.getServer().runCommand("setblock 16 -9 9 minecraft:stone");
        context.waitFor(ChunkBuildGameTest::hasBorderLight,600);
        context.runOnClient(c -> {
            if (!c.level.getBlockState(RELOAD_MARKER).isAir()) throw new AssertionError("Reload marker must initially be air");
        });

        world.getServer().runCommand("tp @a 244.5 -56 2.5 0 25");
        context.waitFor(c -> c.level.getChunkSource().hasChunk(15,0) && !c.level.getChunkSource().hasChunk(0,0),400);
        context.waitFor(c -> ClientBlockLights.index().level(15,-59,9)==0,200);
        world.getServer().runOnServer(server -> {
            var level = server.overworld();
            level.getChunkAt(RELOAD_MARKER);
            if (!level.setBlockAndUpdate(RELOAD_MARKER, Blocks.GOLD_BLOCK.defaultBlockState()))
                throw new AssertionError("Failed to update the absent column on the server");
        });
        context.runOnClient(c -> {
            if (c.level.getChunkSource().hasChunk(0, 0)) throw new AssertionError("Column already visible before return");
        });
        world.getServer().runCommand("tp @a 4.5 -56 2.5 0 25");
        context.waitFor(ChunkBuildGameTest::hasBorderLight,1200);
        world.getConnection().waitForChunksRender(false,1200);
        context.runOnClient(c -> {
            if (!c.level.getBlockState(RELOAD_MARKER).is(Blocks.GOLD_BLOCK))
                throw new AssertionError("Updated server block missing after return");
            for(int chunkX=0;chunkX<=1;chunkX++) {
                var chunk=c.level.getChunk(chunkX,0);
                var expected=new ChunkSkyLightSources(chunk);
                expected.fillFrom(chunk);
                var actual=chunk.getSkyLightSources();
                for(int z=0;z<16;z++)for(int x=0;x<16;x++) {
                    int want=expected.getLowestSourceY(x,z),seen=actual.getLowestSourceY(x,z);
                    if(want!=seen)throw new AssertionError("Sky edge after reload at "+chunkX+" / "+x+","+z+": "+seen+" != "+want);
                }
            }
        });
        MCVulkanRTClient.LOG.info("LOCAL_CHUNK_ROUND_TRIP_PASS skyColumns=512 blockLight=13 reloadedMarker=gold_block");
    }

    private static boolean hasBorderLight(Minecraft client) {
        return client.level.getChunkSource().hasChunk(0,0) && client.level.getChunkSource().hasChunk(1,0)
                && client.level.getBlockState(BORDER_SOURCE).is(Blocks.TORCH)
                && client.level.getBlockState(BORDER_ROOF).is(Blocks.STONE)
                && client.level.getBrightness(LightLayer.BLOCK,BORDER_RECEIVER)==13
                && ClientBlockLights.index().level(15,-59,9)==14;
    }

    private static void updateAndVerify(ClientGameTestContext context, TestSingleplayerContext world, String block,
                                        int threads, ChunkUpdateLatency latency) {
        var mode = RenderStatus.current().mode();
        command(context, "chunkBuildThreads " + threads);
        command(context, "chunkUpdateLatency " + latency.key());
        if (RenderSettings.CHUNK_BUILD_THREADS.value() != threads || RenderSettings.chunkUpdateLatency() != latency)
            throw new AssertionError("Chunk build commands did not apply");
        var before = context.computeOnClient(ChunkBuildGameTest::terrainMesh);
        if (before == null) throw new AssertionError("Missing initial opaque terrain mesh");
        var expectedBlock = BuiltInRegistries.BLOCK.getValue(Identifier.withDefaultNamespace(block));
        if (latency.hasFrameDeadline()) verifyDeadline(context, world, MARKER, block, latency, false);
        else world.getServer().runCommand("setblock 4 -59 9 minecraft:" + block);
        context.waitFor(client -> {
            var mesh = terrainMesh(client);
            return client.level.getBlockState(MARKER).is(expectedBlock) && mesh != null && mesh != before
                    && mesh.maxY >= MARKER.getY() - (MARKER.getY() & ~15) + 1;
        }, 600);
        if (mode == RenderStatus.Mode.ACTIVE) {
            long delivered = TerrainRenderer.deliveredFrames();
            context.waitFor(client -> {
                var frame = TerrainBridge.snapshot();
                var mesh = terrainMesh(client);
                return RenderStatus.current().mode() == RenderStatus.Mode.ACTIVE
                        && TerrainRenderer.deliveredFrames() > delivered && mesh != null && mesh != before
                        && frame != null && frame.complete() && frame.sections().stream().anyMatch(section -> section.mesh() == mesh);
            }, 600);
        }
        MCVulkanRTClient.LOG.info("CHUNK_BUILD_UPDATE_PASS mode={} threads={} latency={} block={}",
                mode, threads, latency.key(), block);
    }

    private static void verifyDeadline(ClientGameTestContext context, TestSingleplayerContext world,
                                       BlockPos pos, String block, ChunkUpdateLatency latency, boolean empty) {
        context.runOnClient(client -> {
            if (RenderSettings.chunkUpdateLatency() != latency) throw new AssertionError("Expected chunk latency " + latency);
            deadlineCheck = new DeadlineCheck(pos, sectionMesh(client, pos),
                    BuiltInRegistries.BLOCK.getValue(Identifier.withDefaultNamespace(block)), latency, empty);
        });
        world.getServer().runCommand("setblock %d %d %d minecraft:%s".formatted(pos.getX(), pos.getY(), pos.getZ(), block));
        context.waitFor(client -> deadlineCheck.visible, 600);
        context.runOnClient(client -> deadlineCheck = null);
    }

    public static void beginRenderFrame() { frame++; }

    public static void inspectBuildInput(long node) {
        var check = deadlineCheck;
        if (check != null && check.scheduled < 0 && SectionPos.asLong(check.pos) == node
                && Minecraft.getInstance().level.getBlockState(check.pos).is(check.block)) check.scheduled = frame;
    }

    public static void inspectDrawSelection() {
        var check = deadlineCheck;
        if (check == null || check.visible || check.scheduled < 0) return;
        var client = Minecraft.getInstance();
        var mesh = sectionMesh(client, check.pos);
        boolean published = mesh != null && mesh != check.previous && (check.empty
                ? mesh.isEmpty(ChunkSectionLayer.SOLID) : terrainMesh(client, check.pos) != null);
        int elapsed = frame - check.scheduled;
        int expected = check.latency == ChunkUpdateLatency.IMMEDIATE ? 0 : 1;
        if (published != (elapsed >= expected)) {
            throw new AssertionError("Chunk mesh publication latency=" + check.latency + " expected=" + expected
                    + " frames elapsed=" + elapsed + " published=" + published + " pos=" + check.pos);
        }
        if (published) {
            check.visible = true;
            MCVulkanRTClient.LOG.info("CHUNK_BUILD_DEADLINE_PASS mode={} latency={} frames={} empty={}",
                    RenderStatus.current().mode(), check.latency.key(), elapsed, check.empty);
        }
    }

    private static SectionMesh sectionMesh(Minecraft client, BlockPos pos) {
        var section = client.levelRenderer.viewArea().getRenderSectionAt(pos);
        return section == null ? null : section.getSectionMesh();
    }

    private static TerrainMesh terrainMesh(Minecraft client) {
        return terrainMesh(client, MARKER);
    }

    private static TerrainMesh terrainMesh(Minecraft client, BlockPos pos) {
        var renderer = client.levelRenderer;
        var section = renderer.viewArea().getRenderSectionAt(pos);
        if (section == null) return null;
        var dispatcher = renderer.sectionRenderDispatcher();
        dispatcher.lock();
        try {
            var mesh = section.getSectionMesh();
            if (mesh instanceof CompiledTerrain compiled && compiled.mcvulkanrt$complete()
                    && dispatcher.getRenderSectionSlice(mesh, ChunkSectionLayer.SOLID) != null)
                return compiled.mcvulkanrt$mesh(ChunkSectionLayer.SOLID);
            return null;
        } finally {
            dispatcher.unlock();
        }
    }

    private static void command(ClientGameTestContext context, String command) {
        context.runOnClient(client -> client.getConnection().sendCommand("mcvulkanrt " + command));
    }

    private static final class DeadlineCheck {
        private final BlockPos pos;
        private final SectionMesh previous;
        private final Block block;
        private final ChunkUpdateLatency latency;
        private final boolean empty;
        private int scheduled = -1;
        private boolean visible;

        DeadlineCheck(BlockPos pos, SectionMesh previous, Block block, ChunkUpdateLatency latency, boolean empty) {
            this.pos = pos;
            this.previous = previous;
            this.block = block;
            this.latency = latency;
            this.empty = empty;
        }
    }
}
