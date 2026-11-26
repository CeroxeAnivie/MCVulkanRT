package top.ceroxe.mcvulkanrt.benchmark;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.server.MinecraftServer;
import top.ceroxe.mcvulkanrt.MCVulkanRTClient;

/** One real-time window: avoid repeating Fabric test/render rendezvous between samples. */
public final class LiquidRegression {
    private static final double[][] POSES={{60.5,-47.73,10.5,0,65},{60.5,-49.73,10.5,0,65},{60.5,-51.50,10.5,0,65},{60.5,-51.50,17.7,0,3},{24.5,-47.73,10.5,0,65}};
    private static final int[] VARIANTS=Boolean.getBoolean("mcvulkanrt.liquidCandidateOnly")?new int[]{0}:new int[]{0,1,4};
    private static MinecraftServer server;
    private static volatile boolean running,done;
    private static int sample=-1,phase;
    private static long deadline;
    private LiquidRegression(){}
    public static void start(MinecraftServer current){server=current;sample=-1;phase=0;done=false;running=true;}
    public static boolean finished(){return done;}
    public static void beforeFrame(){
        if(!running)return;
        long now=System.nanoTime();
        if(phase==0){
            if(++sample>=POSES.length*VARIANTS.length){
                System.clearProperty("mcvulkanrt.disableLiquidSurface");System.clearProperty("mcvulkanrt.localLightsDisabled");
                running=false;server=null;done=true;return;
            }
            int view=sample/VARIANTS.length,variant=VARIANTS[sample%VARIANTS.length];var p=POSES[view];
            System.setProperty("mcvulkanrt.disableLiquidSurface",Boolean.toString(variant==1));
            System.setProperty("mcvulkanrt.localLightsDisabled",Boolean.toString(variant==4));
            if(sample%VARIANTS.length==0)server.execute(()->{var player=server.getPlayerList().getPlayers().getFirst();player.teleportTo(server.overworld(),p[0],p[1],p[2],Set.of(),(float)p[3],(float)p[4],true);player.setDeltaMovement(0,0,0);});
            deadline=now+1_200_000_000L;phase=1;
        }else if(now>=deadline){
            if(phase==1){
                var frame=top.ceroxe.mcvulkanrt.bridge.TerrainBridge.snapshot();long emit=0,triangles=0;
                if(frame!=null)for(var section:frame.sections()){var mesh=section.mesh();triangles+=mesh.indexCount()/3;for(int i=0;i<mesh.indexCount();i+=3)if(mesh.emissiveVertex(mesh.index(i)))emit++;}
                MCVulkanRTClient.LOG.info("LIQUID_MATERIAL_AUDIT: case={}, emissiveTriangles={}, triangles={}, blockSources={}, pendingChunks={}, player={}",sample,emit,triangles,top.ceroxe.mcvulkanrt.lighting.ClientBlockLights.index().sourceCount(),top.ceroxe.mcvulkanrt.lighting.ClientBlockLights.pendingChunks(),Minecraft.getInstance().player.position());
                LiquidPassTiming.reset();FrameProbe.start(true);deadline=now+2_200_000_000L;phase=2;}
            else{
                var result=FrameProbe.stop();String key=(sample/VARIANTS.length==4?"water-view-0":"lava-view-"+(sample/VARIANTS.length))+"-variant-"+VARIANTS[sample%VARIANTS.length];
                LiquidPassTiming.report(key);MCVulkanRTClient.LOG.info("LIQUID_REGRESSION: case={}, {}",key,result.summary());
                try{var out=Path.of(System.getProperty("mcvulkanrt.benchmarkOutput"));Files.createDirectories(out);Files.writeString(out.resolve(key+".txt"),result.summary()+"\n",StandardCharsets.UTF_8);}catch(Exception ex){throw new IllegalStateException(ex);}
                phase=0;
            }
        }
    }
}