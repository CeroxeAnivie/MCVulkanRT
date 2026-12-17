package top.ceroxe.mcvulkanrt;

import java.nio.file.Path;
import java.util.Set;
import javax.imageio.ImageIO;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.gui.screens.worldselection.WorldCreationUiState;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import top.ceroxe.mcvulkanrt.bridge.TerrainBridge;
import top.ceroxe.mcvulkanrt.renderer.TerrainRenderer;
import top.ceroxe.mcvulkanrt.lighting.*;

/** Isolated functional evidence; this does not replace or rerun the accepted v3 performance baseline. */
final class ColoredLightGameTest {
    private ColoredLightGameTest() {}
    static void run(ClientGameTestContext context) {
        context.runOnClient(client->{
            client.options.framerateLimit().set(120); client.options.enableVsync().set(false);
            client.options.vignette().set(false); client.options.cloudStatus().set(net.minecraft.client.CloudStatus.OFF);
            client.options.chatVisibility().set(net.minecraft.world.entity.player.ChatVisiblity.HIDDEN);
        });
        try(var world=context.worldBuilder().adjustSettings(creator->{
            var flat=creator.getSettings().worldgenLoadContext().lookupOrThrow(Registries.WORLD_PRESET).getOrThrow(WorldPresets.FLAT);
            creator.setWorldType(new WorldCreationUiState.WorldTypeEntry(flat)); creator.setSeed("20261026");
        }).create()) {
            int[] origin=new int[3];
            try {
                System.clearProperty("mcvulkanrt.disabled");
                world.getServer().runCommand("gamerule minecraft:advance_time false");
                world.getServer().runCommand("gamerule minecraft:advance_weather false");
                world.getServer().runCommand("time set midnight");
                world.getServer().runCommand("weather clear");
                world.getServer().runCommand("gamemode spectator @a");
                world.getServer().runCommand("kill @e[type=!minecraft:player]");
                world.getServer().runOnServer(server->{
                    var player=server.getPlayerList().getPlayers().getFirst(); var level=server.overworld();
                    int x=player.blockPosition().getX(),z=player.blockPosition().getZ();
                    int y=level.getHeight(Heightmap.Types.WORLD_SURFACE,x,z);
                    origin[0]=x;origin[1]=y;origin[2]=z;
                    for(int dx=0;dx<=20;dx++) for(int dz=0;dz<=20;dz++) {
                        level.setBlockAndUpdate(new BlockPos(x+dx,y-1,z+dz),Blocks.CONCRETE.pick(net.minecraft.world.item.DyeColor.WHITE).defaultBlockState());
                        level.setBlockAndUpdate(new BlockPos(x+dx,y+8,z+dz),Blocks.STONE.defaultBlockState());
                    }
                    for(int h=0;h<8;h++) for(int a=0;a<=20;a++) {
                        level.setBlockAndUpdate(new BlockPos(x,y+h,z+a),Blocks.STONE.defaultBlockState());
                        level.setBlockAndUpdate(new BlockPos(x+20,y+h,z+a),Blocks.STONE.defaultBlockState());
                        level.setBlockAndUpdate(new BlockPos(x+a,y+h,z),Blocks.STONE.defaultBlockState());
                        level.setBlockAndUpdate(new BlockPos(x+a,y+h,z+20),Blocks.STONE.defaultBlockState());
                    }
                    player.teleportTo(level,x+12.5,y+4,z+2.5,Set.of(),0,25,true);
                });
                int x=origin[0],y=origin[1],z=origin[2];
                world.getConnection().waitForChunksRender();
                context.runOnClient(client->{client.player.setYRot(0);client.player.setXRot(25);});
                context.waitFor(client->ClientBlockLights.pendingChunks()==0 && TerrainBridge.environment().sunIntensity()==0,600);
                waitFrames(context);
                context.runOnClient(client->{
                    int warm=EmissionMaterials.block(Blocks.TORCH.defaultBlockState()).rgb();
                    int cool=EmissionMaterials.block(Blocks.SOUL_TORCH.defaultBlockState()).rgb();
                    MCVulkanRTClient.LOG.info("V4_COLOR_DIAGNOSTIC: modelTorch={}, rawTorch={}, modelSoul={}, rawSoul={}",
                            Integer.toHexString(warm), Integer.toHexString(EmissionColors.texture(net.minecraft.resources.Identifier.withDefaultNamespace("textures/block/torch.png"))),
                            Integer.toHexString(cool), Integer.toHexString(EmissionColors.texture(net.minecraft.resources.Identifier.withDefaultNamespace("textures/block/soul_torch.png"))));
                    if((warm>>>16 &255)<=(warm&255) || (cool&255)<=(cool>>>16&255)) throw new AssertionError("Authored torch chromaticities lost: "+Integer.toHexString(warm)+", "+Integer.toHexString(cool));
                    if(IntrinsicLightProbe.active()) throw new AssertionError("Probe leaked into normal rendering");
                    MCVulkanRTClient.LOG.info("V4_RESOURCE_COLORS_OK: torch={}, soulTorch={}",Integer.toHexString(warm),Integer.toHexString(cool));
                });
                // A real dropped luminous item has no native terrain lightmap contribution.
                world.getServer().runCommand("summon minecraft:item "+(x+7.5)+" "+(y+1.5)+" "+(z+11.5)+" {Tags:[\"v4source\"],Item:{id:\"minecraft:soul_torch\",count:1},NoGravity:1b,PickupDelay:32767}");
                context.waitFor(client->ClientDynamicLights.itemSources()>0,200);
                context.waitTicks(20);
                world.getServer().runCommand("tick freeze");
                System.setProperty("mcvulkanrt.dynamicLightsDisabled","true");waitFrames(context);
                Path nativeImage=context.takeScreenshot("v4-dark-room-dynamic-disabled");
                System.clearProperty("mcvulkanrt.dynamicLightsDisabled");waitFrames(context);
                Path colored=context.takeScreenshot("v4-soul-torch-dropped-colored-rt");
                compareAddedLight(nativeImage,colored,true);
                world.getServer().runCommand("tp @e[tag=v4source] "+(x+15.5)+" "+(y+1.5)+" "+(z+11.5));
                context.waitTicks(20);waitFrames(context);
                context.takeScreenshot("v4-soul-torch-dropped-moved");
                world.getServer().runCommand("kill @e[tag=v4source]");
                context.waitFor(client->ClientDynamicLights.itemSources()==0,200);waitFrames(context);
                 Path removed=context.takeScreenshot("v4-dropped-source-removed");
                 compareAddedLight(nativeImage,removed,false);
                 MCVulkanRTClient.LOG.info("V4_DROPPED_COLOR_MOVE_RETIRE_OK");
                 // Both hands and equipment use the same authored item/block emission.
                for(var slot:new EquipmentSlot[]{EquipmentSlot.MAINHAND,EquipmentSlot.OFFHAND,EquipmentSlot.HEAD}) {
                    world.getServer().runOnServer(server->server.getPlayerList().getPlayers().getFirst().setItemSlot(slot,new ItemStack(Items.SOUL_TORCH)));
                    context.waitFor(client->ClientDynamicLights.itemSources()>0,200);
                    waitFrames(context);
                    context.takeScreenshot("v4-equipment-"+slot.getName());
                    world.getServer().runOnServer(server->server.getPlayerList().getPlayers().getFirst().setItemSlot(slot,ItemStack.EMPTY));
                    context.waitFor(client->ClientDynamicLights.itemSources()==0,200);
                }
                MCVulkanRTClient.LOG.info("V4_BOTH_HANDS_EQUIPMENT_OK");
                world.getServer().runCommand("tick unfreeze");
                world.getServer().runCommand("summon minecraft:pig "+(x+7)+" "+y+" "+(z+12)+" {Tags:[\"v4source\"],NoAI:1b,NoGravity:1b}");
                context.waitTicks(10);waitFrames(context);
                context.runOnClient(client->{if(ClientDynamicLights.entitySources()!=0) throw new AssertionError("Ordinary lit mob became an emitter");});
                world.getServer().runOnServer(server->{
                    var level=server.overworld();
                    for(var entity:level.getAllEntities()) if(entity.entityTags().contains("v4source")) {
                        entity.setRemainingFireTicks(100); entity.setSharedFlagOnFire(true);
                    }
                });
                context.waitFor(client->ClientDynamicLights.entitySources()>0,200);
                context.takeScreenshot("v4-burning-entity");
                world.getServer().runCommand("kill @e[tag=v4source]");
                world.getServer().runCommand("summon minecraft:glow_squid "+(x+7)+" "+(y+2)+" "+(z+12)+" {Tags:[\"v4source\"],NoAI:1b,NoGravity:1b}");
                context.waitFor(client->ClientDynamicLights.entitySources()>0,200);
                context.takeScreenshot("v4-glow-squid");
                world.getServer().runCommand("kill @e[tag=v4source]");
                world.getServer().runCommand("summon minecraft:blaze "+(x+7)+" "+y+" "+(z+12)+" {Tags:[\"v4source\"],NoAI:1b,NoGravity:1b}");
                context.waitFor(client->ClientDynamicLights.entitySources()>0,200);
                context.runOnClient(client->{if(ClientDynamicLights.entitySources()==0)throw new AssertionError("Blaze native fullbright source missing");});
                world.getServer().runCommand("kill @e[tag=v4source]");
                world.getServer().runCommand("summon minecraft:ender_crystal "+(x+7.5)+" "+(y+2)+" "+(z+12.5)+" {Tags:[\"v4source\"],ShowBottom:0b}");
                context.waitFor(client->ClientDynamicLights.capture(null).sourceCount()>0,200);
                context.runOnClient(client->{if(ClientDynamicLights.entitySources()==0)throw new AssertionError("End crystal body source missing");});
                world.getServer().runCommand("kill @e[tag=v4source]");
                world.getServer().runCommand("summon minecraft:warden "+(x+7)+" "+y+" "+(z+12)+" {Tags:[\"v4source\"],NoAI:1b,NoGravity:1b}");
                context.waitFor(client->ClientDynamicLights.layerSources()>0,200);
                context.takeScreenshot("v4-emissive-layers-warden");
                world.getServer().runCommand("kill @e[tag=v4source]");
                MCVulkanRTClient.LOG.info("V4_INTRINSIC_ENTITY_FIRE_LAYERS_AND_AMBIENT_REJECTION_OK");
                world.getServer().runCommand("tick unfreeze");
                context.runOnClient(client->{
                    client.particleEngine.clearParticles();
                    var particle=client.particleEngine.createParticle(ParticleTypes.SOUL_FIRE_FLAME,x+8,y+1,z+10,0,0,0);
                    if(particle==null) throw new AssertionError("Particle was rejected");
                    particle.setLifetime(200);
                });
                context.waitFor(client->ClientDynamicLights.particleSources()>0,200);
                context.takeScreenshot("v4-emissive-particle");
                context.runOnClient(client->client.particleEngine.clearParticles());
                context.waitFor(client->ClientDynamicLights.particleSources()==0,200);
                MCVulkanRTClient.LOG.info("V4_PARTICLE_EMISSION_AND_RETIRE_OK");
                // Authored display state, not a hard-coded entity-type intensity table.
                world.getServer().runCommand("summon minecraft:block_display "+(x+7)+" "+(y+2)+" "+(z+12)+" {Tags:[\"v4source\"],block_state:{Name:\"minecraft:sea_lantern\"}}");
                context.waitFor(client->ClientDynamicLights.capture(null).sourceCount()>0,200);
                context.takeScreenshot("v4-emitting-display");
                world.getServer().runCommand("kill @e[tag=v4source]");
                // Open-air beacon outside the test room, with an actual colored beam segment.
                world.getServer().runOnServer(server->{
                    var level=server.overworld();
                    for(int dx=-1;dx<=1;dx++) for(int dz=-1;dz<=1;dz++)
                        level.setBlockAndUpdate(new BlockPos(x+26+dx,y-1,z+10+dz),Blocks.IRON_BLOCK.defaultBlockState());
                    level.setBlockAndUpdate(new BlockPos(x+26,y,z+10),Blocks.BEACON.defaultBlockState());
                    level.setBlockAndUpdate(new BlockPos(x+26,y+2,z+10),Blocks.STAINED_GLASS.pick(net.minecraft.world.item.DyeColor.BLUE).defaultBlockState());
                });
                var beamRange=new BlockLightIndex.SectionRange((x+24)>>4,(y-1)>>4,(z+8)>>4,(x+28)>>4,(y+16)>>4,(z+12)>>4);
                context.waitFor(client->{ClientDynamicLights.capture(beamRange);return ClientDynamicLights.beamSources()>0;},400);
                context.runOnClient(client->{if(ClientDynamicLights.moonIntensity()<=0) throw new AssertionError("Full moon missing");});
                MCVulkanRTClient.LOG.info("V4_COLORED_BEACON_AND_MOON_OK");
                sourcePressure(context,world,x,y,z);
                MCVulkanRTClient.LOG.info("V4_FUNCTIONAL_ACCEPTANCE_OK: RT={}, delivered={}, nativeColorPreserved=true, materialReflections=false",RenderStatus.current(),TerrainRenderer.deliveredFrames());
            } finally {
                System.clearProperty("mcvulkanrt.dynamicLightsDisabled");
                world.getServer().runOnServer(server->server.halt(false));
            }
        }
        context.waitFor(client->ClientBlockLights.index().sourceCount()==0 && ClientDynamicLights.itemSources()==0,100);
    }
    private static void sourcePressure(ClientGameTestContext context,TestSingleplayerContext world,int x,int y,int z) {
        world.getServer().runCommand("tick unfreeze");
        pressureStage(context,world,x,y,z,"low",16,4,8,8);
        pressureStage(context,world,x,y,z,"medium",48,8,32,40);
        pressureStage(context,world,x,y,z,"high",192,16,64,240);
        world.getServer().runCommand("kill @e[tag=v4stress]");
        world.getServer().runCommand("fill "+(x+2)+" "+(y-1)+" "+(z+2)+" "+(x+17)+" "+(y-1)+" "+(z+17)+" minecraft:white_concrete");
        context.runOnClient(client->client.particleEngine.clearParticles());
        MCVulkanRTClient.LOG.info("EMISSION_SOURCE_STRESS_OK");
    }
    private static void pressureStage(ClientGameTestContext context,TestSingleplayerContext world,int x,int y,int z,
                                      String tier,int blazes,int wardens,int blocks,int particleCount) {
        world.getServer().runCommand("kill @e[tag=v4stress]");
        world.getServer().runCommand("fill "+(x+2)+" "+(y-1)+" "+(z+2)+" "+(x+17)+" "+(y-1)+" "+(z+17)+" minecraft:white_concrete");
        context.runOnClient(client->client.particleEngine.clearParticles());
        world.getServer().runOnServer(server->{
            for(int i=0;i<blazes+wardens;i++){
                int dx=3+i%12,dz=3+(i/12%12);
                String kind=i<blazes?"blaze":"warden";
                server.getCommands().performPrefixedCommand(server.createCommandSourceStack(),
                        "summon minecraft:"+kind+" "+(x+dx)+" "+(y+1)+" "+(z+dz)+" {Tags:[\"v4stress\"],NoAI:1b,NoGravity:1b}");
            }
            for(int i=0;i<blocks;i++){
                int dx=2+i%16,dz=2+i/16;
                server.overworld().setBlockAndUpdate(new BlockPos(x+dx,y-1,z+dz),Blocks.SEA_LANTERN.defaultBlockState());
            }
        });
        context.runOnClient(client->{
            for(int i=0;i<particleCount;i++){
                double px=x+3+i%12,pz=z+3+(i/12%12),py=y+1+(i%4)*.2;
                var particle=switch(i%4){
                    case 0 -> client.particleEngine.createParticle(ParticleTypes.SOUL_FIRE_FLAME,px,py,pz,0,0,0);
                    case 1 -> client.particleEngine.createParticle(ParticleTypes.ELECTRIC_SPARK,px,py,pz,0,0,0);
                    case 2 -> client.particleEngine.createParticle(ParticleTypes.FIREWORK,px,py,pz,0,0,0);
                    default -> client.particleEngine.createParticle(ParticleTypes.GLOW,px,py,pz,0,0,0);
                };
                if(particle!=null)particle.setLifetime(200);
            }
        });
        context.waitFor(client->ClientDynamicLights.entitySources()>=blazes/2&&ClientDynamicLights.particleSources()>=particleCount/2,400);
        long[] samples=new long[120];
        context.runOnClient(client->{
            for(int i=0;i<samples.length;i++){
                long sampleStart=System.nanoTime();ClientDynamicLights.capture(null);samples[i]=System.nanoTime()-sampleStart;
            }
            java.util.Arrays.sort(samples);
            double mean=java.util.Arrays.stream(samples).average().orElse(0)/1_000_000.0;
            MCVulkanRTClient.LOG.info("EMISSION_SOURCE_STRESS_CAPTURE: tier={}, entities={}, items={}, layers={}, particles={}, blockSources={}, p50Ms={}, p95Ms={}, maxMs={}, meanMs={}",
                    tier,ClientDynamicLights.entitySources(),ClientDynamicLights.itemSources(),ClientDynamicLights.layerSources(),ClientDynamicLights.particleSources(),
                    ClientBlockLights.index().sourceCount(),samples[60]/1_000_000.0,samples[113]/1_000_000.0,samples[119]/1_000_000.0,mean);
            if(ClientDynamicLights.rejectedSources()!=0)throw new AssertionError("Rejected light sources at "+tier+": "+ClientDynamicLights.rejectedSources());
        });
        long before=TerrainRenderer.deliveredFrames(),renderStart=System.nanoTime();
        context.waitTicks(100);waitFrames(context);
        long elapsed=System.nanoTime()-renderStart,frames=TerrainRenderer.deliveredFrames()-before;
        MCVulkanRTClient.LOG.info("EMISSION_SOURCE_STRESS_RENDER: tier={}, deliveredFrames={}, wallSeconds={}, deliveredFps={}",tier,frames,elapsed/1e9,frames/(elapsed/1e9));
    }
    private static void waitFrames(ClientGameTestContext context) {
        long before=TerrainRenderer.deliveredFrames();
        context.waitFor(client->{
            if(RenderStatus.current().mode()==RenderStatus.Mode.FALLBACK) throw new AssertionError(RenderStatus.current());
            return RenderStatus.current().mode()==RenderStatus.Mode.ACTIVE && TerrainRenderer.deliveredFrames()>before+5;
        },2400);
    }
    private static void compareAddedLight(Path before,Path after,boolean expected) {
        try {
            var a=ImageIO.read(before.toFile());var b=ImageIO.read(after.toFile());
            long bright=0,cool=0;
            // Floor only: exclude the luminous item itself, HUD and all menus.
            for(int y=a.getHeight()/2;y<a.getHeight()-30;y++) for(int x=30;x<a.getWidth()-30;x++) {
                int p=a.getRGB(x,y),q=b.getRGB(x,y);
                int dr=(q>>>16&255)-(p>>>16&255),db=(q&255)-(p&255);
                if(Math.max(dr,db)>6) bright++;
                if(db>dr+3 && db>6) cool++;
            }
            if(expected && (bright<300 || cool<100)) throw new AssertionError("No colored dynamic illumination: bright="+bright+", cool="+cool);
            if(!expected && bright>30) throw new AssertionError("Retired light survived: "+bright);
            MCVulkanRTClient.LOG.info("V4_COLOR_FLOOR_PIXELS_OK: expected={}, bright={}, blueDominant={}, before={}, after={}",expected,bright,cool,before,after);
        }catch(java.io.IOException failure){throw new IllegalStateException(failure);}
    }
}
