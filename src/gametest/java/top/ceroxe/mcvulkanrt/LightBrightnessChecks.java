package top.ceroxe.mcvulkanrt;

import java.nio.file.Path;
import java.util.Set;
import javax.imageio.ImageIO;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.CameraType;
import net.minecraft.client.gui.screens.worldselection.WorldCreationUiState;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import top.ceroxe.mcvulkanrt.bridge.TerrainBridge;
import top.ceroxe.mcvulkanrt.lighting.*;
import top.ceroxe.mcvulkanrt.renderer.TerrainRenderer;

/** One fixed white room: static double-lighting, dynamic floor response and clipping. */
final class LightBrightnessChecks {
    static void run(ClientGameTestContext context) {
        context.runOnClient(client -> {
            client.options.renderDistance().set(5); client.options.simulationDistance().set(5);
            client.options.framerateLimit().set(260); client.options.enableVsync().set(false);
            client.options.vignette().set(false); client.options.bobView().set(false);
            client.options.particles().set(net.minecraft.server.level.ParticleStatus.MINIMAL);
            client.options.chatVisibility().set(net.minecraft.world.entity.player.ChatVisiblity.HIDDEN);
        });
        try (var world = context.worldBuilder().adjustSettings(creator -> {
            var flat = creator.getSettings().worldgenLoadContext().lookupOrThrow(Registries.WORLD_PRESET).getOrThrow(WorldPresets.FLAT);
            creator.setWorldType(new WorldCreationUiState.WorldTypeEntry(flat)); creator.setSeed("20261106");
        }).create()) {
            try {
                for (var command : new String[]{"gamerule minecraft:spawn_mobs false", "gamerule minecraft:advance_time false",
                        "gamerule minecraft:advance_weather false", "time set midnight", "weather clear", "gamemode spectator @a", "kill @e[type=!minecraft:player]"})
                    world.getServer().runCommand(command);
                int[] origin = new int[3];
                world.getServer().runOnServer(server -> {
                    var level = server.overworld(); var player = server.getPlayerList().getPlayers().getFirst();
                    int x = player.blockPosition().getX(), z = player.blockPosition().getZ();
                    int y = level.getHeight(Heightmap.Types.WORLD_SURFACE, x, z);
                    origin[0] = x; origin[1] = y; origin[2] = z;
                    for (int dx = -10; dx <= 10; dx++) for (int dz = -10; dz <= 16; dz++) {
                        level.setBlockAndUpdate(new BlockPos(x+dx,y-1,z+dz), Blocks.CONCRETE.pick(net.minecraft.world.item.DyeColor.WHITE).defaultBlockState());
                        level.setBlockAndUpdate(new BlockPos(x+dx,y+8,z+dz), Blocks.STONE.defaultBlockState());
                        if (Math.abs(dx)==10 || dz==-10 || dz==16) for (int h=0; h<8; h++)
                            level.setBlockAndUpdate(new BlockPos(x+dx,y+h,z+dz), Blocks.STONE.defaultBlockState());
                    }
                    player.teleportTo(level,x+.5,y+3,z-3.5,Set.of(),0,35,true);
                });
                int x=origin[0], y=origin[1], z=origin[2];
                ComplexTerrainBenchmark.awaitStable(context,"brightness-room",1,1200);
                world.getConnection().waitForChunksRender(false,1200);
                context.waitFor(client -> ClientBlockLights.pendingChunks()==0 && TerrainBridge.environment().sunIntensity()==0,600);
                context.runOnClient(client -> client.options.setCameraType(CameraType.FIRST_PERSON));
                var emitter = new BlockPos(x,y,z+4);
                var states = new net.minecraft.world.level.block.state.BlockState[]{Blocks.TORCH.defaultBlockState(),
                        Blocks.SOUL_TORCH.defaultBlockState(), Blocks.FIRE.defaultBlockState(), Blocks.SOUL_FIRE.defaultBlockState(),
                        Blocks.GLOWSTONE.defaultBlockState(), Blocks.SEA_LANTERN.defaultBlockState(),
                        Blocks.REDSTONE_TORCH.defaultBlockState(), Blocks.CANDLE.defaultBlockState().setValue(BlockStateProperties.LIT,true),
                        Blocks.LAVA.defaultBlockState()};
                String[] names = {"torch","soul-torch","fire","soul-fire","glowstone","sea-lantern","redstone-torch","candle","lava"};
                System.setProperty("mcvulkanrt.dynamicLightsDisabled","true");
                for (int i=Boolean.getBoolean("mcvulkanrt.brightnessDynamicOnly")?states.length:0; i<states.length; i++) {
                    var state = states[i];
                    world.getServer().runOnServer(server -> {
                        var level=server.overworld();
                        level.setBlockAndUpdate(emitter,Blocks.AIR.defaultBlockState());
                        level.setBlockAndUpdate(emitter.below(),state.is(Blocks.SOUL_FIRE)?Blocks.SOUL_SOIL.defaultBlockState():Blocks.NETHERRACK.defaultBlockState());
                        for (var side : new BlockPos[]{emitter.north(),emitter.south(),emitter.east(),emitter.west()})
                            level.setBlockAndUpdate(side,state.is(Blocks.LAVA)?Blocks.GLASS.defaultBlockState():Blocks.AIR.defaultBlockState());
                        level.setBlockAndUpdate(emitter,state);
                    });
                    context.waitFor(client -> ClientBlockLights.index().level(emitter.getX(),emitter.getY(),emitter.getZ())==state.getLightEmission(),200);
                    world.getConnection().waitForChunksRender(false,400); context.waitTicks(6);
                    System.setProperty("mcvulkanrt.disabled","true"); context.waitTicks(3);
                    Path nativeImage=context.takeScreenshot("brightness-"+names[i]+"-native");
                    System.clearProperty("mcvulkanrt.disabled"); ready(context);
                    Path traced=context.takeScreenshot("brightness-"+names[i]+"-restored");
                    measure(nativeImage,traced,names[i],false);
                    context.runOnClient(client -> MCVulkanRTClient.LOG.info("BRIGHTNESS_SOURCE: type={}, nativeLevel={}, observed={}",state,state.getLightEmission(),EmissionMaterials.block(state)));
                }
                world.getServer().runOnServer(server -> {
                    var level=server.overworld(); level.setBlockAndUpdate(emitter,Blocks.AIR.defaultBlockState());
                    for (var side : new BlockPos[]{emitter.north(),emitter.south(),emitter.east(),emitter.west()}) level.setBlockAndUpdate(side,Blocks.AIR.defaultBlockState());
                    var player=server.getPlayerList().getPlayers().getFirst();
                    player.teleportTo(level,x+.5,y,z+.5,Set.of(),0,65,true);
                });
                world.getServer().runCommand("gamemode creative @a");
                context.waitFor(client -> ClientBlockLights.index().sourceCount()==0,200);
                for (var item : new net.minecraft.world.item.Item[]{Items.TORCH,Items.SOUL_TORCH,Items.GLOWSTONE}) {
                    var itemName=net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(item).getPath();
                    for (var slot : new EquipmentSlot[]{EquipmentSlot.MAINHAND,EquipmentSlot.OFFHAND}) {
                        world.getServer().runOnServer(server -> server.getPlayerList().getPlayers().getFirst().setItemSlot(slot,new ItemStack(item)));
                        context.waitTicks(12); ready(context);
                        var off=context.takeScreenshot("brightness-held-"+itemName+"-"+slot+"-off");
                        System.clearProperty("mcvulkanrt.dynamicLightsDisabled"); context.waitTicks(6); ready(context);
                        var on=context.takeScreenshot("brightness-held-"+itemName+"-"+slot+"-on");
                        measure(off,on,"held-"+itemName+"-"+slot,true);
                        context.runOnClient(client -> {
                            var position=HeldItemLights.position(client.player,slot);
                            if (position==null || position.distanceTo(client.player.position())>3) throw new AssertionError("Invalid current-frame hand position: "+position);
                            MCVulkanRTClient.LOG.info("HELD_LIGHT_POSITION: slot={}, world={}, relative={}",slot,position,position.subtract(client.player.position()));
                        });
                        System.setProperty("mcvulkanrt.dynamicLightsDisabled","true");
                        world.getServer().runOnServer(server -> server.getPlayerList().getPlayers().getFirst().setItemSlot(slot,ItemStack.EMPTY));
                    }
                }
                world.getServer().runCommand("gamemode spectator @a");
                world.getServer().runCommand("tp @a "+(x+.5)+" "+(y+3)+" "+(z-3.5)+" 0 35");
                world.getServer().runCommand("summon minecraft:item "+(x+.5)+" "+(y+1)+" "+(z+4.5)+" {Tags:[\"brightnessSource\"],Item:{id:\"minecraft:soul_torch\",count:1},NoGravity:1b,PickupDelay:32767}");
                context.waitTicks(10);ready(context);
                var droppedOff=context.takeScreenshot("brightness-dropped-off");
                System.clearProperty("mcvulkanrt.dynamicLightsDisabled");context.waitTicks(6);ready(context);
                var droppedOn=context.takeScreenshot("brightness-dropped-on");
                measure(droppedOff,droppedOn,"dropped-soul-torch",true);
                MCVulkanRTClient.LOG.info("LIGHT_BRIGHTNESS_ACCEPTANCE_OK: static={}, held=6, dropped=1",Boolean.getBoolean("mcvulkanrt.brightnessDynamicOnly")?0:9);
            } finally {
                System.clearProperty("mcvulkanrt.dynamicLightsDisabled"); System.clearProperty("mcvulkanrt.disabled");
                world.getServer().runOnServer(server -> server.halt(false));
            }
        }
    }
    private static void ready(ClientGameTestContext context) {
        long before=TerrainRenderer.deliveredFrames();
        context.waitFor(client -> {
            if (RenderStatus.current().mode()==RenderStatus.Mode.FALLBACK) throw new AssertionError(RenderStatus.current());
            return RenderStatus.current().mode()==RenderStatus.Mode.ACTIVE && TerrainRenderer.deliveredFrames()>before+5;
        },600);
    }
    private static void measure(Path before,Path after,String name,boolean dynamic) {
        try {
            var a=ImageIO.read(before.toFile());var b=ImageIO.read(after.toFile());
            long pixels=0,brighter=0,newClipped=0;double base=0,lit=0;int maximum=0;
            // Common white floor, excluding HUD, crosshair, item models and hotbar.
            for(int py=(int)(a.getHeight()*.62);py<(int)(a.getHeight()*.86);py++)
                for(int px=(int)(a.getWidth()*.2);px<(int)(a.getWidth()*.65);px++) {
                    int p=a.getRGB(px,py),q=b.getRGB(px,py);
                    int pr=p>>>16&255,pg=p>>>8&255,pb=p&255,qr=q>>>16&255,qg=q>>>8&255,qb=q&255;
                    int oldMax=Math.max(pr,Math.max(pg,pb)),newMax=Math.max(qr,Math.max(qg,qb));
                    if(newMax>oldMax+6) brighter++;
                    if(newMax>=254 && oldMax<250) newClipped++;
                    base+=(pr+pg+pb)/3.0;lit+=(qr+qg+qb)/3.0;maximum=Math.max(maximum,newMax);pixels++;
                }
            MCVulkanRTClient.LOG.info("LIGHT_BRIGHTNESS_PIXELS: name={}, dynamic={}, pixels={}, nativeMean={}, rtMean={}, brighter={}, newlyClipped={}, max={}",
                    name,dynamic,pixels,base/pixels,lit/pixels,brighter,newClipped,maximum);
            if(dynamic && brighter<100) throw new AssertionError("Dynamic source did not light floor: "+name+", pixels="+brighter);
            if(!dynamic && brighter>pixels*.01) throw new AssertionError("Static light was amplified twice: "+name+", pixels="+brighter);
            if(newClipped>pixels*.01) throw new AssertionError("Light clips the white floor: "+name+", pixels="+newClipped);
        } catch(java.io.IOException failure) { throw new IllegalStateException(failure); }
    }
}
