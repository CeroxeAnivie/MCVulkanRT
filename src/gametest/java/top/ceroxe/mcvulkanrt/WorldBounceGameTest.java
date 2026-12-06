package top.ceroxe.mcvulkanrt;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import javax.imageio.ImageIO;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.Minecraft;

/** Same floor and camera throughout. The colored wall is behind the eye and outside the frustum. */
final class WorldBounceGameTest {
    static void run(ClientGameTestContext ctx) {
        try {
            command(ctx,"time set noon","weather clear","fill -619 104 222 -598 104 251 minecraft:light_gray_concrete",
                    "fill -617 105 230 -599 113 250 air","tp @a -616.7 105.25 243 -90 47");
            double red=contrast(ctx,"red"),blue=contrast(ctx,"blue");
            if(red<.12 || blue>-.12)throw new AssertionError("Offscreen wall failed to color the floor: red="+red+" blue="+blue);
            MCVulkanRTClient.LOG.info("OFFSCREEN_DIFFUSE_PASS red={} blue={} (floor R-B change with bounce enabled)",red,blue);
            decorativeLight(ctx);
            rainFilm(ctx);
            OreVeinGameTest.checkInWorld(ctx, false);
        } finally {
            set(ctx,RenderSettings.LOCAL_DIFFUSE_FILL,null);
            set(ctx,RenderSettings.RAIN_SURFACE_FILM,null);
            set(ctx,RenderSettings.CINEMATIC_ATMOSPHERE,null);
            command(ctx,"weather clear");
            command(ctx,"tp @a -633 84 236 90 -12");
        }
    }
    private static void decorativeLight(ClientGameTestContext ctx){
        var index=top.ceroxe.mcvulkanrt.lighting.ClientBlockLights.index();
        command(ctx,"setblock -607 105 245 minecraft:amethyst_block");
        ctx.waitFor(c->index.level(-607,105,245)>0,240);
        set(ctx,RenderSettings.CINEMATIC_ATMOSPHERE,0);
        ctx.waitFor(c->index.level(-607,105,245)==0,360);
        set(ctx,RenderSettings.CINEMATIC_ATMOSPHERE,null);
        ctx.waitFor(c->index.level(-607,105,245)>0,360);
        command(ctx,"setblock -607 105 245 air");
        ctx.waitFor(c->index.level(-607,105,245)==0,240);
        MCVulkanRTClient.LOG.info("DECORATIVE_LIGHT_PASS placed=true totalSwitch=true removed=true");
    }
    private static void rainFilm(ClientGameTestContext ctx){
        // The close bounce camera sees just one dry patch. Frame several metres of the same floor.
        command(ctx,"time set 7500","weather rain","tp @a -616.7 114 239.5 -90 50");
        ctx.waitFor(c->c.level.getRainLevel(1)>.95f,1200);
        command(ctx,"tick freeze");
        try {
            // Keep the exact same vanilla rain streaks on both sides of the test.
            ctx.waitFor(c->!c.level.tickRateManager().runsNormally(),160);
            set(ctx,RenderSettings.RAIN_SURFACE_FILM,0);ctx.waitTicks(10);
            var off=ctx.takeScreenshot("rain-film-off");
            set(ctx,RenderSettings.RAIN_SURFACE_FILM,null);ctx.waitTicks(10);
            ctx.runOnClient(c->{
                var camera=c.gameRenderer.gameRenderState().levelRenderState.cameraRenderState;
                var block=camera.blockPos;
                var floor=new net.minecraft.core.BlockPos(-607,105,239);
                MCVulkanRTClient.LOG.info("RAIN_FILM_FRAME eye={} rain={} precipitation={} floorSky={} film={} detail={} rt={}",
                        camera.pos,c.level.getRainLevel(1),c.level.getPrecipitationAt(block),
                        c.level.getBrightness(net.minecraft.world.level.LightLayer.SKY,floor),RenderSettings.RAIN_SURFACE_FILM.enabled(),
                        top.ceroxe.mcvulkanrt.bridge.TerrainDiffuseReceiver.dryDetailActive(),top.ceroxe.mcvulkanrt.bridge.TerrainBridge.worldPresented());
            });
            var on=ctx.takeScreenshot("rain-film-on");
            double affected=differingFloorPixels(on,off);
            if(affected<.02 || affected>.55)throw new AssertionError("Expected local rain patches on the floor, fraction="+affected);
            set(ctx,RenderSettings.RAIN_SURFACE_FILM,0);ctx.waitTicks(10);
            double drift=differingFloorPixels(ctx.takeScreenshot("rain-film-off-again"),off);
            if(drift>.005)throw new AssertionError("Frozen floor changed with the same setting: "+drift);
            MCVulkanRTClient.LOG.info("RAIN_SURFACE_FILM_PASS changedFloorPixelFraction={} controlDrift={}",affected,drift);
        } finally {command(ctx,"tick unfreeze");}
    }
    private static double differingFloorPixels(Path first,Path second){
        try {
            var a=ImageIO.read(first.toFile());var b=ImageIO.read(second.toFile());
            long changed=0,total=0;
            for(int y=a.getHeight()/2;y<a.getHeight()*9/10;y+=2)for(int x=a.getWidth()/5;x<a.getWidth()*4/5;x+=2){
                int delta=(a.getRGB(x,y)>>8&255)-(b.getRGB(x,y)>>8&255);
                if(Math.abs(delta)>=4)changed++;
                total++;
            }
            return (double)changed/total;
        }catch(IOException e){throw new UncheckedIOException(e);}
    }
    private static double contrast(ClientGameTestContext ctx,String color){
        command(ctx,"fill -618 105 230 -618 112 251 minecraft:"+color+"_concrete");
        set(ctx,RenderSettings.LOCAL_DIFFUSE_FILL,null);ctx.waitTicks(45);
        double on=chroma(ctx.takeScreenshot("offscreen-"+color+"-on"));
        set(ctx,RenderSettings.LOCAL_DIFFUSE_FILL,0);ctx.waitTicks(12);
        return on-chroma(ctx.takeScreenshot("offscreen-"+color+"-off"));
    }
    private static void set(ClientGameTestContext ctx,RenderSettings setting,Integer value){
        ctx.runOnClient(c->{try{setting.save(value);}catch(IOException e){throw new UncheckedIOException(e);}});
    }
    private static void command(ClientGameTestContext ctx,String... commands){
        var server=ctx.computeOnClient(Minecraft::getSingleplayerServer);
        var done=server.submit(()->{for(String cmd:commands)server.getCommands().performPrefixedCommand(server.createCommandSourceStack(),cmd);});
        ctx.waitFor(c->done.isDone(),240);done.join();
    }
    private static double chroma(Path screenshot){
        try {
            var im=ImageIO.read(screenshot.toFile());long sum=0,n=0;
            for(int y=im.getHeight()/2;y<4*im.getHeight()/5;y+=2)for(int x=3*im.getWidth()/8;x<5*im.getWidth()/8;x+=2){
                int rgb=im.getRGB(x,y);sum+=(rgb>>16&255)-(rgb&255);n++;
            }
            return (double)sum/n;
        }catch(IOException e){throw new UncheckedIOException(e);}
    }
}
