package top.ceroxe.mcvulkanrt;

import com.mojang.blaze3d.vertex.VertexConsumer;
import java.nio.ByteBuffer;
import java.util.Arrays;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.gui.screens.worldselection.WorldCreationUiState;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import top.ceroxe.mcvulkanrt.renderer.TerrainRenderer;

public final class EntityTranslucentSortingGameTest {
    private static final int[] EMISSION_ORDER = {0, 1, 2, 2, 3, 0, 4, 5, 6, 6, 7, 4};
    private static final int[] REVERSED_ORDER = {4, 5, 6, 6, 7, 4, 0, 1, 2, 2, 3, 0};
    private static RenderType fixture;
    private static long uploaded;

    static void run(ClientGameTestContext context) {
        if (FabricLoader.getInstance().isModLoaded("indium") || RenderSettings.FRAME_GENERATION.enabled()) {
            throw new AssertionError("Entity translucent sorting requires standalone terrain rendering and FG off");
        }
        context.runOnClient(client -> {
            fixture = RenderTypes.entityTranslucent(Identifier.withDefaultNamespace("textures/entity/slime/slime.png"), false);
            LevelRenderEvents.COLLECT_SUBMITS.register(level -> {
                if (fixture == null) return;
                level.submitNodeCollector().submitCustomGeometry(level.poseStack(), fixture, (pose, vertices) -> {
                    // The broad quad is nearer at its edge and farther at its center.
                    quad(vertices, -1, 9, 2);
                    quad(vertices, -1, 1, 3);
                });
            });
        });
        try (var world = context.worldBuilder().adjustSettings(creator -> {
            var flat = creator.getSettings().worldgenLoadContext().lookupOrThrow(Registries.WORLD_PRESET).getOrThrow(WorldPresets.FLAT);
            creator.setWorldType(new WorldCreationUiState.WorldTypeEntry(flat));
            creator.setGenerateStructures(false);
            creator.setAllowCommands(true);
        }).create()) {
            try {
                context.runOnClient(client -> client.options.renderDistance().set(Integer.getInteger("mcvulkanrt.benchmarkRenderDistance", 12)));
                world.getServer().runCommand("difficulty peaceful");
                world.getConnection().waitForChunksRender(false, 2400);
                if (RenderStatus.current().mode() != RenderStatus.Mode.DISABLED) throw new AssertionError("Start with RT off");
                compare(context);
                command(context, "rt on");
                context.waitFor(client -> {
                    var status = RenderStatus.current();
                    if (status.mode() == RenderStatus.Mode.FALLBACK) throw new AssertionError(status);
                    return status.mode() == RenderStatus.Mode.ACTIVE;
                }, 4800);
                long delivered = TerrainRenderer.deliveredFrames();
                compare(context);
                context.waitFor(client -> RenderStatus.current().mode() == RenderStatus.Mode.ACTIVE
                        && TerrainRenderer.deliveredFrames() > delivered, 600);
                command(context, "rt off");
                context.waitFor(client -> RenderStatus.current().mode() == RenderStatus.Mode.DISABLED, 600);
                compare(context);
                command(context, "entityTranslucentSorting reset");
                command(context, "rt reset");
                MCVulkanRTClient.LOG.info("ENTITY_TRANSLUCENT_SORTING_SMOKE_PASS");
            } finally {
                context.runOnClient(client -> fixture = null);
                world.getServer().runOnServer(server -> server.halt(false));
            }
        }
    }

    private static void compare(ClientGameTestContext context) {
        check(context, false);
        check(context, true);
        MCVulkanRTClient.LOG.info("ENTITY_TRANSLUCENT_INDEX_PASS mode={}", RenderStatus.current().mode());
    }

    private static void check(ClientGameTestContext context, boolean enabled) {
        command(context, "entityTranslucentSorting " + (enabled ? "on" : "off"));
        context.waitFor(client -> RenderSettings.ENTITY_TRANSLUCENT_SORTING.enabled() == enabled, 200);
        long before = context.computeOnClient(client -> uploaded);
        context.waitFor(client -> uploaded > before, 600);
    }

    private static void command(ClientGameTestContext context, String command) {
        context.runOnClient(client -> client.getConnection().sendCommand("mcvulkanrt " + command));
    }

    public static void capture(RenderType type, ByteBuffer indices, int firstByte) {
        if (fixture == null || type != fixture) return;
        if (indices.position() - firstByte != EMISSION_ORDER.length * Short.BYTES) {
            throw new AssertionError("Unexpected fixture index count or format");
        }
        int[] actual = new int[EMISSION_ORDER.length];
        for (int i = 0; i < actual.length; i++) actual[i] = indices.getShort(firstByte + i * Short.BYTES);
        int[] expected = RenderSettings.ENTITY_TRANSLUCENT_SORTING.enabled() ? REVERSED_ORDER : EMISSION_ORDER;
        if (!Arrays.equals(actual, expected)) {
            throw new AssertionError("Expected " + Arrays.toString(expected) + ", got " + Arrays.toString(actual));
        }
        uploaded++;
    }

    private static void quad(VertexConsumer vertices, float left, float right, float z) {
        vertex(vertices, left, -1, z, 0, 1);
        vertex(vertices, left, 1, z, 0, 0);
        vertex(vertices, right, 1, z, 1, 0);
        vertex(vertices, right, -1, z, 1, 1);
    }

    private static void vertex(VertexConsumer vertices, float x, float y, float z, float u, float v) {
        vertices.addVertex(x, y, z, 0x80FFFFFF, u, v, OverlayTexture.NO_OVERLAY, 0xF000F0, 0, 0, -1);
    }
}
