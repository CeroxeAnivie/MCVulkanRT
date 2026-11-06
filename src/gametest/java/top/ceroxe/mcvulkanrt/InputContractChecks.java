package top.ceroxe.mcvulkanrt;

import java.time.Duration;
import java.util.Set;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.CameraType;
import net.minecraft.world.level.storage.LevelResource;
import top.ceroxe.mcvulkanrt.benchmark.RealtimeWindow;
import top.ceroxe.mcvulkanrt.bridge.TerrainBridge;
import top.ceroxe.mcvulkanrt.diagnostics.RenderCosts;
import top.ceroxe.mcvulkanrt.renderer.TerrainRenderer;

/** Exercise real MC state changes in one hidden client before handing an ordinary client to the user. */
final class InputContractChecks {
    private InputContractChecks() {}
    static void run(ClientGameTestContext context,TestSingleplayerContext world) {
        int fov=context.computeOnClient(client->client.options.fov().get());
        for(var type:CameraType.values()) {
            context.runOnClient(client->client.options.setCameraType(type));
            fresh(context,"camera-"+type,1);
        }
        context.runOnClient(client->client.options.setCameraType(CameraType.FIRST_PERSON));
        for(int value:new int[]{30,110,fov}) {
            context.runOnClient(client->client.options.fov().set(value));fresh(context,"fov-"+value,1);
        }
        world.getServer().runCommand("effect give @a minecraft:instant_health 1 5 true");
        world.getServer().runCommand("damage @a 1 minecraft:generic");fresh(context,"hurt-camera",1);
        world.getServer().runCommand("effect give @a minecraft:nausea 4 0 true");fresh(context,"nausea-camera",3);
        world.getServer().runCommand("effect clear @a");
        for(String command:new String[]{"time set night","weather thunder","time set noon","weather clear"}) {
            world.getServer().runCommand(command);fresh(context,command,1);
        }
        world.getServer().runCommand("execute at @p run summon minecraft:pig ~ ~ ~ {Tags:[\"rt_input_check\"]}");
        fresh(context,"entity-add",1);
        world.getServer().runCommand("kill @e[tag=rt_input_check]");fresh(context,"entity-remove",1);
        world.getServer().runOnServer(server->{
            var player=server.getPlayerList().getPlayers().getFirst();
            var pos=player.blockPosition().offset(2,1,0);var state=server.overworld().getBlockState(pos);
            server.overworld().setBlockAndUpdate(pos,net.minecraft.world.level.block.Blocks.GLOWSTONE.defaultBlockState());
            server.overworld().setBlockAndUpdate(pos,state);
        });
        fresh(context,"block-light-recompile",1);
        world.getServer().runCommand("gamemode creative @a");
        world.getServer().runOnServer(server->{
            var player=server.getPlayerList().getPlayers().getFirst();
            player.teleportTo(server.overworld(),.5,160,112.5,Set.of(),0,55,true);
        });
        for(float yaw:new float[]{0,90,180,270}) {
            context.runOnClient(client->client.player.setYRot(yaw));fresh(context,"creative-flight-yaw-"+yaw,2);
        }
        ComplexTerrainBenchmark.awaitStable(context,"full-flight-scene",2,2400);
        long geometry=context.computeOnClient(client->TerrainBridge.snapshot().sections().stream().mapToLong(s->{
            var mesh=s.mesh();return 60L*mesh.frames().vertexCount()+4L*mesh.indexCount()+8L*(mesh.indexCount()/3);
        }).sum());
        MCVulkanRTClient.LOG.info("MC_INPUT_FLIGHT_BUDGET: activeTerrainPayloadBytes={}, oldGeometryLimitBytes=268435456, newGeometryLimitBytes={}",
                geometry,TerrainRenderer.configuration().resources().geometryBytes());
        if(geometry<=268435456L)throw new AssertionError("Flight regression did not reach the previously rejected geometry size");
        fresh(context,"flight-over-old-budget",2);
        ComplexTerrainBenchmark.resizeRoundTrip(context,2560,1600);
        var reload=context.computeOnClient(client->client.reloadResourcePacks());
        context.waitFor(client->reload.isDone(),1200);reload.join();
        ComplexTerrainBenchmark.awaitStable(context,"resource-reload",2,2400);fresh(context,"resource-reload",1);
        context.runOnClient(client->RenderCosts.enabled(false));
        context.waitFor(client->!top.ceroxe.mcvulkanrt.diagnostics.CostRecording.running(),200);
        world.getServer().runCommand("time set night");fresh(context,"diagnostics-off-night",2);
        world.getServer().runCommand("time set noon");
        world.getServer().runCommand("gamemode survival @a");
        world.getServer().runOnServer(server->{
            var player=server.getPlayerList().getPlayers().getFirst();
            player.teleportTo(server.overworld(),.5,server.overworld().getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.WORLD_SURFACE,0,112)+1,112.5,Set.of(),135,15,true);
            MCVulkanRTClient.LOG.info("MC_MANUAL_WORLD: {}",server.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize());
        });
        fresh(context,"manual-world-restored",2);
        MCVulkanRTClient.LOG.info("MC_INPUT_CONTRACT_OK: camera=true, fov=true, hurt=true, nausea=true, timeWeather=true, entity=true, block=true, flightOverOldBudget=true, resize=true, resourceReload=true, diagnosticsOff=true, fallback=0");
    }
    private static void fresh(ClientGameTestContext context,String name,int seconds) {
        long before=TerrainRenderer.deliveredFrames();long until=System.nanoTime()+seconds*1_000_000_000L;
        RealtimeWindow.run(Duration.ofSeconds(seconds+10),()->{
            if(RenderStatus.current().mode()==RenderStatus.Mode.FALLBACK)throw new AssertionError("RT fallback: "+name);
            return System.nanoTime()>=until;
        });
        context.waitFor(client->{
            if(RenderStatus.current().mode()==RenderStatus.Mode.FALLBACK)throw new AssertionError("RT fallback: "+name);
            return RenderStatus.current().mode()==RenderStatus.Mode.ACTIVE&&TerrainRenderer.deliveredFrames()>=before+5;
        },600);
        MCVulkanRTClient.LOG.info("MC_INPUT_CASE_OK: name={}, freshFrames={}",name,TerrainRenderer.deliveredFrames()-before);
    }
}
