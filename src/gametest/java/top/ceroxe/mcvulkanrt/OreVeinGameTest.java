package top.ceroxe.mcvulkanrt;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.UncheckedIOException;
import javax.imageio.ImageIO;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.CameraType;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import top.ceroxe.mcvulkanrt.bridge.TerrainBridge;
import top.ceroxe.mcvulkanrt.bridge.TerrainDiffuseReceiver;
import static top.ceroxe.mcvulkanrt.CinematicAtmosphereGameTest.command;
import static top.ceroxe.mcvulkanrt.CinematicAtmosphereGameTest.setting;

/** An unlit, face-on view in the isolated 1122 fixture. No synthetic light or camera grading. */
final class OreVeinGameTest {
    private static final BlockPos FACE = new BlockPos(-703,148,253);

    static void run(ClientGameTestContext ctx) {
        try {
            ctx.runOnClient(c -> {
                c.options.pauseOnLostFocus=false;
                c.options.setCameraType(CameraType.FIRST_PERSON);
                c.options.renderDistance().set(Integer.getInteger("mcvulkanrt.benchmarkRenderDistance",12));
                c.createWorldOpenFlows().openWorld("atmosphere-fixture", () -> {throw new AssertionError("1122 open cancelled");});
            });
            ctx.waitFor(c -> c.player!=null && c.level!=null && c.gui.screen()==null,2400);
            command(ctx,"gamemode spectator @a","gamerule minecraft:advance_time false");
            if(!ctx.computeOnClient(c -> c.gui.hud.isHidden())) ctx.getInput().pressKey(o -> o.keyToggleGui);
            checkInWorld(ctx,true);
            MCVulkanRTClient.LOG.info("ORE_VEIN_ROOM_PASS");
        } finally { AcceptanceBenchmark.disconnectAcceptanceWorld(ctx); }
    }

    static void checkInWorld(ClientGameTestContext ctx, boolean bothPaths) {
        command(ctx,"tp @a -702.5 146.88 249.5 0 0","time set midnight","weather clear");
        // Spectators may reach the target before the server has loaded both sides of the room.
        var server=ctx.computeOnClient(c -> c.getSingleplayerServer());
        var loaded=server.submit(() -> {
            var level=server.overworld();
            for(int x=-45;x<=-44;x++) for(int z=15;z<=16;z++) level.getChunk(x,z);
        });
        ctx.waitFor(c -> loaded.isDone(),1200);loaded.join();
        ctx.waitFor(c -> c.player.position().distanceToSqr(-702.5,146.88,249.5)<1.e-6,1200);
        command(ctx,"fill -706 145 242 -698 151 254 minecraft:stone hollow");
        // Outside the closed room: keeps the optical receiver resident without altering the view.
        if(bothPaths) command(ctx,"setblock -704 148 256 minecraft:glass");
        try {
            measure(ctx,Blocks.DEEPSLATE_DIAMOND_ORE,"deepslate_diamond_ore","ore-vein",bothPaths ? Boolean.TRUE : null);
            if(bothPaths) {
                setting(ctx,RenderSettings.OPTICAL_DIFFUSE,0);
                measure(ctx,Blocks.DIAMOND_ORE,"diamond_ore","diamond-direct",false);
            }
        } finally {
            setting(ctx,RenderSettings.ORE_GLOW,null);
            if(bothPaths) setting(ctx,RenderSettings.OPTICAL_DIFFUSE,null);
        }
    }

    private static void measure(ClientGameTestContext ctx, Block block, String sprite, String name, Boolean optical) {
        command(ctx,"setblock -703 148 253 minecraft:"+sprite);
        ctx.waitFor(c -> {
            if(RenderStatus.current().mode()==RenderStatus.Mode.FALLBACK) throw new AssertionError(RenderStatus.current());
            return TerrainBridge.worldPresented() && TerrainDiffuseReceiver.dryDetailActive() && c.level.getBlockState(FACE).is(block)
                    && c.level.getBrightness(LightLayer.SKY,FACE.north())==0 && c.level.getBrightness(LightLayer.BLOCK,FACE.north())==0
                    && (optical==null || TerrainBridge.writesDiffuseReceiver()==optical);
        },1200);
        // Let streamed sections finish their visibility fade before comparing individual code values.
        ctx.waitTicks(140);
        var texture=ctx.computeOnClient(c -> {
            var id=Identifier.withDefaultNamespace("textures/block/"+sprite+".png");
            try(var in=c.getResourceManager().getResourceOrThrow(id).open()){return ImageIO.read(in);}
            catch(IOException e){throw new UncheckedIOException(e);}
        });
        var camera=ctx.computeOnClient(c -> TerrainBridge.cameraFrame());
        double faceSize=camera.height*camera.projection()[5]/(2*(FACE.getZ()-camera.z()));
        command(ctx,"tick freeze");
        try {
            ctx.waitFor(c -> !c.level.tickRateManager().runsNormally(),160);
            setting(ctx,RenderSettings.ORE_GLOW,0); ctx.waitTicks(8);
            var off=ImageIO.read(ctx.takeScreenshot(name+"-off").toFile());
            setting(ctx,RenderSettings.ORE_GLOW,null); ctx.waitTicks(8);
            var on=ImageIO.read(ctx.takeScreenshot(name+"-on").toFile());
            setting(ctx,RenderSettings.ORE_GLOW,0); ctx.waitTicks(8);
            var control=ImageIO.read(ctx.takeScreenshot(name+"-off-again").toFile());
            verify(sprite,texture,faceSize,off,on,control);
        } catch(IOException e){throw new UncheckedIOException(e);} finally {command(ctx,"tick unfreeze");setting(ctx,RenderSettings.ORE_GLOW,null);}
    }

    private static void verify(String sprite, BufferedImage texture, double size, BufferedImage off, BufferedImage on, BufferedImage control) {
        int cx=on.getWidth()/2,cy=on.getHeight()/2;
        int core=0,cyan=0,rock=0,rockDelta=0,rockExcess=0,rockPeak=0,wall=0,wallDelta=0,wallExcess=0,drift=0,noisy=0,white=0;
        int red=0,green=0,blue=0,greenLift=0;
        // Sample texel interiors against the actual north-face colour sprite, independently of the GPU mask.
        for(int j=0;j<texture.getHeight();j++) for(int i=0;i<texture.getWidth();i++) {
            int x=(int)(cx+size*((i+.5)/texture.getWidth()-.5)), y=(int)(cy+size*((j+.5)/texture.getHeight()-.5));
            int tex=texture.getRGB(i,j), strength=Math.min(g(tex),b(tex))-r(tex);
            int a=off.getRGB(x,y),v=on.getRGB(x,y);
            if(strength>=64) {
                core++; red+=r(v); green+=g(v); blue+=b(v); greenLift+=g(v)-g(a);
                if(g(v)-r(v)>=18 && b(v)-r(v)>=12 && b(v)>=.74*g(v)) cyan++;
            } else if(Math.abs(g(tex)-r(tex))<10 && Math.abs(b(tex)-r(tex))<10) {
                rock++; rockDelta=Math.max(rockDelta,delta(a,v));rockPeak=Math.max(rockPeak,Math.max(r(v),Math.max(g(v),b(v))));
                rockExcess=Math.max(rockExcess,aboveControls(a,control.getRGB(x,y),v));
            }
        }
        int extent=(int)size;
        for(int j=-extent;j<=extent;j++) for(int i=-extent;i<=extent;i++) {
            int x=cx+i,y=cy+j,a=off.getRGB(x,y),v=on.getRGB(x,y);
            int repeat=control.getRGB(x,y), repeatDelta=delta(a,repeat);
            drift=Math.max(drift,repeatDelta);
            if(repeatDelta>4) noisy++;
            int radius=Math.max(Math.abs(i),Math.abs(j));
            if(radius<=size*.5 && Math.min(r(v),Math.min(g(v),b(v)))>=245) white++;
            if(radius>=size*.53) {
                wall++;wallDelta=Math.max(wallDelta,delta(a,v));
                wallExcess=Math.max(wallExcess,aboveControls(a,repeat,v));
            }
        }
        String stats="sprite="+sprite+" cyan="+cyan+"/"+core+" meanCoreRGB="+red/(double)Math.max(core,1)+","+green/(double)Math.max(core,1)+","+blue/(double)Math.max(core,1)
                +" meanGreenLift="+greenLift/(double)Math.max(core,1)+" whitePixels="+white+" rock="+rock+" rockMaxDelta="+rockDelta+" rockPeak="+rockPeak
                +" rockAboveControls="+rockExcess+" wallPixels="+wall+" wallMaxDelta="+wallDelta+" wallAboveControls="+wallExcess
                +" offRepeatMaxDelta="+drift+" offRepeatPixelsOver4="+noisy+" projectedFacePx="+size;
        int total=(2*extent+1)*(2*extent+1);
        // The switch must not lift any rock channel above BOTH off frames. Reject an unstable reference independently.
        if(size<texture.getWidth()*3 || core<8 || cyan<.95*core || greenLift<8*core || white!=0 || rock<32 || rockDelta>6 || rockExcess>3 || rockPeak>125
                || wall==0 || wallDelta>6 || wallExcess>3 || drift>9 || noisy>total*.01)
            throw new AssertionError("Diamond colour or dark-room control failed: "+stats);
        MCVulkanRTClient.LOG.info("ORE_VEIN_PASS {}",stats);
    }
    private static int r(int c){return c>>16&255;}
    private static int g(int c){return c>>8&255;}
    private static int b(int c){return c&255;}
    private static int delta(int a,int b){return Math.max(Math.abs(r(a)-r(b)),Math.max(Math.abs(g(a)-g(b)),Math.abs(b(a)-b(b))));}
    private static int aboveControls(int a,int b,int v){
        return Math.max(0,Math.max(r(v)-Math.max(r(a),r(b)),Math.max(g(v)-Math.max(g(a),g(b)),b(v)-Math.max(b(a),b(b)))));
    }
}
