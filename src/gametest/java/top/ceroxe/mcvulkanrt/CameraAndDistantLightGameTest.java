package top.ceroxe.mcvulkanrt;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import javax.imageio.ImageIO;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.core.particles.ColorParticleOption;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.level.block.Blocks;
import org.joml.Vector4f;
import top.ceroxe.mcvulkanrt.bridge.TerrainBridge;
import static top.ceroxe.mcvulkanrt.CinematicAtmosphereGameTest.command;
import static top.ceroxe.mcvulkanrt.CinematicAtmosphereGameTest.setting;

/** Pixel checks in the otherwise empty air above the isolated shoreline save. Screenshots are outside timing windows. */
final class CameraAndDistantLightGameTest {
    private static final String SOURCE = "@e[tag=photo_light_fixture]";
    private static final String WALL = "fill -666 138 288 -600 170 288 ";
    private static final String MASK = "fill -626 150 278 -622 157 278 ";
    private static final String FACE = "fill -628 151 286 -621 153 286 ";
    private static final double LEFT = -623.5, RIGHT = -643.5, LIGHT_Z = 284.5;
    // Signed displacement of the primary reflected image relative to the measured source on screen.
    private static final double[] REFLECTION = {0, -.74, -.91, -.46, -.88, -.55, -.72, -.60};

    static void run(ClientGameTestContext ctx) {
        try {
            command(ctx, "time set midnight", "tp @a -633.5 151 234.5 0 0", WALL + "minecraft:light_gray_concrete");
            ctx.waitFor(c -> c.player.position().distanceToSqr(-633.5,151,234.5)<.04 && c.player.getLookAngle().z>.99
                    && c.level.getBlockState(new net.minecraft.core.BlockPos(-633,153,288)).is(Blocks.CONCRETE.pick(DyeColor.LIGHT_GRAY)), 360);
            ctx.waitTicks(20);
            distantLight(ctx);
            lens(ctx);
        } finally {
            setting(ctx, RenderSettings.DYNAMIC_LIGHTS, null);
            setting(ctx, RenderSettings.PHOTO_LENS, null);
            command(ctx, "kill " + SOURCE, FACE + "air", MASK + "air", WALL + "air", "time set 11900", "tp @a -633 84 236 90 -12");
        }
    }

    private static void distantLight(ClientGameTestContext ctx) {
        setting(ctx, RenderSettings.PHOTO_LENS, 0);
        setting(ctx, RenderSettings.DYNAMIC_LIGHTS, 1);
        var left = project(ctx, LEFT, 155.3, 288);
        var right = project(ctx, RIGHT, 155.3, 288);
        var dark = read(shot(ctx, "far-wall-dark"));
        command(ctx, "summon item " + LEFT + " 152.5 " + LIGHT_Z + " {Tags:[\"photo_light_fixture\"],NoGravity:1b,PickupDelay:32767s,Item:{id:\"minecraft:lantern\",count:1}}");
        var a = read(shot(ctx, "far-lantern-left"));
        command(ctx, "tp " + SOURCE + " " + RIGHT + " 152.5 " + LIGHT_Z);
        var b = read(shot(ctx, "far-lantern-right"));
        command(ctx, "kill " + SOURCE);
        var gone = read(shot(ctx, "far-lantern-removed"));
        double leftRise = mean(a,left,0) - mean(dark,left,0), rightRise = mean(b,right,0) - mean(dark,right,0);
        if (leftRise < 2 || rightRise < 2 || mean(a,left,0)-mean(b,left,0) < leftRise*.55
                || mean(b,right,0)-mean(a,right,0) < rightRise*.55 || mean(b,right,0)-mean(gone,right,0) < rightRise*.55)
            throw new AssertionError("50-block lantern failed to follow its owner or retire: left="+leftRise+", right="+rightRise);

        // Freeze MC's particle age. Off/on now contain the exact same vanilla flash billboard; a sprite alone cannot pass.
        command(ctx,"tick freeze");
        try {
            ctx.waitFor(c -> !c.level.tickRateManager().runsNormally(), 160);
            ctx.runOnClient(c -> {
                if (c.particleEngine.createParticle(ColorParticleOption.create(ParticleTypes.FLASH,1f,.06f,.02f),
                        LEFT,152.5,LIGHT_Z,0,0,0) == null) throw new AssertionError("Missing native flash particle");
                c.particleEngine.tick(); // drain the normal admission queue; keep the flash at ignition
            });
            double red = flashDelta(ctx,left,"open");
            // The camera can still see the sampled wall above the baffle, but the ray from the burst cannot.
            command(ctx, FACE + "minecraft:stone");
            ctx.waitFor(c -> c.level.getBlockState(new net.minecraft.core.BlockPos(-624,153,286)).is(net.minecraft.world.level.block.Blocks.STONE), 160);
            ctx.waitTicks(12);
            double shadow = flashDelta(ctx,left,"baffled");
            if (red < 1.5 || shadow > red*.65) throw new AssertionError("50-block burst red excess: open="+red+", shadow="+shadow);
            MCVulkanRTClient.LOG.info("DISTANT_DYNAMIC_LIGHT_PASS distance=50 leftGain={} rightGain={} burstRed={} occludedRed={}",leftRise,rightRise,red,shadow);
        } finally { command(ctx,"tick unfreeze", FACE + "air"); }
    }

    private static double flashDelta(ClientGameTestContext ctx, Point receiver, String scene) {
        setting(ctx,RenderSettings.DYNAMIC_LIGHTS,0); var off=read(shot(ctx,"far-flash-"+scene+"-off"));
        setting(ctx,RenderSettings.DYNAMIC_LIGHTS,1); var on=read(shot(ctx,"far-flash-"+scene+"-on"));
        return mean(on,receiver,1)-mean(off,receiver,1);
    }

    private static void lens(ClientGameTestContext ctx) {
        command(ctx, WALL + "minecraft:black_concrete", MASK + "minecraft:black_concrete",
                "summon minecraft:text_display -623.5 152 284.5 {Tags:[\"photo_light_fixture\"],billboard:\"center\",text:{text:\"[]\"},background:-1,brightness:{block:15,sky:15},transformation:{translation:[0f,0f,0f],left_rotation:[0f,0f,0f,1f],scale:[8f,8f,8f],right_rotation:[0f,0f,0f,1f]}}");
        Path[] covered = new Path[REFLECTION.length];
        for(int lens=0;lens<covered.length;lens++) {
            setting(ctx,RenderSettings.PHOTO_LENS,lens); covered[lens]=shot(ctx,"ghost-covered-"+lens);
        }
        command(ctx,MASK+"air");
        for(int lens=0;lens<covered.length;lens++) {
            setting(ctx,RenderSettings.PHOTO_LENS,lens);
            var open=read(shot(ctx,"ghost-visible-"+lens)); var closed=read(covered[lens]);
            Point lamp=visibleSource(open,closed);
            double magnification=lens==0?REFLECTION[3]:REFLECTION[lens];
            Point ghost=new Point(.5+magnification*(lamp.x-.5),.5+magnification*(lamp.y-.5));
            double signal=localPeak(open,closed,ghost);
            double control=localPeak(open,closed,new Point(ghost.x,ghost.y+.09));
            if (lens==0 ? signal>4 : signal<control+4) throw new AssertionError("Lens "+lens+" reflected peak="+signal+", control="+control+", position="+ghost);
            MCVulkanRTClient.LOG.info("PHOTOGRAPHIC_GHOST lens={} source={} reflected={} peak={} control={}",lens,lamp,ghost,signal,control);
        }
        MCVulkanRTClient.LOG.info("PHOTOGRAPHIC_GHOST_PASS presets={}",covered.length-1);
    }

    private record Point(double x,double y) {}
    private static Point project(ClientGameTestContext ctx,double x,double y,double z) {
        return ctx.computeOnClient(c -> {
            var camera=c.gameRenderer.gameRenderState().levelRenderState.cameraRenderState;
            var p=new Vector4f((float)(x-camera.pos.x),(float)(y-camera.pos.y),(float)(z-camera.pos.z),1);
            camera.viewRotationMatrix.transform(p); camera.projectionMatrix.transform(p);
            if(p.w<=0) throw new AssertionError("Receiver behind camera");
            return new Point(.5+.5*p.x/p.w,.5-.5*p.y/p.w);
        });
    }
    private static Point visibleSource(BufferedImage on,BufferedImage off) {
        int w=on.getWidth(),h=on.getHeight(); double sx=0,sy=0; int count=0;
        for(int y=h/3;y<2*h/3;y++) for(int x=w/6;x<w/2;x++) {
            if(luma(on.getRGB(x,y))-luma(off.getRGB(x,y))<75) continue;
            sx+=x+.5;sy+=y+.5;count++;
        }
        if(count<5) throw new AssertionError("Full-bright target did not become visible: pixels="+count);
        return new Point(sx/(count*w),sy/(count*h));
    }
    private static double localPeak(BufferedImage on,BufferedImage off,Point center) {
        int w=on.getWidth(),h=on.getHeight(),cx=(int)(center.x*w),cy=(int)(center.y*h),r=Math.max(3,h/42);
        double brightest=0;
        for(int y=cy-r;y<=cy+r;y+=2) for(int x=cx-r;x<=cx+r;x+=2) {
            double sum=0;
            for(int j=-1;j<=1;j++) for(int i=-1;i<=1;i++) sum+=luma(on.getRGB(x+i,y+j))-luma(off.getRGB(x+i,y+j));
            brightest=Math.max(brightest,sum/9);
        }
        return brightest;
    }
    private static double mean(BufferedImage im,Point center,int channel) {
        int h=im.getHeight(),cx=(int)(center.x*im.getWidth()),cy=(int)(center.y*h),r=Math.max(2,h/200);
        double sum=0;int n=0;
        for(int y=cy-r;y<=cy+r;y++) for(int x=cx-r;x<=cx+r;x++) {
            int rgb=im.getRGB(x,y);
            sum+=channel==0?luma(rgb):((rgb>>16)&255)-.5*((rgb>>8&255)+(rgb&255)); n++;
        }
        return sum/n;
    }
    private static double luma(int rgb) { return (.2126*(rgb>>16&255)+.7152*(rgb>>8&255)+.0722*(rgb&255)); }
    private static Path shot(ClientGameTestContext ctx,String name) {
        ctx.waitTicks(12);
        if (!ctx.computeOnClient(c -> TerrainBridge.worldPresented() && RenderStatus.current().mode()==RenderStatus.Mode.ACTIVE))
            throw new AssertionError("No active RT presentation at "+name);
        return ctx.takeScreenshot(name);
    }
    private static BufferedImage read(Path path) {
        try { return ImageIO.read(path.toFile()); } catch(IOException e) { throw new UncheckedIOException(e); }
    }
}
