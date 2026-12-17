package top.ceroxe.mcvulkanrt;

import com.mojang.blaze3d.opengl.GlTexture;
import java.util.Arrays;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.worldselection.WorldCreationUiState;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL45;
import top.ceroxe.mcvulkanrt.bridge.BlockAtlas;
import top.ceroxe.mcvulkanrt.bridge.SpritePixels;
import top.ceroxe.mcvulkanrt.renderer.TerrainRenderer;

public final class VisibleTextureAnimationsGameTest {
    private static final BlockPos SOURCE = new BlockPos(8, -54, 7);
    private static final Identifier LAVA = Identifier.withDefaultNamespace("block/lava_still");
    private static final Identifier FIRE = Identifier.withDefaultNamespace("block/fire_0");
    private static boolean capture;
    private static Frame frame;
    private static volatile boolean sawParticleMaterial;
    public static void particleMaterialObserved(){sawParticleMaterial=true;}

    static void run(ClientGameTestContext context) {
        if (FabricLoader.getInstance().isModLoaded("indium") || RenderSettings.FRAME_GENERATION.enabled()) {
            throw new AssertionError("Texture animation regression requires standalone terrain rendering and FG off");
        }
        try (var world = context.worldBuilder().adjustSettings(creator -> {
            var flat = creator.getSettings().worldgenLoadContext().lookupOrThrow(Registries.WORLD_PRESET).getOrThrow(WorldPresets.FLAT);
            creator.setWorldType(new WorldCreationUiState.WorldTypeEntry(flat));
            creator.setGenerateStructures(false);
            creator.setAllowCommands(true);
        }).create()) {
            var server = world.getServer();
            try {
                context.runOnClient(client -> client.options.renderDistance().set(Integer.getInteger("mcvulkanrt.benchmarkRenderDistance", 12)));
                server.runCommand("difficulty peaceful");
                server.runCommand("gamemode spectator @a");
                server.runCommand("tp @a 8.5 -53 2.5 0 27");
                context.waitFor(client -> client.player.getZ() == 2.5, 600);
                // The basin prevents lava from leaving residual flowing blocks between modes.
                server.runCommand("fill 7 -55 6 9 -54 8 minecraft:stone");
                server.runCommand("setblock 8 -54 7 minecraft:air");
                world.getConnection().waitForChunksRender(false, 2400);
                verify(context, world, RenderStatus.Mode.DISABLED);
                command(context, "rt on");
                verify(context, world, RenderStatus.Mode.ACTIVE);
                command(context, "rt off");
                awaitMode(context, RenderStatus.Mode.DISABLED);
                command(context, "visibleTextureAnimations reset");
                command(context, "rt reset");
                MCVulkanRTClient.LOG.info("VISIBLE_TEXTURE_ANIMATIONS_SMOKE_PASS");
            } finally {
                context.runOnClient(client -> { capture = false; frame = null; });
                server.runOnServer(integrated -> integrated.halt(false));
            }
        }
    }

    private static void verify(ClientGameTestContext context, TestSingleplayerContext world, RenderStatus.Mode mode) {
        awaitMode(context, mode);
        command(context, "visibleTextureAnimations on");
        context.waitFor(client -> RenderSettings.VISIBLE_TEXTURE_ANIMATIONS.enabled(), 100);
        verifySelection(context, world, mode);
        reloadAtlas(context, world, mode);
        var hidden = verifySelection(context, world, mode);
        if(mode==RenderStatus.Mode.ACTIVE){
            long before=TerrainRenderer.deliveredFrames();
            sawParticleMaterial=false;
            world.getServer().runCommand("particle minecraft:cloud 8.5 -53 6.5 0.1 0.1 0.1 0 32 force @a");
            context.waitFor(client->sawParticleMaterial && TerrainRenderer.deliveredFrames()>before,240);
            MCVulkanRTClient.LOG.info("PARTICLE_ATLAS_MATERIAL_PASS deliveredFrames={}",TerrainRenderer.deliveredFrames());
        }

        command(context, "visibleTextureAnimations off");
        context.waitFor(client -> !RenderSettings.VISIBLE_TEXTURE_ANIMATIONS.enabled()
                && frame.fire.hash != hidden.fire.hash && frame.fire.matches, 120);
        context.runOnClient(client -> { capture = false; frame = null; });
        MCVulkanRTClient.LOG.info("VISIBLE_TEXTURE_ANIMATIONS_PASS mode={} deliveredFrames={}", mode, TerrainRenderer.deliveredFrames());
    }

    private static Frame verifySelection(ClientGameTestContext context, TestSingleplayerContext world, RenderStatus.Mode mode) {
        var server = world.getServer();
        server.runCommand("setblock 8 -54 7 minecraft:air");
        context.waitFor(client -> client.level.getBlockState(SOURCE).isAir(), 600);
        context.waitTicks(30);
        context.runOnClient(client -> { frame = null; capture = true; });
        context.waitFor(client -> frame != null, 100);
        var hidden = context.computeOnClient(client -> frame);
        context.waitFor(client -> {
            requireUnchanged(hidden, mode);
            return frame.lava.revision != hidden.lava.revision && !frame.lava.matches
                    && frame.fire.revision != hidden.fire.revision;
        }, 120);

        long delivered = TerrainRenderer.deliveredFrames();
        server.runCommand("setblock 8 -54 7 minecraft:lava");
        context.waitFor(client -> client.level.getBlockState(SOURCE).is(Blocks.LAVA), 600);
        context.waitFor(client -> {
            if (frame.fire.hash != hidden.fire.hash) throw new AssertionError("Unreferenced fire uploaded in " + mode);
            if (frame.lava.hash == hidden.lava.hash) return false;
            if (!frame.lava.matches) throw new AssertionError("First new lava upload disagrees with the animation clock in " + mode);
            return true;
        }, 200);
        var visible = context.computeOnClient(client -> frame.lava);
        context.waitFor(client -> {
            if (frame.fire.hash != hidden.fire.hash) throw new AssertionError("Unreferenced fire uploaded in " + mode);
            return frame.lava.hash != visible.hash && frame.lava.matches
                    && (mode != RenderStatus.Mode.ACTIVE || TerrainRenderer.deliveredFrames() > delivered);
        }, 200);

        return hidden;
    }

    private static void reloadAtlas(ClientGameTestContext context, TestSingleplayerContext world, RenderStatus.Mode mode) {
        long delivered = TerrainRenderer.deliveredFrames();
        var previousFinder = context.computeOnClient(client -> BlockAtlas.spriteFinder());
        var previousAnimation = context.computeOnClient(client -> ((SpritePixels) BlockAtlas.get(client)
                .getSprite(LAVA).contents()).mcvulkanrt$animation());
        var reload = context.computeOnClient(client -> {
            capture = false;
            frame = null;
            return client.reloadResourcePacks();
        });
        context.waitFor(client -> reload.isDone(), 2400);
        reload.join();
        world.getConnection().waitForChunksRender(false, 2400);
        awaitMode(context, mode);
        context.runOnClient(client -> {
            var finder = BlockAtlas.spriteFinder();
            var animation = ((SpritePixels) BlockAtlas.get(client).getSprite(LAVA).contents()).mcvulkanrt$animation();
            if (finder == null || finder == previousFinder || animation == null || animation == previousAnimation) {
                throw new AssertionError("Block atlas reload did not publish a new finder and animation in " + mode);
            }
        });
        if (mode == RenderStatus.Mode.ACTIVE) {
            context.waitFor(client -> TerrainRenderer.deliveredFrames() > delivered, 200);
        }
        MCVulkanRTClient.LOG.info("VISIBLE_TEXTURE_ANIMATIONS_RELOAD_PASS mode={} deliveredFrames={}", mode, TerrainRenderer.deliveredFrames());
    }

    private static void requireUnchanged(Frame hidden, RenderStatus.Mode mode) {
        if (frame.lava.hash != hidden.lava.hash || frame.fire.hash != hidden.fire.hash) {
            throw new AssertionError("Unreferenced animation uploaded in " + mode + ": " + hidden + " -> " + frame);
        }
    }

    public static void captureWorld() {
        if (!capture) return;
        var atlas = BlockAtlas.get(Minecraft.getInstance());
        var texture = (GlTexture) atlas.getTexture();
        try (var pack = new ReadbackPack()) {
            frame = new Frame(sample(atlas.getSprite(LAVA), texture), sample(atlas.getSprite(FIRE), texture));
        }
    }

    private static SpriteSample sample(net.minecraft.client.renderer.texture.TextureAtlasSprite sprite, GlTexture texture) {
        var contents = (SpritePixels) sprite.contents();
        if (contents.mcvulkanrt$animation() == null) throw new AssertionError("Fixture sprite is static: " + sprite.contents().name());
        int width = sprite.contents().width();
        int height = sprite.contents().height();
        // UV bounds exclude the stitched atlas padding.
        int x = Math.round(sprite.getU0() * texture.getWidth(0));
        int y = Math.round(sprite.getV0() * texture.getHeight(0));
        int[] gpu = new int[width * height];
        GL45.glGetTextureSubImage(texture.glId(), 0, x, y, 0, width, height, 1,
                GL11.GL_RGBA, GL12.GL_UNSIGNED_INT_8_8_8_8_REV, gpu);
        int error = GL11.glGetError();
        if (error != GL11.GL_NO_ERROR) throw new AssertionError("Atlas readback GL error " + error);
        byte[] cpu = new byte[gpu.length * 4];
        contents.mcvulkanrt$writeRgba(width, height, true, cpu);
        boolean matches = true;
        for (int i = 0; i < cpu.length; i++) {
            int channel = (gpu[i / 4] >>> ((i % 4) * 8)) & 255;
            if (Math.abs(channel - Byte.toUnsignedInt(cpu[i])) > 1) matches = false;
        }
        return new SpriteSample(contents.mcvulkanrt$revision(), Arrays.hashCode(gpu), matches);
    }

    private static void command(ClientGameTestContext context, String command) {
        context.runOnClient(client -> client.getConnection().sendCommand("mcvulkanrt " + command));
    }

    private static void awaitMode(ClientGameTestContext context, RenderStatus.Mode mode) {
        context.waitFor(client -> {
            var status = RenderStatus.current();
            if (status.mode() == RenderStatus.Mode.FALLBACK) throw new AssertionError(status);
            return status.mode() == mode;
        }, 2400);
    }

    private record SpriteSample(long revision, int hash, boolean matches) {}
    private record Frame(SpriteSample lava, SpriteSample fire) {}
}
