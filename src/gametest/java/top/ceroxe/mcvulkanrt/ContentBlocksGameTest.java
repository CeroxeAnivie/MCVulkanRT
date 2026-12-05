package top.ceroxe.mcvulkanrt;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Set;
import javax.imageio.ImageIO;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.gui.screens.worldselection.WorldCreationUiState;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import top.ceroxe.mcvulkanrt.bridge.TerrainBridge;
import top.ceroxe.mcvulkanrt.renderer.TerrainRenderer;

/** Isolated black-box lighting check. All mod identifiers here are fixture inputs. */
final class ContentBlocksGameTest {
    enum Effect { OPEN, SOLID, FILTER, SHAPE, EMITTER, DARK }
    record Sample(String block, Effect effect) {}
    static final Sample[] CASES = {
        new Sample("minecraft:air", Effect.OPEN), new Sample("minecraft:stone", Effect.SOLID),
        new Sample("blockbox:andesite_bricks", Effect.SOLID), new Sample("decorative_blocks:rocky_dirt", Effect.SOLID),
        new Sample("blockbox:amethyst_mosaic_slab", Effect.SHAPE), new Sample("blockbox:andesite_brick_wall", Effect.SHAPE),
        new Sample("blockbox:golden_bars", Effect.SHAPE), new Sample("decorative_blocks:oak_seat", Effect.SHAPE),
        new Sample("decorative_blocks:oak_support", Effect.SHAPE), new Sample("decorative_blocks:lattice", Effect.SHAPE),
        new Sample("verticalslabs:glass_vertical_slab", Effect.FILTER), new Sample("verticalslabs:red_stained_glass_vertical_slab", Effect.FILTER),
        new Sample("verticalslabs:black_stained_glass_stairs", Effect.FILTER), new Sample("verticalslabs:blue_stained_glass_slab", Effect.FILTER),
        new Sample("verticalslabs:green_stained_glass_trapdoor", Effect.SHAPE), new Sample("verticalslabs:orange_concrete_stairs", Effect.SHAPE),
        new Sample("minecraft:air", Effect.DARK), new Sample("glowcubes:red_glowcube", Effect.EMITTER),
        new Sample("glowcubes:blue_glowcube", Effect.EMITTER), new Sample("glowcubes:white_glowcube", Effect.EMITTER),
        new Sample("minecraft:stone_slab", Effect.SHAPE), new Sample("minecraft:stone_stairs", Effect.SHAPE),
        new Sample("minecraft:iron_bars", Effect.SHAPE), new Sample("minecraft:andesite_wall", Effect.SHAPE)
    };

    static void run(ClientGameTestContext context) {
        try (var world = context.worldBuilder().adjustSettings(creator -> {
            var flat = creator.getSettings().worldgenLoadContext().lookupOrThrow(Registries.WORLD_PRESET).getOrThrow(WorldPresets.FLAT);
            creator.setWorldType(new WorldCreationUiState.WorldTypeEntry(flat)); creator.setGenerateStructures(false); creator.setAllowCommands(true);
        }).create()) {
            try {
                context.runOnClient(c -> { c.options.fov().set(70); c.options.fovEffectScale().set(0.0); c.options.bobView().set(false); c.options.vignette().set(false); });
                context.getInput().pressKey(options -> options.keyToggleGui);
                for (String command : new String[]{"gamerule minecraft:advance_time false", "gamerule minecraft:spawn_mobs false", "time set 114000", "weather clear", "gamemode spectator @a"}) world.getServer().runCommand(command);
                var origin = new BlockPos[1];
                world.getServer().runOnServer(s -> {
                    var p=s.getPlayerList().getPlayers().getFirst(); var level=s.overworld();
                    int x=p.blockPosition().getX(), z=p.blockPosition().getZ();
                    var t=origin[0]=new BlockPos(x,level.getHeight(Heightmap.Types.WORLD_SURFACE,x,z)+4,z);
                    for(int i=-8;i<=8;i++)for(int j=-8;j<=8;j++)level.setBlockAndUpdate(t.offset(i,-1,j), Blocks.CONCRETE.pick(DyeColor.WHITE).defaultBlockState());
                    p.teleportTo(level,x+.5,t.getY()+8-p.getEyeHeight(),z+.5,Set.of(),0,90,true);
                });
                var t=origin[0]; var samples=new ArrayList<BufferedImage>();
                for (var sample : CASES) {
                    var block=BuiltInRegistries.BLOCK.getOptional(Identifier.parse(sample.block())).orElseThrow();
                    boolean source=sample.effect()==Effect.DARK || sample.effect()==Effect.EMITTER;
                    var center=source?block:Blocks.SEA_LANTERN; var wall=source?Blocks.AIR:block;
                    world.getServer().runOnServer(s -> {
                        s.overworld().setBlockAndUpdate(t,center.defaultBlockState());
                        s.overworld().setBlockAndUpdate(t.east(),wall.defaultBlockState());
                    });
                    context.waitFor(c -> c.level!=null && c.level.getBlockState(t).is(center) && c.level.getBlockState(t.east()).is(wall),2400);
                    world.getConnection().waitForChunksRender(false,2400);
                    long before=TerrainRenderer.tracedFrames();
                    context.waitFor(c -> {
                        var mode=RenderStatus.current().mode();
                        if(mode==RenderStatus.Mode.FALLBACK || mode==RenderStatus.Mode.DISABLED)throw new AssertionError(RenderStatus.current());
                        var scene=TerrainBridge.snapshot();
                        return mode==RenderStatus.Mode.ACTIVE && scene!=null && scene.complete() && TerrainRenderer.tracedFrames()>=before+12;
                    },12000);
                    try {samples.add(ImageIO.read(context.takeScreenshot(sample.block().replace(':','-')+"-"+sample.effect()).toFile()));}
                    catch(IOException e){throw new AssertionError(e);}
                }
                verify(samples);
            } finally {world.getServer().runOnServer(s -> s.halt(false));}
        }
    }

    private static void verify(ArrayList<BufferedImage> images) {
        double air=0, solid=0, dark=0;
        var failed=new ArrayList<String>();
        for(int i=0;i<CASES.length;i++){
            var image=images.get(i); var sample=CASES[i];
            double scale=image.getHeight()/(16*Math.tan(Math.toRadians(35)));
            double[] rgb=new double[3]; int n=0, changed=0, footprint=0;
            for(int y=0;y<image.getHeight();y++)for(int x=0;x<image.getWidth();x++){
                double dx=(image.getWidth()*.5-x)/scale, dz=(image.getHeight()*.5-y)/scale;
                int pixel=image.getRGB(x,y);
                if(dx>=2.4 && dx<=3.5 && Math.abs(dz)<.65){
                    for(int k=0;k<3;k++)rgb[k]+=(pixel>>>(16-8*k))&255;
                    n++;
                }
                if(dx>.53 && dx<1.60 && Math.abs(dz)<.54){
                    int ref=images.get(0).getRGB(x,y);int delta=0;
                    for(int k=0;k<3;k++)delta+=Math.abs(((pixel>>>(8*k))&255)-((ref>>>(8*k))&255));
                    if(delta>30)changed++;
                    footprint++;
                }
            }
            for(int k=0;k<3;k++)rgb[k]/=n;
            double floor=(rgb[0]+rgb[1]+rgb[2])/3, visible=(double)changed/footprint;
            if(i==0)air=floor;
            if(i==1)solid=floor;
            if(sample.effect()==Effect.DARK)dark=floor;
            boolean ok=switch(sample.effect()){
                case OPEN,DARK -> true;
                case SOLID -> air-solid>25 && Math.abs(floor-solid)<8 && visible>.5;
                case SHAPE -> visible>.015 && floor>=solid-8 && floor<=air+10;
                case FILTER -> visible>.015 && floor>solid+5 && floor<=air+10;
                case EMITTER -> Math.max(rgb[0],Math.max(rgb[1],rgb[2]))>dark+20;
            };
            MCVulkanRTClient.LOG.info("CONTENT_BLOCK_SAMPLE {} {} floorRGB={} visible={} ok={}",sample.block(),sample.effect(),java.util.Arrays.toString(rgb),visible,ok);
            if(!ok)failed.add(sample.block());
        }
        for(var pair:new String[][]{
                {"blockbox:amethyst_mosaic_slab","minecraft:stone_slab"},
                {"verticalslabs:orange_concrete_stairs","minecraft:stone_stairs"},
                {"blockbox:golden_bars","minecraft:iron_bars"},
                {"blockbox:andesite_brick_wall","minecraft:andesite_wall"}}){
            var a=imageFor(pair[0],images); var b=imageFor(pair[1],images);
            double scale=a.getHeight()/(16*Math.tan(Math.toRadians(35)));
            int mismatch=0,pixels=0;
            for(int y=0;y<a.getHeight();y++)for(int x=0;x<a.getWidth();x++){
                double dx=(a.getWidth()*.5-x)/scale,dz=(a.getHeight()*.5-y)/scale;
                if(dx<1.9 || dx>4 || Math.abs(dz)>2)continue;
                int va=a.getRGB(x,y),vb=b.getRGB(x,y);
                for(int shift:new int[]{0,8,16})if(Math.abs(((va>>>shift)&255)-((vb>>>shift)&255))>16){mismatch++;break;}
                pixels++;
            }
            double error=(double)mismatch/pixels;
            MCVulkanRTClient.LOG.info("CONTENT_SHADOW_REFERENCE {} {} mismatchedFraction={}",pair[0],pair[1],error);
            if(error>.05)failed.add(pair[0]+" shadow silhouette");
        }
        if(!failed.isEmpty())throw new AssertionError(failed);
        MCVulkanRTClient.LOG.info("CONTENT_BLOCKS_PASS cases={}",CASES.length);
    }

    private static BufferedImage imageFor(String id,ArrayList<BufferedImage> images){
        for(int i=0;i<CASES.length;i++)if(CASES[i].block().equals(id))return images.get(i);
        throw new AssertionError("Missing shadow reference "+id);
    }
}
