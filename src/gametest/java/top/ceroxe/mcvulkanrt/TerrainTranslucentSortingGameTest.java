package top.ceroxe.mcvulkanrt;

import com.mojang.blaze3d.opengl.GlBuffer;
import com.mojang.blaze3d.vertex.BufferBuilder;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicReference;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.worldselection.WorldCreationUiState;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.CompiledSectionMesh;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import org.lwjgl.opengl.GL45;
import org.lwjgl.system.MemoryStack;
import top.ceroxe.mcvulkanrt.bridge.CompiledTerrain;
import top.ceroxe.mcvulkanrt.bridge.BlockAtlas;
import top.ceroxe.mcvulkanrt.renderer.TerrainRenderer;
import top.ceroxe.mcvulkanrt.terrain.TerrainTranslucency;

public final class TerrainTranslucentSortingGameTest {
    private static final BlockPos GLASS = new BlockPos(8, -55, 6);
    private static final BlockPos ORIGIN = new BlockPos(0, -64, 0);
    private static final int ORIGINAL_QUADS = 14;
    private static final AtomicReference<Upload> LAST_UPLOAD = new AtomicReference<>();
    private static volatile boolean armed;

    private record Upload(CompiledSectionMesh mesh, byte[] indices, boolean initial) {}

    static void run(ClientGameTestContext context) {
        if (FabricLoader.getInstance().isModLoaded("indium") || FabricLoader.getInstance().isModLoaded("iris")
                || RenderSettings.FRAME_GENERATION.enabled()) throw new AssertionError("Start with FG off and only MCVulkanRT");
        try (var world = context.worldBuilder().adjustSettings(creator -> {
            var flat = creator.getSettings().worldgenLoadContext().lookupOrThrow(Registries.WORLD_PRESET)
                    .getOrThrow(WorldPresets.FLAT);
            creator.setWorldType(new WorldCreationUiState.WorldTypeEntry(flat));
            creator.setGenerateStructures(false);
            creator.setAllowCommands(true);
        }).create()) {
            try {
                context.runOnClient(client -> client.options.renderDistance().set(Integer.getInteger("mcvulkanrt.benchmarkRenderDistance", 12)));
                world.getServer().runCommand("gamemode spectator @a");
                move(context, world, 2.5, 0);
                command(context, "terrainTranslucentSorting on");
                context.waitFor(client -> RenderSettings.TERRAIN_TRANSLUCENT_SORTING.enabled(), 200);
                armed = true;
                world.getServer().runOnServer(server -> {
                    var level = server.overworld();
                    level.setBlockAndUpdate(GLASS, Blocks.STAINED_GLASS.pick(DyeColor.RED).defaultBlockState());
                    level.setBlockAndUpdate(GLASS.offset(0, 0, 4), Blocks.STAINED_GLASS.pick(DyeColor.BLUE).defaultBlockState());
                });
                if (RenderStatus.current().mode() != RenderStatus.Mode.DISABLED) throw new AssertionError("Start with RT off");
                var initial = awaitOrder(context, null, true, true, false);
                assertSplit(initial, true);
                compare(context, world);

                command(context, "rt on");
                context.waitFor(client -> {
                    var status = RenderStatus.current();
                    if (status.mode() == RenderStatus.Mode.FALLBACK) throw new AssertionError(status);
                    return status.mode() == RenderStatus.Mode.ACTIVE;
                }, 4800);
                long delivered = TerrainRenderer.deliveredFrames();
                compare(context, world);
                context.waitFor(client -> RenderStatus.current().mode() == RenderStatus.Mode.ACTIVE
                        && TerrainRenderer.deliveredFrames() > delivered, 600);
                if (initial.mesh != LAST_UPLOAD.get().mesh) throw new AssertionError("Camera moves or toggles rebuilt the fixture");
                command(context, "terrainTranslucentSorting reset");
                command(context, "rt reset");
                MCVulkanRTClient.LOG.info("TERRAIN_TRANSLUCENT_SORTING_SMOKE_PASS");
            } finally {
                armed = false;
                LAST_UPLOAD.set(null);
                world.getServer().runOnServer(server -> server.halt(false));
            }
        }
    }

    private static void compare(ClientGameTestContext context, TestSingleplayerContext world) {
        var previous = LAST_UPLOAD.get();
        move(context, world, 13.5, 180);
        var far = awaitOrder(context, previous, false, true, true);
        move(context, world, 2.5, 0);
        var near = awaitOrder(context, far, false, true, true);
        assertSplit(near, true);
        command(context, "terrainTranslucentSorting off");
        var vanilla = awaitOrder(context, near, false, false, false);
        assertSplit(vanilla, false);
        command(context, "terrainTranslucentSorting on");
        awaitOrder(context, vanilla, false, true, false);
        MCVulkanRTClient.LOG.info("TERRAIN_TRANSLUCENT_INDEX_PASS mode={}", RenderStatus.current().mode());
    }

    private static void assertSplit(Upload upload, boolean enabled) {
        var indices = ByteBuffer.wrap(upload.indices).order(ByteOrder.nativeOrder());
        int activeOriginals = 0;
        int newFaces = 0;
        for (int offset = 0; offset < indices.capacity(); offset += 6 * Short.BYTES) {
            if (Short.toUnsignedInt(indices.getShort(offset)) / 4 < ORIGINAL_QUADS) activeOriginals++;
            else newFaces++;
        }
        if (newFaces < 2 || (enabled ? activeOriginals >= ORIGINAL_QUADS : activeOriginals != ORIGINAL_QUADS)) {
            throw new AssertionError("Wrong split index list: enabled=" + enabled + ", originals=" + activeOriginals + ", extra=" + newFaces);
        }
        var rayMesh = ((CompiledTerrain)(Object)upload.mesh).mcvulkanrt$meshIndex()[ChunkSectionLayer.TRANSLUCENT.ordinal()];
        if (rayMesh == null || rayMesh.vertexCount > ORIGINAL_QUADS * 4) throw new AssertionError("Split geometry leaked into RT scene");
    }

    private static Upload awaitOrder(ClientGameTestContext context, Upload previous, boolean initial, boolean enabled, boolean changed) {
        var observed = new Upload[1];
        context.waitFor(client -> {
            var upload = LAST_UPLOAD.get();
            if (upload == null || upload == previous || upload.initial != initial
                    || RenderSettings.TERRAIN_TRANSLUCENT_SORTING.enabled() != enabled
                    || (changed && Arrays.equals(previous.indices, upload.indices))) return false;
            var section = client.levelRenderer.viewArea().getRenderSectionAt(GLASS);
            if (section == null || section.getSectionMesh() != upload.mesh) return false;
            var camera = client.gameRenderer.mainCamera().position();
            var sorter = TerrainTranslucency.Camera.at(camera, ORIGIN.getX(), ORIGIN.getY(), ORIGIN.getZ());
            var expected = ByteBuffer.allocate(upload.indices.length).order(ByteOrder.nativeOrder());
            upload.mesh.getTransparencyState().writeSortedIndexBuffer(expected, sorter);
            if (!Arrays.equals(upload.indices, expected.array())) return false;
            var buffers = client.levelRenderer.sectionRenderDispatcher().getRenderSectionSlice(upload.mesh, ChunkSectionLayer.TRANSLUCENT);
            if (buffers == null || !(buffers.indexBuffer() instanceof GlBuffer buffer)) return false;
            try (var stack = MemoryStack.stackPush()) {
                var actual = stack.malloc(upload.indices.length);
                GL45.glGetNamedBufferSubData(buffer.handle(), buffers.indexBufferOffset(), actual);
                if (!actual.equals(ByteBuffer.wrap(upload.indices))) return false;
            }
            observed[0] = upload;
            return true;
        }, 600);
        return observed[0];
    }

    private static void command(ClientGameTestContext context, String command) {
        context.runOnClient(client -> client.getConnection().sendCommand("mcvulkanrt " + command));
    }

    private static void move(ClientGameTestContext context, TestSingleplayerContext world, double z, int yaw) {
        world.getServer().runCommand("tp @a 8.5 -56 " + z + " " + yaw + " 0");
        context.waitFor(client -> client.player.getZ() == z && client.gameRenderer.mainCamera().position().z == z, 600);
    }

    public static void capture(BlockPos origin, CompiledSectionMesh mesh, ByteBuffer indices, boolean initial) {
        if (!armed || !ORIGIN.equals(origin)) return;
        var bytes = new byte[indices.remaining()];
        indices.duplicate().get(bytes);
        LAST_UPLOAD.set(new Upload(mesh, bytes, initial));
    }

    public static void addCrossingFaces(SectionPos section, BufferBuilder buffer) {
        if (!armed || !ORIGIN.equals(section.origin())) return;
        var sprite = BlockAtlas.get(Minecraft.getInstance()).getSprite(Identifier.withDefaultNamespace("block/red_stained_glass"));
        float u = (sprite.getU0() + sprite.getU1()) * 0.5f;
        float v = (sprite.getV0() + sprite.getV1()) * 0.5f;
        vertex(buffer, 1, 8, 9, u, v);
        vertex(buffer, 1, 10, 9, u, v);
        vertex(buffer, 5, 10, 9, u, v);
        vertex(buffer, 5, 8, 9, u, v);
        vertex(buffer, 3, 8, 7, u, v);
        vertex(buffer, 3, 10, 7, u, v);
        vertex(buffer, 3, 10, 11, u, v);
        vertex(buffer, 3, 8, 11, u, v);
    }

    private static void vertex(BufferBuilder buffer, float x, float y, float z, float u, float v) {
        buffer.addVertex(x, y, z).setColor(255, 255, 255, 128).setUv(u, v).setLight(0x00F000F0);
    }
}
