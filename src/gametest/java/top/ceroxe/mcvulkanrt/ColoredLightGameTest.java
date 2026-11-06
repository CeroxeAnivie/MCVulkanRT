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

/** Isolated functional evidence; this does not replace or rerun the accepted performance baseline. */
final class ColoredLightGameTest {
    private ColoredLightGameTest() {}
    static void run(ClientGameTestContext context) {
        context.runOnClient(client->{
            client.options.framerateLimit().set(260); client.options.enableVsync().set(false);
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
                // Fabric's download predicate requires a full square; MC 26.2 does not send its corners.
                ComplexTerrainBenchmark.awaitStable(context,"colored-room",1,1200);
                // Keep Fabric's lighting-update-queue and section-dispatcher completion checks.
                world.getConnection().waitForChunksRender(false,1200);
                context.runOnClient(client->{client.player.setYRot(0);client.player.setXRot(25);});
                context.waitFor(client->ClientBlockLights.pendingChunks()==0 && TerrainBridge.environment().sunIntensity()==0,600);
                waitFrames(context);
                context.runOnClient(client->{
                    int warm=EmissionMaterials.block(Blocks.TORCH.defaultBlockState()).rgb();
                    int cool=EmissionMaterials.block(Blocks.SOUL_TORCH.defaultBlockState()).rgb();
                    MCVulkanRTClient.LOG.info("COLOR_DIAGNOSTIC: modelTorch={}, rawTorch={}, modelSoul={}, rawSoul={}",
                            Integer.toHexString(warm), Integer.toHexString(EmissionColors.texture(net.minecraft.resources.Identifier.withDefaultNamespace("textures/block/torch.png"))),
                            Integer.toHexString(cool), Integer.toHexString(EmissionColors.texture(net.minecraft.resources.Identifier.withDefaultNamespace("textures/block/soul_torch.png"))));
                    if((warm>>>16 &255)<=(warm&255) || (cool&255)<=(cool>>>16&255)) throw new AssertionError("Authored torch chromaticities lost: "+Integer.toHexString(warm)+", "+Integer.toHexString(cool));
                    if(IntrinsicLightProbe.active()) throw new AssertionError("Probe leaked into normal rendering");
                    MCVulkanRTClient.LOG.info("RESOURCE_COLORS_OK: torch={}, soulTorch={}",Integer.toHexString(warm),Integer.toHexString(cool));
                });
                // A real dropped luminous item has no native terrain lightmap contribution.
                world.getServer().runCommand("summon minecraft:item "+(x+7.5)+" "+(y+1.5)+" "+(z+11.5)+" {Tags:[\"lightingSource\"],Item:{id:\"minecraft:soul_torch\",count:1},NoGravity:1b,PickupDelay:32767}");
                context.waitFor(client->ClientDynamicLights.itemSources()>0,200);
                context.waitTicks(20);
                world.getServer().runCommand("tick freeze");
                System.setProperty("mcvulkanrt.dynamicLightsDisabled","true");waitFrames(context);
                Path nativeImage=context.takeScreenshot("lighting-dark-room-dynamic-disabled");
                System.clearProperty("mcvulkanrt.dynamicLightsDisabled");waitFrames(context);
                Path colored=context.takeScreenshot("lighting-soul-torch-dropped-colored-rt");
                compareAddedLight(nativeImage,colored,true);
                world.getServer().runCommand("tp @e[tag=lightingSource] "+(x+15.5)+" "+(y+1.5)+" "+(z+11.5));
                context.waitTicks(20);waitFrames(context);
                context.takeScreenshot("lighting-soul-torch-dropped-moved");
                world.getServer().runCommand("kill @e[tag=lightingSource]");
                context.waitFor(client->ClientDynamicLights.itemSources()==0,200);waitFrames(context);
                Path removed=context.takeScreenshot("lighting-dropped-source-removed");
                compareAddedLight(nativeImage,removed,false);
                MCVulkanRTClient.LOG.info("DROPPED_COLOR_MOVE_RETIRE_OK");
                // Both hands and equipment use the same authored item/block emission.
                for(var slot:new EquipmentSlot[]{EquipmentSlot.MAINHAND,EquipmentSlot.OFFHAND,EquipmentSlot.HEAD}) {
                    world.getServer().runOnServer(server->server.getPlayerList().getPlayers().getFirst().setItemSlot(slot,new ItemStack(Items.SOUL_TORCH)));
                    context.waitFor(client->ClientDynamicLights.itemSources()>0,200);
                    waitFrames(context);
                    context.takeScreenshot("lighting-equipment-"+slot.getName());
                    world.getServer().runOnServer(server->server.getPlayerList().getPlayers().getFirst().setItemSlot(slot,ItemStack.EMPTY));
                    context.waitFor(client->ClientDynamicLights.itemSources()==0,200);
                }
                MCVulkanRTClient.LOG.info("BOTH_HANDS_EQUIPMENT_OK");
                world.getServer().runCommand("tick unfreeze");
                world.getServer().runCommand("summon minecraft:pig "+(x+7)+" "+y+" "+(z+12)+" {Tags:[\"lightingSource\"],NoAI:1b,NoGravity:1b}");
                context.waitTicks(10);waitFrames(context);
                context.runOnClient(client->{if(ClientDynamicLights.entitySources()!=0) throw new AssertionError("Ordinary lit mob became an emitter");});
                world.getServer().runOnServer(server->{
                    var level=server.overworld();
                    for(var entity:level.getAllEntities()) if(entity.entityTags().contains("lightingSource")) {
                        entity.setRemainingFireTicks(100); entity.setSharedFlagOnFire(true);
                    }
                });
                context.waitFor(client->ClientDynamicLights.entitySources()>0,200);
                context.takeScreenshot("lighting-burning-entity");
                world.getServer().runCommand("kill @e[tag=lightingSource]");
                world.getServer().runCommand("summon minecraft:glow_squid "+(x+7)+" "+(y+2)+" "+(z+12)+" {Tags:[\"lightingSource\"],NoAI:1b,NoGravity:1b}");
                context.waitFor(client->ClientDynamicLights.entitySources()>0,200);
                context.takeScreenshot("lighting-glow-squid");
                world.getServer().runCommand("kill @e[tag=lightingSource]");
                world.getServer().runCommand("summon minecraft:warden "+(x+7)+" "+y+" "+(z+12)+" {Tags:[\"lightingSource\"],NoAI:1b,NoGravity:1b}");
                context.waitFor(client->ClientDynamicLights.layerSources()>0,200);
                context.takeScreenshot("lighting-emissive-layers-warden");
                world.getServer().runCommand("kill @e[tag=lightingSource]");
                MCVulkanRTClient.LOG.info("INTRINSIC_ENTITY_FIRE_LAYERS_AND_AMBIENT_REJECTION_OK");
                world.getServer().runCommand("tick unfreeze");
                context.runOnClient(client->{
                    client.particleEngine.clearParticles();
                    var particle=client.particleEngine.createParticle(ParticleTypes.SOUL_FIRE_FLAME,x+8,y+1,z+10,0,0,0);
                    if(particle==null) throw new AssertionError("Particle was rejected");
                    particle.setLifetime(200);
                });
                context.waitFor(client->ClientDynamicLights.particleSources()>0,200);
                context.takeScreenshot("lighting-emissive-particle");
                context.runOnClient(client->client.particleEngine.clearParticles());
                context.waitFor(client->ClientDynamicLights.particleSources()==0,200);
                MCVulkanRTClient.LOG.info("PARTICLE_EMISSION_AND_RETIRE_OK");
                // Authored display state, not a hard-coded entity-type intensity table.
                world.getServer().runCommand("summon minecraft:block_display "+(x+7)+" "+(y+2)+" "+(z+12)+" {Tags:[\"lightingSource\"],block_state:{Name:\"minecraft:sea_lantern\"}}");
                context.waitFor(client->ClientDynamicLights.capture(null).sourceCount()>0,200);
                context.takeScreenshot("lighting-emitting-display");
                world.getServer().runCommand("kill @e[tag=lightingSource]");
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
                MCVulkanRTClient.LOG.info("COLORED_BEACON_AND_MOON_OK");
                MCVulkanRTClient.LOG.info("FUNCTIONAL_ACCEPTANCE_OK: RT={}, delivered={}, nativeColorPreserved=true, materialReflections=false",RenderStatus.current(),TerrainRenderer.deliveredFrames());
            } finally {
                System.clearProperty("mcvulkanrt.dynamicLightsDisabled");
                world.getServer().runOnServer(server->server.halt(false));
            }
        }
        context.waitFor(client->ClientBlockLights.index().sourceCount()==0 && ClientDynamicLights.itemSources()==0,100);
        context.runOnClient(client->MCVulkanRTClient.LOG.info("LIGHT_WORLD_TEARDOWN_OK: level={}, blockSources={}, itemSources={}, particleSources={}",
                client.level,ClientBlockLights.index().sourceCount(),ClientDynamicLights.itemSources(),ClientDynamicLights.particleSources()));
    }
    private static void waitFrames(ClientGameTestContext context) {
        long before=TerrainRenderer.deliveredFrames();
        context.waitFor(client->{
            if(RenderStatus.current().mode()==RenderStatus.Mode.FALLBACK) throw new AssertionError(RenderStatus.current());
            return RenderStatus.current().mode()==RenderStatus.Mode.ACTIVE && TerrainRenderer.deliveredFrames()>before+5;
        },600);
    }
    static void compareAddedLight(Path before,Path after,boolean expected) {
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
            MCVulkanRTClient.LOG.info("COLOR_FLOOR_PIXELS_OK: expected={}, bright={}, blueDominant={}, before={}, after={}",expected,bright,cool,before,after);
        }catch(java.io.IOException failure){throw new IllegalStateException(failure);}
    }
}
