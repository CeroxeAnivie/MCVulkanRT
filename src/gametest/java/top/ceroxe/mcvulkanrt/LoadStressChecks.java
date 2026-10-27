package top.ceroxe.mcvulkanrt;

import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Duration;
import java.util.Set;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.Minecraft;
import net.minecraft.core.particles.ParticleTypes;
import top.ceroxe.mcvulkanrt.benchmark.*;
import top.ceroxe.mcvulkanrt.lighting.ClientDynamicLights;
import top.ceroxe.mcvulkanrt.renderer.TerrainRenderer;

/** Bounded mixed workload; retains all lighting features and records every real frame. */
final class LoadStressChecks {
    private static boolean running;
    private static int ticks,originX,originZ;
    private static long heapPeak;
    private static int particlesPeak,partsPeak;
    static { ClientTickEvents.END_CLIENT_TICK.register(LoadStressChecks::tick); }
    private LoadStressChecks() {}
    static void run(ClientGameTestContext context,TestSingleplayerContext world) {
        System.setProperty("mcvulkanrt.disabled","true");
        world.getServer().runOnServer(server->{
            var player=server.getPlayerList().getPlayers().getFirst();
            originX=player.blockPosition().getX();originZ=player.blockPosition().getZ();
        });
        int x=originX,z=originZ,y=220;
        world.getServer().runCommand("gamerule minecraft:spawn_mobs false");
        world.getServer().runCommand("gamerule minecraft:mob_drops false");
        world.getServer().runCommand("gamerule minecraft:entity_drops false");
        world.getServer().runCommand("time set midnight");
        world.getServer().runCommand("fill "+x+" "+(y-1)+" "+z+" "+(x+32)+" "+(y+10)+" "+(z+32)+" minecraft:white_concrete hollow");
        world.getServer().runCommand("fill "+(x+1)+" "+y+" "+z+" "+(x+31)+" "+(y+8)+" "+z+" minecraft:air");
        for(int row=0;row<8;row++) for(int column=0;column<8;column++) {
            int px=x+2+column*4,pz=z+2+row*4;
            world.getServer().runCommand("setblock "+px+" "+(y+7)+" "+pz+" minecraft:"+((row+column)%2==0?"glowstone":"sea_lantern"));
            world.getServer().runCommand("summon minecraft:iron_golem "+(px+.5)+" "+y+" "+(pz+.5)+" {Tags:[\"loadTest\"],NoAI:1b,Silent:1b,Invulnerable:1b}");
            if((row+column)%2==0) world.getServer().runCommand("summon minecraft:item "+(px+.5)+" "+(y+2)+" "+(pz+.5)+" {Tags:[\"loadTest\"],NoGravity:1b,PickupDelay:32767s,Item:{id:\"minecraft:soul_torch\",count:1}}");
        }
        world.getServer().runOnServer(server->{
            var player=server.getPlayerList().getPlayers().getFirst();
            player.teleportTo(server.overworld(),x+16.5,y+5,z-1.5,Set.of(),0,18,true);
        });
        // Fabric's all-loaded check requires a full square, including corners outside
        // the server's ChunkTrackingView. Use the same complete-view gate as the route.
        ComplexTerrainBenchmark.awaitStable(context,"mixed-load",3,2400);
        System.setProperty("mcvulkanrt.disabled","false");
        context.waitFor(client->RenderStatus.current().mode()==RenderStatus.Mode.ACTIVE && TerrainRenderer.featureParts()>0,1200);
        RealtimeWindow.waitFor(Duration.ofSeconds(5));
        checkPixels(context);
        for(boolean rt:Boolean.getBoolean("mcvulkanrt.rtOnly")?new boolean[]{true}:new boolean[]{false,true}) {
            System.setProperty("mcvulkanrt.disabled",Boolean.toString(!rt));
            context.waitFor(client->RenderStatus.current().mode()==(rt?RenderStatus.Mode.ACTIVE:RenderStatus.Mode.DISABLED),600);
            context.runOnClient(client->{ticks=0;heapPeak=0;particlesPeak=0;partsPeak=0;running=true;FrameProbe.start(rt,true);});
            try { RealtimeWindow.run(Duration.ofSeconds(95),()->!running); }
            finally { context.runOnClient(client->running=false); }
            var result=context.computeOnClient(client->FrameProbe.stop());
            String name="lighting-mixed-load-"+(rt?"rt":"native");
            MCVulkanRTClient.LOG.info("LOAD_RESULT: {}, {}, heapPeakMiB={}, featurePartsPeak={}, particleLightsPeak={}, nativeOpaqueInstances={}",
                    name,result.summary(),heapPeak/1048576,partsPeak,particlesPeak,
                    top.ceroxe.mcvulkanrt.bridge.NativeTraversalScope.encodedInstances());
            save(name,result);
            if(result.fallbackFrames()!=0 || result.unexpectedFrames()!=0) throw new AssertionError("Mixed load lost RT: "+result.summary());
        }
        context.takeScreenshot("lighting-mixed-load-final");
        MCVulkanRTClient.LOG.info("MIXED_LOAD_FINISHED: sources=64blocks+32items+liveParticles, solidEntities=64, ticksPerWindow=1200");
    }
    private static void tick(Minecraft client) {
        if(!running || client.level==null || client.player==null) return;
        double phase=ticks*.018;
        client.player.setPos(originX+16.5+Math.sin(phase)*8,225,originZ-1.5+Math.cos(phase)*.5);
        client.player.setYRot((float)(Math.sin(phase)*16));client.player.setXRot(18);
        for(int i=0;i<16;i++) client.level.addParticle(ParticleTypes.SOUL_FIRE_FLAME,
                originX+2+(i%8)*4.0,221+(i/8),originZ+5+(ticks%24),0,.005,0);
        heapPeak=Math.max(heapPeak,Runtime.getRuntime().totalMemory()-Runtime.getRuntime().freeMemory());
        particlesPeak=Math.max(particlesPeak,ClientDynamicLights.particleSources());
        partsPeak=Math.max(partsPeak,TerrainRenderer.featureParts());
        if(++ticks>=1200) running=false;
    }
    private static void checkPixels(ClientGameTestContext context) {
        long before=TerrainRenderer.deliveredFrames();
        System.setProperty("mcvulkanrt.referenceTraversal","true");
        context.waitFor(client->TerrainRenderer.deliveredFrames()>before+3,300);
        var reference=context.takeScreenshot("lighting-reference-traversal");
        System.clearProperty("mcvulkanrt.referenceTraversal");
        long again=TerrainRenderer.deliveredFrames();
        context.waitFor(client->TerrainRenderer.deliveredFrames()>again+3,300);
        context.takeScreenshot("lighting-native-opaque-traversal");
        MCVulkanRTClient.LOG.info("TRAVERSAL_VISUAL_PAIR: reference={}, noSamplingOrFeatureReduction=true",reference);
    }
    private static void save(String name,FrameProbe.Result result) {
        try {
            Path dir=Path.of("benchmark");Files.createDirectories(dir);
            Files.writeString(dir.resolve(name+".txt"),result.summary()+"\nheapPeakMiB="+heapPeak/1048576+"\n",StandardCharsets.UTF_8);
            var csv=new StringBuilder("frame,interval_ms\n");
            for(int i=0;i<result.intervalsNs().length;i++) csv.append(i).append(',').append(result.intervalsNs()[i]/1e6).append('\n');
            Files.writeString(dir.resolve(name+".csv"),csv,StandardCharsets.UTF_8);
        } catch(java.io.IOException failure) {throw new IllegalStateException(failure);}
    }
}
