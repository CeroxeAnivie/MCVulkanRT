package top.ceroxe.mcvulkanrt;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Duration;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.CameraType;
import net.minecraft.client.CloudStatus;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.client.InactivityFpsLimit;
import top.ceroxe.mcvulkanrt.benchmark.FrameProbe;
import top.ceroxe.mcvulkanrt.benchmark.RealtimeWindow;
import top.ceroxe.mcvulkanrt.bridge.TerrainBridge;

/** Render the same 1122 shoreline in both modes, in the same client. Readbacks are outside frame measurements. */
final class CinematicAtmosphereGameTest {
    static void run(ClientGameTestContext ctx) {
        try {
            ctx.runOnClient(c -> {
                c.options.pauseOnLostFocus=false; c.options.enableVsync().set(false);
                c.options.framerateLimit().set(Integer.getInteger("mcvulkanrt.captureFpsLimit",Options.UNLIMITED_FRAMERATE_CUTOFF));
                c.options.inactivityFpsLimit().set(InactivityFpsLimit.MINIMIZED);
                c.options.setCameraType(CameraType.FIRST_PERSON); c.options.cloudStatus().set(CloudStatus.FANCY);
                c.options.renderDistance().set(Integer.getInteger("mcvulkanrt.benchmarkRenderDistance",12));
                c.createWorldOpenFlows().openWorld("atmosphere-fixture", () -> { throw new AssertionError("1122 open cancelled"); });
            });
            ctx.waitFor(c -> c.player!=null && c.level!=null && c.gui.screen()==null,2400);
            if (Boolean.getBoolean("mcvulkanrt.captureWorldStages")) {
                WorldStageSweep.run(ctx);
                return;
            }
            command(ctx,"gamemode spectator @a","gamerule minecraft:advance_time false","weather clear","time set 11900","tp @a -633 84 236 90 -12");
            if(!ctx.computeOnClient(c -> c.gui.hud.isHidden())) ctx.getInput().pressKey(o -> o.keyToggleGui);
            ctx.waitFor(c -> { if(RenderStatus.current().mode()==RenderStatus.Mode.FALLBACK) throw new AssertionError(RenderStatus.current());
                return c.gui.hud.isHidden() && TerrainBridge.worldPresented(); },12000);
            ctx.waitTicks(180);
            if (RenderSettings.PHOTO_COLOR.value()!=RenderSettings.PRINT_COLOR || !RenderSettings.CINEMATIC_ATMOSPHERE.enabled())
                throw new AssertionError("Fresh fixture must start with the production defaults");
            checkPrint(ctx,"sunset");
            command(ctx,"time set 5500","tp @a -633 78 236 90 8"); ctx.waitTicks(32);
            checkPrint(ctx,"jungle");
            command(ctx,"tp @a -1042.915 -1.8 164.346 33.3 53.5"); ctx.waitTicks(65);
            checkPrint(ctx,"underground");
            command(ctx,"time set 11900","tp @a -633 84 236 90 -12"); ctx.waitTicks(80);
            set(ctx,true); ctx.takeScreenshot("sunset-on");
            set(ctx,false); ctx.takeScreenshot("sunset-off");
            // Alternate order to expose warm-up or background-load bias instead of hiding it in one average.
            for(boolean on:new boolean[]{false,true,true,false}) {
                set(ctx,on); MCVulkanRTClient.LOG.info("ATMOSPHERE_TIMING enabled={} {}",on,steadyWindow(ctx));
            }
            set(ctx,true);
            for(boolean print:new boolean[]{true,false,false,true}) {
                setting(ctx,RenderSettings.PHOTO_COLOR,print?null:Integer.valueOf(0));ctx.waitTicks(12);
                MCVulkanRTClient.LOG.info("PRINT_TIMING enabled={} {}",print,steadyWindow(ctx));
            }
            cameraChecks(ctx);
            CameraAndDistantLightGameTest.run(ctx);
            command(ctx,"time set midnight");ctx.waitTicks(15);ctx.takeScreenshot("shore-night");
            dryLightingChecks(ctx);
            WorldBounceGameTest.run(ctx);
            command(ctx,"time set 7500","weather rain");ctx.waitFor(c->c.level.getRainLevel(1)>.9f,1800);ctx.takeScreenshot("shore-rain");
            command(ctx,"weather clear","time set 11900","tp @a -633 58 236 90 -12");
            ctx.waitFor(c->c.player.isUnderWater(),240);ctx.waitTicks(15);ctx.takeScreenshot("submerged");
            if(ctx.computeOnClient(c->top.ceroxe.mcvulkanrt.bridge.TerrainDiffuseReceiver.dryDetailActive())) throw new AssertionError("Dry material pass was active underwater");
            MCVulkanRTClient.LOG.info("CINEMATIC_ATMOSPHERE_GAME_PASS");
        } finally { AcceptanceBenchmark.disconnectAcceptanceWorld(ctx); }
    }
    private static String steadyWindow(ClientGameTestContext ctx) {
        ctx.runOnClient(c -> {
            var limiter = c.getFramerateLimitTracker();
            if(limiter.getFramerateLimit()<Options.UNLIMITED_FRAMERATE_CUTOFF || c.options.enableVsync().get())
                throw new AssertionError("Throttled sample: " + limiter.getThrottleReason() + " limit=" + limiter.getFramerateLimit());
            FrameProbe.start(true);
        });
        try {
            long start=System.nanoTime(); RealtimeWindow.run(Duration.ofSeconds(30),()-> System.nanoTime()-start>=8_000_000_000L);
            var result=ctx.computeOnClient(c -> FrameProbe.stop());
            if(result.frames()<30 || result.unexpectedFrames()!=0) throw new AssertionError(result.summary());
            return result.summary();
        } finally { ctx.runOnClient(c -> FrameProbe.stopIfRunning()); }
    }
    private static void checkPrint(ClientGameTestContext ctx,String view) {
        ctx.waitFor(c -> TerrainBridge.worldPresented() && RenderStatus.current().mode()==RenderStatus.Mode.ACTIVE,1200);
        command(ctx,"tick freeze");
        ctx.waitFor(c -> !c.level.tickRateManager().runsNormally(),180);
        try {
            ctx.waitTicks(12);
            var graded=ctx.takeScreenshot("print-"+view);
            setting(ctx,RenderSettings.PHOTO_COLOR,0);ctx.waitTicks(12);
            var neutral=ctx.takeScreenshot("neutral-"+view);
            var a=javax.imageio.ImageIO.read(graded.toFile()); var b=javax.imageio.ImageIO.read(neutral.toFile());
            long total=0,pixels=0,clip=0,black=0;
            for(int y=3;y<a.getHeight();y+=7)for(int x=3;x<a.getWidth();x+=7){
                int p=a.getRGB(x,y),q=b.getRGB(x,y);
                int r=p>>16&255,g=p>>8&255,blue=p&255;
                total+=Math.abs(r-(q>>16&255))+Math.abs(g-(q>>8&255))+Math.abs(blue-(q&255)); pixels++;
                if(Math.min(r,Math.min(g,blue))>=253)clip++;
                if(Math.max(r,Math.max(g,blue))<=2 && Math.max(q>>16&255,Math.max(q>>8&255,q&255))>12)black++;
            }
            double diff=(double)total/(pixels*3);
            if(diff<2.5 || clip>pixels*.015 || black>pixels*.005)
                throw new AssertionError("Unexpected print response: "+view+" mean delta="+diff+" clipped white="+clip+" crushed="+black+" samples="+pixels);
            MCVulkanRTClient.LOG.info("DEFAULT_PRINT_PASS view={} meanRgbDelta={} clippedWhite={} newlyBlack={} samples={}",view,diff,clip,black,pixels);
        } catch(IOException e){throw new UncheckedIOException(e);} finally {
            setting(ctx,RenderSettings.PHOTO_COLOR,null);command(ctx,"tick unfreeze");
        }
    }
    private static void set(ClientGameTestContext ctx,boolean on) {
        setting(ctx,RenderSettings.CINEMATIC_ATMOSPHERE,on?1:0);
        ctx.waitTicks(12);
    }
    static void setting(ClientGameTestContext ctx,RenderSettings setting,Integer value) {
        ctx.runOnClient(c->{try{setting.save(value);}catch(IOException e){throw new UncheckedIOException(e);}});
    }
    private static void dryLightingChecks(ClientGameTestContext ctx) {
        // This is the isolated 1122 copy. Build an entirely dry foreground with known lamp and stone positions.
        command(ctx,"fill -623 104 223 -599 104 248 minecraft:stone_bricks","fill -618 105 223 -618 110 248 minecraft:polished_andesite");
        for(int z=224;z<=248;z+=4) command(ctx,"setblock -617 107 "+z+" minecraft:shroomlight","setblock -612 105 "+z+" minecraft:lantern");
        command(ctx,"tp @a -604 108 242 103 7");ctx.waitFor(c->top.ceroxe.mcvulkanrt.bridge.TerrainDiffuseReceiver.dryDetailActive(),360);
        ctx.waitTicks(35);ctx.takeScreenshot("lamp-row-night");
        command(ctx,"time set 1800","tp @a -614.5 106.3 238 143 32");ctx.waitTicks(24);ctx.takeScreenshot("stone-raking-light");
        // Disable only optical irradiance to exercise the terrain shader with a single attachment.
        setting(ctx,RenderSettings.OPTICAL_DIFFUSE,0);
        try {
            command(ctx,"time set midnight","fill -618 105 239 -618 109 246 minecraft:red_concrete",
                    "fill -621 104 239 -610 104 246 minecraft:light_gray_concrete",
                    "setblock -617 107 243 minecraft:shroomlight","tp @a -614.5 107 243 90 25");
            ctx.waitFor(c->top.ceroxe.mcvulkanrt.bridge.TerrainDiffuseReceiver.dryDetailActive(),360);
            ctx.waitTicks(25);
            var on=ctx.takeScreenshot("red-wall-fill-on");
            setting(ctx,RenderSettings.LOCAL_DIFFUSE_FILL,0);ctx.waitTicks(8);var off=ctx.takeScreenshot("red-wall-fill-off");
            double fill=redExcess(on)-redExcess(off);
            if(fill<.02) throw new AssertionError("Red wall did not contribute measurable color to the gray floor: "+fill);
            setting(ctx,RenderSettings.LOCAL_DIFFUSE_FILL,null);
            for(int i=0;i<6;i++) {
                command(ctx,"tp @a -614.5 107 "+(242.85+.06*i)+" 90 25");
                ctx.waitTicks(2);ctx.takeScreenshot("red-wall-motion-"+i);
            }
            MCVulkanRTClient.LOG.info("DRY_LIGHTING_PASS red channel excess on gray floor={}",fill);
        } finally { setting(ctx,RenderSettings.OPTICAL_DIFFUSE,null);setting(ctx,RenderSettings.LOCAL_DIFFUSE_FILL,null); }
        command(ctx,"tp @a -633 84 236 90 -12");
    }
    private static double redExcess(java.nio.file.Path path) {
        try {
            var im=javax.imageio.ImageIO.read(path.toFile());
            double excess=0;int count=0;
            // Floor strip below the wall base, verified against the screenshot from this fixed camera.
            for(int y=im.getHeight()*92/100;y<im.getHeight()*94/100;y+=2) {
                for(int x=im.getWidth()*36/100;x<im.getWidth()*64/100;x+=3) {
                    int rgb=im.getRGB(x,y);
                    excess+=(rgb>>16&255)-.5*((rgb>>8&255)+(rgb&255)); count++;
                }
            }
            return excess/count;
        } catch(IOException e) {throw new UncheckedIOException(e);}
    }
    private static void cameraChecks(ClientGameTestContext ctx) {
        try {
            setting(ctx,RenderSettings.PHOTO_EXPOSURE,4); setting(ctx,RenderSettings.PHOTO_SHUTTER,0);
            ctx.waitTicks(5); double[] dark=readImage(ctx.takeScreenshot("manual-fast"));
            setting(ctx,RenderSettings.PHOTO_SHUTTER,5);ctx.waitTicks(5);
            double[] bright=readImage(ctx.takeScreenshot("manual-slow"));
            if(bright[0]-dark[0]<25) throw new AssertionError("Manual bracket did not change actual scene luminance: "+dark[0]+" -> "+bright[0]);
            for(int mode=1;mode<=3;mode++) {
                setting(ctx,RenderSettings.PHOTO_EXPOSURE,mode);ctx.waitTicks(6);
                double[] image=readImage(ctx.takeScreenshot("auto-mode-"+mode));
                if(image[0]<5 || image[0]>245) throw new AssertionError("Invalid automatic exposure: "+image[0]);
            }
            setting(ctx,RenderSettings.PHOTO_EXPOSURE,0);setting(ctx,RenderSettings.PHOTO_SHUTTER,8);
            setting(ctx,RenderSettings.PHOTO_RECORDING,2);setting(ctx,RenderSettings.PHOTO_TRAILS,1);
            ctx.waitTicks(15);double[] silver=readImage(ctx.takeScreenshot("silver-shutter"));
            if(silver[1]>.6 || silver[0]<5 || silver[0]>245) throw new AssertionError("Shutter/film image not monochrome or not exposed: "+java.util.Arrays.toString(silver));
            setting(ctx,RenderSettings.PHOTO_RECORDING,3);setting(ctx,RenderSettings.PHOTO_COLOR,3);
            command(ctx,"tp @a -633 84 236 104 -12");ctx.waitTicks(1);ctx.takeScreenshot("pan-open");
            ctx.waitTicks(12);ctx.takeScreenshot("pan-settled");command(ctx,"tp @a -633 84 236 90 -12");
            setting(ctx,RenderSettings.PHOTO_TRAILS,null); setting(ctx,RenderSettings.PHOTO_COLOR,null); setting(ctx,RenderSettings.PHOTO_RECORDING,null);
            setting(ctx,RenderSettings.PHOTO_APERTURE,0);setting(ctx,RenderSettings.PHOTO_FOCUS,2);
            for(int lens=1;lens<=RenderSettings.PHOTO_LENS.max();lens++) {
                setting(ctx,RenderSettings.PHOTO_LENS,lens);ctx.waitTicks(5);ctx.takeScreenshot("lens-"+lens);
            }
            setting(ctx,RenderSettings.PHOTO_LENS,null);
            setting(ctx,RenderSettings.PHOTO_DETAIL,3);ctx.waitTicks(5);ctx.takeScreenshot("local-tone-edges");
            setting(ctx,RenderSettings.PHOTO_COLOR,7);ctx.waitTicks(5);
            var lutShot=ctx.takeScreenshot("resource-lut");
            try {
                var image=javax.imageio.ImageIO.read(lutShot.toFile());
                int rgb=image.getRGB(image.getWidth()/2,image.getHeight()/2);
                if(Math.abs((rgb>>16&255)-230)>2 || Math.abs((rgb>>8&255)-28)>2 || Math.abs((rgb&255)-153)>2)
                    throw new AssertionError("Fixture LUT was not applied to world: "+Integer.toHexString(rgb));
            } catch(IOException e){throw new UncheckedIOException(e);}
            MCVulkanRTClient.LOG.info("PHOTOGRAPHIC_SENSOR_PASS bracket={}..{}, silver chroma={}",dark[0],bright[0],silver[1]);
        } finally {
            for(var s:java.util.List.of(RenderSettings.PHOTO_EXPOSURE,RenderSettings.PHOTO_SHUTTER,RenderSettings.PHOTO_RECORDING,RenderSettings.PHOTO_COLOR,RenderSettings.PHOTO_TRAILS,RenderSettings.PHOTO_APERTURE,RenderSettings.PHOTO_FOCUS,RenderSettings.PHOTO_LENS,RenderSettings.PHOTO_DETAIL)) {
                setting(ctx,s,null);ctx.waitTicks(1);
            }
        }
    }
    private static double[] readImage(java.nio.file.Path path) {
        try {
            var im=javax.imageio.ImageIO.read(path.toFile()); double y=0,spread=0;int n=0;
            for(int j=1;j<im.getHeight();j+=8)for(int i=1;i<im.getWidth();i+=8){
                int c=im.getRGB(i,j),r=c>>16&255,g=c>>8&255,b=c&255;
                y+=(r*54+g*183+b*19)/256.;spread+=Math.max(r,Math.max(g,b))-Math.min(r,Math.min(g,b));n++;
            }
            return new double[]{y/n,spread/n};
        } catch(IOException e){throw new UncheckedIOException(e);}
    }
    static void command(ClientGameTestContext ctx,String... commands) {
        var server=ctx.computeOnClient(Minecraft::getSingleplayerServer);
        var done=server.submit(()->{ for(String command:commands) server.getCommands().performPrefixedCommand(server.createCommandSourceStack(),command); });
        ctx.waitFor(c->done.isDone(),240); done.join();
    }
}
