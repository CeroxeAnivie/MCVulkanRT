package top.ceroxe.mcvulkanrt;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.world.phys.Vec3;
import top.ceroxe.mcvulkanrt.benchmark.FrameProbe;
import top.ceroxe.mcvulkanrt.benchmark.RealtimeWindow;
import top.ceroxe.mcvulkanrt.bridge.TerrainBridge;
import top.ceroxe.mcvulkanrt.bridge.WorldFrameCapture;

/** Same receivers, fixed sun and camera rotation; screenshot readback never runs inside a timing window. */
final class CorridorCrossing {
    private static Vec3 eye;
    private static boolean moving;
    private static int step;
    private static Vec3 approachDirection;
    private static double approachLength, approachSeconds;
    private static long approachStart;
    static boolean active(){return eye!=null;}
    static Vec3 camera(){
        if(approachDirection!=null){
            double t=Math.clamp((System.nanoTime()-approachStart)*1e-9/approachSeconds,0,1);
            return eye.add(approachDirection.scale((1-t)*approachLength));
        }
        if(!moving)return eye;
        int i=step++%128;
        return eye.add(((i<64?i:127-i)-31.5)*.0125,0,0);
    }
    static void run(ClientGameTestContext ctx,String pose){
        CinematicAtmosphereGameTest.command(ctx,"gamemode spectator @a","gamerule minecraft:advance_time false","weather clear","time set "+Integer.getInteger("mcvulkanrt.captureTime",18000),"tp @a "+pose);
        if(!ctx.computeOnClient(c->c.gui.hud.isHidden()))ctx.getInput().pressKey(o->o.keyToggleGui);
        ctx.waitFor(c->{if(RenderStatus.current().mode()==RenderStatus.Mode.FALLBACK)throw new AssertionError(RenderStatus.current());return TerrainBridge.worldPresented() && c.gui.hud.isHidden();},12000);
        var base=ctx.computeOnClient(c->c.gameRenderer.mainCamera().position());
        try {
            double distance=Double.parseDouble(System.getProperty("mcvulkanrt.approachBlocks","0"));
            if(distance>0){
                double yaw=Math.toRadians(Double.parseDouble(pose.trim().split("\\s+")[3]));
                int seconds=Integer.getInteger("mcvulkanrt.corridorSeconds",12);
                var reverse=new Vec3(Math.sin(yaw),0,-Math.cos(yaw));
                ctx.runOnClient(c->eye=base.add(reverse.scale(distance)));
                ctx.waitTicks(180);
                // A streaming far section is not comparable to a resident near
                // section. Wait for both the native scene and the client chunks
                // to settle; use elapsed time, not FPS-dependent poll counts.
                int[] resident={-1,-1};long[] unchangedSince={0};
                ctx.waitFor(c->{int sections=RenderStatus.current().sections(),chunks=c.level.getChunkSource().getLoadedChunksCount();
                    long now=System.nanoTime();if(resident[0]!=sections||resident[1]!=chunks){resident[0]=sections;resident[1]=chunks;unchangedSince[0]=now;}
                    return sections>0&&RenderStatus.current().mode()==RenderStatus.Mode.ACTIVE&&now-unchangedSince[0]>=2_500_000_000L;},1200);
                if(Boolean.getBoolean("mcvulkanrt.approachPlateaus")){
                    // Repeat the far window last so load-in or thermal drift cannot masquerade as distance cost.
                    for(double offset:new double[]{distance,0,distance}){
                        ctx.runOnClient(c->{eye=base.add(reverse.scale(offset));step=0;moving=true;});
                        RealtimeWindow.waitFor(Duration.ofSeconds(2));
                        long begin=ctx.computeOnClient(c->{FrameProbe.start(true,true);return System.nanoTime();});
                        RealtimeWindow.waitFor(Duration.ofSeconds(seconds));
                        var result=ctx.computeOnClient(c->FrameProbe.stop());
                        MCVulkanRTClient.LOG.info("APPROACH_PLATEAU distance={} beginNs={} endNs={} {}",offset,begin,System.nanoTime(),result.summary());
                        if(result.unexpectedFrames()!=0||result.activeFrames()!=result.frames())throw new AssertionError(result.summary());
                    }
                    return;
                }
                ctx.runOnClient(c->{eye=base;approachDirection=reverse;approachLength=distance;approachSeconds=seconds;approachStart=System.nanoTime();FrameProbe.start(true,true);});
                for(int section=0;section<3;section++){
                    RealtimeWindow.waitFor(Duration.ofMillis(seconds*1000L/3));
                    final boolean next=section<2;
                    var result=ctx.computeOnClient(c->{var sample=FrameProbe.stop();if(next)FrameProbe.start(true,true);return sample;});
                    MCVulkanRTClient.LOG.info("APPROACH section={} from={} to={} {}",section,distance*(3-section)/3,distance*(2-section)/3,result.summary());
                    if(result.unexpectedFrames()!=0||result.activeFrames()!=result.frames())throw new AssertionError(result.summary());
                }
                return;
            }
            for(String point:System.getProperty("mcvulkanrt.corridorX","160,176").split(",")){
                double x=Double.parseDouble(point);
                CinematicAtmosphereGameTest.command(ctx,"tp @a "+x+" "+pose.substring(pose.indexOf(' ')+1));
                ctx.runOnClient(c->eye=new Vec3(x-.025,base.y,base.z));
                ctx.waitTicks(200);
                if(Boolean.getBoolean("mcvulkanrt.corridorPictures")){
                    double[] offsets={-.075,-.025,.025,-.025,1.1,-1.1,-.025};
                    for(int i=0;i<offsets.length;i++){
                        double dx=offsets[i];
                        Path out=Path.of("world-stages",point+"-"+i).toAbsolutePath();
                        ctx.runOnClient(c->{eye=new Vec3(x+dx,base.y,base.z);WorldFrameCapture.request(out);});
                        ctx.waitFor(c->Files.exists(out.resolve("13-world-final.png")),300);
                        ctx.waitTicks(i>=4?200:40);
                        if(i==2){Path settled=out.resolveSibling(point+"-settled");ctx.runOnClient(c->WorldFrameCapture.request(settled));ctx.waitFor(c->Files.exists(settled.resolve("13-world-final.png")),300);}
                    }
                }else{
                    ctx.runOnClient(c->{eye=new Vec3(x,base.y,base.z);step=0;moving=true;});
                    RealtimeWindow.waitFor(Duration.ofSeconds(3));
                    ctx.runOnClient(c->FrameProbe.start(true,true));
                    RealtimeWindow.waitFor(Duration.ofSeconds(Integer.getInteger("mcvulkanrt.corridorSeconds",12)));
                    var result=ctx.computeOnClient(c->{moving=false;return FrameProbe.stop();});
                    MCVulkanRTClient.LOG.info("CORRIDOR x={} {}",x,result.summary());
                    if(result.unexpectedFrames()!=0||result.activeFrames()!=result.frames())throw new AssertionError(result.summary());
                }
            }
        }finally{ctx.runOnClient(c->{eye=null;moving=false;approachDirection=null;});}
    }
    private CorridorCrossing(){}
}
