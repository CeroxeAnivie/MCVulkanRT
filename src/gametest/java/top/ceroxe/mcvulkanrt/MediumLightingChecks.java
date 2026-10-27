package top.ceroxe.mcvulkanrt;

import java.util.*;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import com.google.gson.GsonBuilder;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.gui.screens.worldselection.WorldCreationUiState;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import top.ceroxe.mcvulkanrt.renderer.TerrainRenderer;
import top.ceroxe.mcvulkanrt.renderer.LightingQuality;

/** Real Minecraft admission, waterlogged shapes, interior camera, weather and volume retirement. */
final class MediumLightingChecks {
    static void run(ClientGameTestContext context) {
        LightingQuality.reset();
        List<Map<String,Object>> captures=new ArrayList<>();
        context.runOnClient(client->{client.options.renderDistance().set(5);client.options.framerateLimit().set(90);client.options.enableVsync().set(false);
            client.options.chatVisibility().set(net.minecraft.world.entity.player.ChatVisiblity.HIDDEN);client.options.vignette().set(false);});
        try(var world=context.worldBuilder().adjustSettings(creator->{
            var flat=creator.getSettings().worldgenLoadContext().lookupOrThrow(Registries.WORLD_PRESET).getOrThrow(WorldPresets.FLAT);
            creator.setWorldType(new WorldCreationUiState.WorldTypeEntry(flat));creator.setSeed("20261027");
        }).create()) {
            try {
                int[] coordinates=new int[3];
                world.getServer().runCommand("gamerule minecraft:spawn_mobs false");
                world.getServer().runCommand("gamerule minecraft:advance_time false");
                world.getServer().runCommand("gamerule minecraft:advance_weather false");
                world.getServer().runCommand("time set noon");world.getServer().runCommand("gamemode spectator @a");
                world.getServer().runOnServer(server->{
                    var level=server.overworld();var player=server.getPlayerList().getPlayers().getFirst();
                    int x=player.blockPosition().getX(),z=player.blockPosition().getZ(),y=level.getHeight(Heightmap.Types.WORLD_SURFACE,x,z);
                    coordinates[0]=x;coordinates[1]=y;coordinates[2]=z;
                    for(int dx=0;dx<20;dx++) for(int dz=0;dz<20;dz++) {
                        level.setBlock(new BlockPos(x+dx,y-1,z+dz),Blocks.QUARTZ_BLOCK.defaultBlockState(),3);
                        if(dx>=5&&dx<=13&&dz>=7&&dz<=15) for(int dy=0;dy<=3;dy++) {
                            boolean edge=dx==5||dx==13||dz==7||dz==15;
                            level.setBlock(new BlockPos(x+dx,y+dy,z+dz),edge?Blocks.GLASS.defaultBlockState():Blocks.WATER.defaultBlockState(),3);
                        }
                    }
                    level.setBlock(new BlockPos(x+9,y+1,z+11),Blocks.GLASS.defaultBlockState(),3);
                    level.setBlock(new BlockPos(x+15,y,z+12),Blocks.ICE.defaultBlockState(),3);
                    level.setBlock(new BlockPos(x+16,y,z+12),Blocks.OAK_STAIRS.defaultBlockState()
                            .setValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.WATERLOGGED,true),3);
                    player.teleportTo(level,x+9.5,y+4,z+3.5,Set.of(),0,20,true);
                });
                world.getConnection().waitForChunksRender();ready(context);
                context.waitFor(client->TerrainRenderer.mediumVolumes()>0,200);
                captures.add(capturePair(context,"lighting-medium-water-glass-ice-waterlogged-outside"));
                world.getServer().runOnServer(server->{var player=server.getPlayerList().getPlayers().getFirst();
                    player.teleportTo(server.overworld(),coordinates[0]+8.5,coordinates[1]+1.5,coordinates[2]+10.5,Set.of(),0,0,true);});
                context.waitTicks(10);ready(context);captures.add(capturePair(context,"lighting-medium-underwater-nested-glass"));
                world.getServer().runCommand("weather rain 1000000");context.waitTicks(120);ready(context);
                captures.add(capturePair(context,"lighting-medium-rain-and-water"));
                writeReproduction(coordinates,captures);
                world.getServer().runCommand("weather clear");
                world.getServer().runOnServer(server->{
                    var level=server.overworld();
                    for(int dx=0;dx<20;dx++) for(int dz=0;dz<20;dz++) for(int dy=0;dy<=4;dy++)
                        level.setBlock(new BlockPos(coordinates[0]+dx,coordinates[1]+dy,coordinates[2]+dz),Blocks.AIR.defaultBlockState(),3);
                });
                context.waitFor(client->TerrainRenderer.mediumVolumes()==0,600);ready(context);
                MCVulkanRTClient.LOG.info("MC_MEDIUM_ADMISSION_INTERIOR_WEATHER_RETIRE_OK: {}",RenderStatus.current());
            } finally {world.getServer().runOnServer(server->server.halt(false));}
        }
    }
    private static Map<String,Object> capturePair(ClientGameTestContext context,String label) {
        Map<String,Object> capture=new LinkedHashMap<>();capture.put("label",label);
        context.runOnClient(client->{
            var position=client.gameRenderer.mainCamera().position();
            var target=client.gameRenderer.mainRenderTarget();
            capture.put("cameraPosition",new double[]{position.x,position.y,position.z});
            capture.put("playerRotation",new float[]{client.player.getYRot(),client.player.getXRot()});
            capture.put("viewport",new int[]{target.width,target.height});
            capture.put("quality",LightingQuality.current());
        });
        context.runOnClient(client->System.setProperty("mcvulkanrt.disabled","true"));
        try {context.waitTicks(4);capture.put("nativeScreenshot",context.takeScreenshot(label+"-native").toAbsolutePath().toString());}
        finally {context.runOnClient(client->System.clearProperty("mcvulkanrt.disabled"));}
        ready(context);capture.put("rtScreenshot",context.takeScreenshot(label+"-rt").toAbsolutePath().toString());
        return capture;
    }
    private static void writeReproduction(int[] origin,List<Map<String,Object>> captures) {
        Map<String,Object> reproduction=new LinkedHashMap<>();
        reproduction.put("seed","20261027");reproduction.put("worldPreset","minecraft:flat");
        reproduction.put("sceneOrigin",origin.clone());reproduction.put("captures",captures);
        reproduction.put("sceneSource","src/gametest/java/top/ceroxe/mcvulkanrt/MediumLightingChecks.java");
        reproduction.put("purpose","Functional image comparison. No performance or memory measurements.");
        try {
            Path api=Path.of(top.ceroxe.rt.renderer.api.Renderer.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            reproduction.put("rendererApi",api.toString());
            reproduction.put("rendererApiSha256",HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(api))));
            Path output=Path.of("screenshots","lighting-medium-reproduction.json");
            Files.writeString(output,new GsonBuilder().setPrettyPrinting().create().toJson(reproduction),StandardCharsets.UTF_8);
            MCVulkanRTClient.LOG.info("MC_MEDIUM_REPRODUCTION: {}",output.toAbsolutePath());
        } catch(Exception failure) {throw new IllegalStateException("Cannot record the exact functional comparison inputs",failure);}
    }
    private static void ready(ClientGameTestContext context) {
        long before=TerrainRenderer.deliveredFrames();
        context.waitFor(client->{
            if(RenderStatus.current().mode()==RenderStatus.Mode.FALLBACK) throw new AssertionError("Medium renderer fell back");
            return RenderStatus.current().mode()==RenderStatus.Mode.ACTIVE&&TerrainRenderer.deliveredFrames()>before+5;
        },600);
    }
}
