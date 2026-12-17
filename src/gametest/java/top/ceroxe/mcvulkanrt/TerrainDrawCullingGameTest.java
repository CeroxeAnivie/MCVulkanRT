package top.ceroxe.mcvulkanrt;

import com.mojang.blaze3d.opengl.GlTexture;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.CloudStatus;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.worldselection.WorldCreationUiState;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.ChunkSectionsToRender;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL45;
import top.ceroxe.mcvulkanrt.bridge.TerrainBridge;
import top.ceroxe.mcvulkanrt.renderer.TerrainRenderer;

public final class TerrainDrawCullingGameTest {
    private static final int SIDE = 256;
    private static final BlockPos NEAR_PILLAR = new BlockPos(8, -54, 6);
    private static boolean pending;
    private static int draws;
    private static int indices;
    private static int stableFrames;
    private static Sample captured;

    static void run(ClientGameTestContext context) {
        boolean faceCulling = Boolean.getBoolean("mcvulkanrt.blockFaceCullingSmoke");
        var setting = faceCulling ? RenderSettings.BLOCK_FACE_CULLING : RenderSettings.FOG_OCCLUSION;
        if (FabricLoader.getInstance().isModLoaded("indium") || RenderSettings.FRAME_GENERATION.enabled()) {
            throw new AssertionError("Terrain culling regression requires standalone terrain rendering and FG off");
        }
        try (var world = context.worldBuilder().adjustSettings(creator -> {
            var flat = creator.getSettings().worldgenLoadContext().lookupOrThrow(Registries.WORLD_PRESET).getOrThrow(WorldPresets.FLAT);
            creator.setWorldType(new WorldCreationUiState.WorldTypeEntry(flat));
            creator.setGenerateStructures(false);
            creator.setAllowCommands(true);
        }).create()) {
            try {
                context.runOnClient(client -> {
                    client.options.renderDistance().set(Integer.getInteger("mcvulkanrt.benchmarkRenderDistance", 12));
                    client.options.cloudStatus().set(CloudStatus.OFF);
                    client.options.bobView().set(false);
                    client.options.fovEffectScale().set(0.0);
                });
                var server = world.getServer();
                server.runCommand("difficulty peaceful");
                server.runCommand("gamemode spectator @a");
                server.runCommand("tp @a 8.5 -55 2.5 0 14");
                context.waitFor(client -> client.player.getZ() == 2.5, 600);
                server.runCommand("fill 8 -55 6 8 -53 6 minecraft:gold_block");
                if (faceCulling) {
                    server.runCommand("fill -15 -60 17 31 -51 17 minecraft:stone");
                    server.runCommand("fill 14 -60 5 14 -49 32 minecraft:stone_bricks");
                }
                context.waitFor(client -> client.level.getBlockState(NEAR_PILLAR).is(Blocks.GOLD_BLOCK), 600);
                world.getConnection().waitForChunksRender(false, 2400);
                if (!faceCulling) {
                    server.runCommand("effect give @a minecraft:blindness infinite 0 true");
                    context.waitFor(client -> {
                        var camera = client.gameRenderer.gameRenderState().levelRenderState.cameraRenderState;
                        return camera.entityRenderState.doesMobEffectBlockSky && camera.fogData.environmentalEnd == 5.0f;
                    }, 600);
                }
                if (faceCulling) context.waitTicks(40);
                server.runCommand("tick freeze");
                compare(context, RenderStatus.Mode.DISABLED, setting);

                command(context, "rt on");
                context.waitFor(client -> {
                    var status = RenderStatus.current();
                    if (status.mode() == RenderStatus.Mode.FALLBACK) throw new AssertionError(status);
                    return status.mode() == RenderStatus.Mode.ACTIVE;
                }, 4800);
                compare(context, RenderStatus.Mode.ACTIVE, setting);
                command(context, "rt off");
                context.waitFor(client -> RenderStatus.current().mode() == RenderStatus.Mode.DISABLED, 600);
                command(context, setting.key() + " reset");
                command(context, "rt reset");
                MCVulkanRTClient.LOG.info(faceCulling ? "BLOCK_FACE_CULLING_SMOKE_PASS" : "TERRAIN_FOG_OCCLUSION_SMOKE_PASS");
            } finally {
                world.getServer().runOnServer(server -> server.halt(false));
            }
        }
    }

    private static void compare(ClientGameTestContext context, RenderStatus.Mode mode, RenderSettings setting) {
        long delivered = TerrainRenderer.deliveredFrames();
        Sample baseline = sample(context, setting, false);
        Sample culled = sample(context, setting, true);
        if (setting == RenderSettings.BLOCK_FACE_CULLING) {
            for (int attempt = 0; ; attempt++) {
                Sample restored = sample(context, setting, false);
                if (restored.indices() == baseline.indices() && restored.draws() == baseline.draws()) break;
                if (attempt == 4) {
                    throw new AssertionError("Terrain changed during comparison: indices=" + baseline.indices() + " -> " + restored.indices());
                }
                context.waitTicks(40);
                baseline = sample(context, setting, false);
                culled = sample(context, setting, true);
            }
        }
        if (mode == RenderStatus.Mode.ACTIVE && (baseline.resident() == 0 || baseline.resident() != culled.resident()
                || culled.delivered() <= delivered)) throw new AssertionError("Terrain culling changed RT scene or stopped frame delivery");
        if (setting == RenderSettings.BLOCK_FACE_CULLING) {
            compareBackfaces(mode, baseline, culled);
            return;
        }
        if (baseline.mode() != mode || culled.mode() != mode || culled.draws() == 0 || culled.draws() >= baseline.draws()) {
            throw new AssertionError("Expected fewer terrain draws in " + mode + " with fog occlusion. Baseline="
                    + baseline.draws() + ", culled=" + culled.draws());
        }
        int pixels = 0;
        int retainedDepthPixels = 0;
        int maxDifference = 0;
        int maxDifferencePixel = 0;
        for (int i = 0; i < baseline.depth().length; i++) {
            if (baseline.depth()[i] > 0 && Math.abs(culled.depth()[i] - baseline.depth()[i]) <= baseline.depth()[i] * .01f) {
                retainedDepthPixels++;
            }
            if (baseline.depth()[i] <= 0 || culled.depth()[i] != 0) continue;
            pixels++;
            for (int shift = 0; shift < 24; shift += 8) {
                int before = (baseline.rgba()[i] >>> shift) & 255;
                int after = (culled.rgba()[i] >>> shift) & 255;
                int delta = Math.abs(after - before);
                if (delta > maxDifference) {
                    maxDifference = delta;
                    maxDifferencePixel = i;
                }
            }
        }
        if (pixels == 0 || retainedDepthPixels == 0 || maxDifference > 1) {
            throw new AssertionError("Fog-covered pixels=" + pixels + ", retained depth pixels=" + retainedDepthPixels
                    + ", maximum RGB change=" + maxDifference + ", pixel=" + maxDifferencePixel
                    + ", before=" + Integer.toHexString(baseline.rgba()[maxDifferencePixel])
                    + ", after=" + Integer.toHexString(culled.rgba()[maxDifferencePixel])
                    + ", previous depth=" + baseline.depth()[maxDifferencePixel]);
        }
        MCVulkanRTClient.LOG.info("TERRAIN_FOG_OCCLUSION_PASS mode={} drawsBefore={} drawsAfter={} skippedPixels={} retainedDepthPixels={} maxRgbDelta={} rtSections={}",
                mode, baseline.draws(), culled.draws(), pixels, retainedDepthPixels, maxDifference, culled.resident());
    }

    private static void compareBackfaces(RenderStatus.Mode mode, Sample baseline, Sample culled) {
        if (baseline.mode() != mode || culled.mode() != mode || culled.indices() >= baseline.indices()) {
            throw new AssertionError("Expected fewer terrain indices in " + mode + ": " + baseline.indices() + " -> " + culled.indices());
        }
        int compared = 0;
        int changed = 0;
        for (int i = 0; i < baseline.depth().length; i++) {
            if (baseline.depth()[i] > 0) compared++;
            if (Math.abs(baseline.depth()[i] - culled.depth()[i]) > 1e-7f) changed++;
        }
        if (compared == 0 || changed != 0) {
            throw new AssertionError("Backface culling changed visible depth pixels=" + changed + ", compared=" + compared);
        }
        MCVulkanRTClient.LOG.info("BLOCK_FACE_CULLING_PASS mode={} indicesBefore={} indicesAfter={} unchangedDepthPixels={} rtSections={}",
                mode, baseline.indices(), culled.indices(), compared, culled.resident());
    }

    private static Sample sample(ClientGameTestContext context, RenderSettings setting, boolean enabled) {
        command(context, setting.key() + (enabled ? " on" : " off"));
        context.runOnClient(client -> {
            if (setting.enabled() != enabled) throw new AssertionError("Terrain culling command did not apply: " + setting.key());
            captured = null;
            draws = -1;
            indices = -1;
            stableFrames = 0;
            pending = true;
        });
        context.waitFor(client -> captured != null, 600);
        return context.computeOnClient(client -> captured);
    }

    private static void command(ClientGameTestContext context, String command) {
        context.runOnClient(client -> client.getConnection().sendCommand("mcvulkanrt " + command));
    }

    public static void countDraws(ChunkSectionsToRender chunks) {
        if (!pending) return;
        int nextDraws = 0;
        int nextIndices = 0;
        for (var layer : new ChunkSectionLayer[] {ChunkSectionLayer.SOLID, ChunkSectionLayer.CUTOUT}) {
            for (var group : chunks.drawGroupsPerLayer().get(layer).values()) {
                nextDraws += group.size();
                for (var draw : group) nextIndices += draw.indexCount();
            }
        }
        stableFrames = draws == nextDraws && indices == nextIndices ? stableFrames + 1 : 0;
        draws = nextDraws;
        indices = nextIndices;
    }

    public static void captureWorld() {
        if (!pending || stableFrames < 12) return;
        pending = false;
        var target = Minecraft.getInstance().gameRenderer.mainRenderTarget();
        var color = (GlTexture) target.getColorTexture();
        var depth = (GlTexture) target.getDepthTexture();
        int x = (target.width - SIDE) / 2;
        int y = (target.height - SIDE) / 2;
        var rgb = new int[SIDE * SIDE];
        var z = new float[rgb.length];
        try (var pack = new ReadbackPack()) {
            GL45.glGetTextureSubImage(color.glId(), 0, x, y, 0, SIDE, SIDE, 1, GL11.GL_RGBA, GL12.GL_UNSIGNED_INT_8_8_8_8_REV, rgb);
            GL45.glGetTextureSubImage(depth.glId(), 0, x, y, 0, SIDE, SIDE, 1, GL11.GL_DEPTH_COMPONENT, GL11.GL_FLOAT, z);
        }
        int error = GL11.glGetError();
        if (error != GL11.GL_NO_ERROR) throw new AssertionError("Fog readback GL error " + error);
        var scene = TerrainBridge.snapshot();
        captured = new Sample(draws, indices, rgb, z, RenderStatus.current().mode(), scene != null && scene.complete() ? scene.sections().size() : 0,
                TerrainRenderer.deliveredFrames());
    }

    private record Sample(int draws, int indices, int[] rgba, float[] depth, RenderStatus.Mode mode, int resident, long delivered) {}
}
