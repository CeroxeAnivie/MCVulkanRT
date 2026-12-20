package top.ceroxe.mcvulkanrt;

import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Blocks;

/** Identical brick under shelter and open sky, with real cutout casters and several light materials. */
final class ReceiverAppearanceFixture {
    static void casters(ClientGameTestContext ctx,boolean present,boolean localLamp){
        // Far from the lamp fixture; only the caster changes between paired images.
        var server=ctx.computeOnClient(Minecraft::getSingleplayerServer);
        var loaded=server.submit(()->{for(int x=143>>4;x<=158>>4;x++)server.overworld().getChunk(x,150>>4);});
        ctx.waitFor(c->loaded.isDone(),240);loaded.join();
        CinematicAtmosphereGameTest.command(ctx,"fill 143 279 144 158 279 158 minecraft:smooth_quartz",
                "setblock 151 284 152 "+(localLamp?"minecraft:sea_lantern":"minecraft:air"),
                "setblock 149 279 150 minecraft:grass_block",
                "setblock 149 280 150 "+(present?"minecraft:short_grass":"minecraft:air"),
                "setblock 153 281 150 "+(present?"minecraft:oak_leaves[persistent=true]":"minecraft:air"),
                "setblock 145 281 154 "+(present?"minecraft:stone":"minecraft:air"),
                "setblock 148 281 154 "+(present?"minecraft:oak_stairs[facing=east]":"minecraft:air"),
                "setblock 151 281 154 "+(present?"minecraft:oak_fence":"minecraft:air"),
                "setblock 154 281 154 "+(present?"minecraft:red_stained_glass":"minecraft:air"),
                "setblock 157 281 154 "+(present?"minecraft:glass_pane":"minecraft:air"));
        var verified=server.submit(()->{
            var level=server.overworld();
            var expected=java.util.Map.of(new BlockPos(153,281,150),"oak_leaves",new BlockPos(149,280,150),"short_grass",
                    new BlockPos(145,281,154),"stone",new BlockPos(148,281,154),"oak_stairs",new BlockPos(151,281,154),"oak_fence",
                    new BlockPos(154,281,154),"red_stained_glass",new BlockPos(157,281,154),"glass_pane");
            return level.getBlockState(new BlockPos(153,279,150)).is(Blocks.SMOOTH_QUARTZ)
                    && expected.entrySet().stream().allMatch(e->net.minecraft.core.registries.BuiltInRegistries.BLOCK
                          .getKey(level.getBlockState(e.getKey()).getBlock()).getPath().equals(present?e.getValue():"air"));
        });
        ctx.waitFor(c->verified.isDone(),240);if(!verified.join())throw new AssertionError("Caster comparison scene was not installed");
        var belowLamp=new BlockPos(151,281,152);
        ctx.waitFor(c->c.level.getBrightness(net.minecraft.world.level.LightLayer.BLOCK,belowLamp)==(localLamp?12:0),600);
    }
    static void build(ClientGameTestContext ctx){
        var server=ctx.computeOnClient(Minecraft::getSingleplayerServer);
        var loaded=server.submit(()->{for(int x=7;x<=9;x++)for(int z=7;z<=9;z++)server.overworld().getChunk(x,z);});
        ctx.waitFor(c->loaded.isDone(),240);loaded.join();
        CinematicAtmosphereGameTest.command(ctx,"fill 122 279 112 148 279 141 minecraft:stone_bricks",
                "fillbiome 120 276 112 151 292 143 minecraft:plains",
                "fill 122 286 112 134 286 141 minecraft:stone",
                "fill 125 280 133 127 280 133 minecraft:grass_block","fill 125 281 133 127 281 133 minecraft:short_grass",
                "fill 137 280 134 141 280 134 minecraft:grass_block","fill 137 281 134 141 281 134 minecraft:short_grass",
                "fill 137 282 137 141 282 137 minecraft:oak_leaves[persistent=true]",
                "setblock 128 280 132 minecraft:sea_lantern","setblock 132 280 132 minecraft:glowstone",
                "setblock 136 280 132 minecraft:shroomlight","setblock 140 280 132 minecraft:jack_o_lantern[facing=north]");
        if(Boolean.getBoolean("mcvulkanrt.materialFixture")){
            // Only the isolated acceptance save. Faces at x=138 share the same grazing
            // camera and see the same directional light, irrespective of pack resolution.
            if(!java.nio.file.Files.isRegularFile(java.nio.file.Path.of("material-test.fixture")))
                throw new IllegalStateException("Missing private material fixture marker");
            CinematicAtmosphereGameTest.command(ctx,
                "fill 137 280 113 137 282 117 minecraft:stone_bricks",
                "fill 137 280 118 137 282 122 minecraft:cobblestone",
                "fill 137 280 123 137 282 126 minecraft:oak_planks",
                "fill 138 279 113 148 279 119 minecraft:cobblestone",
                "fill 138 279 120 148 279 122 minecraft:oak_planks",
                "fill 139 280 126 140 281 126 minecraft:gold_block",
                "fill 141 280 126 142 281 126 minecraft:iron_block",
                "fill 143 280 126 144 281 126 minecraft:diamond_block",
                "fill 145 280 126 146 281 126 minecraft:glass",
                "setblock 145 280 127 minecraft:sea_lantern",
                "setblock 140 280 122 minecraft:red_concrete",
                "setblock 143 280 122 minecraft:blue_concrete",
                "setblock 141 280 122 minecraft:glowstone");
        }
    }
}
