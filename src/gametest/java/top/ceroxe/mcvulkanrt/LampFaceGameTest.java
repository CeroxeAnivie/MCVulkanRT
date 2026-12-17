package top.ceroxe.mcvulkanrt;

import java.util.Locale;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.CameraType;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Blocks;
import org.joml.Vector4f;
import top.ceroxe.mcvulkanrt.bridge.TerrainBridge;
import top.ceroxe.mcvulkanrt.renderer.TerrainRenderer;
import static top.ceroxe.mcvulkanrt.CinematicAtmosphereGameTest.command;
import static top.ceroxe.mcvulkanrt.CinematicAtmosphereGameTest.setting;

/** The two existing lamps in the isolated 1122 copy. Coordinates are player feet, not eye positions. */
public final class LampFaceGameTest {
    private static final BlockPos SEA = new BlockPos(-1044,-5,166), PUMPKIN = new BlockPos(-1046,-5,166);
    private record Pose(double x,double y,double z,float yaw,float pitch) {}
    private static final Pose UP = new Pose(-1042.915,-1.8,164.346,33.3f,53.5f);
    private static final Pose DOWN = new Pose(-1044.5,-8.30,166.04,0,-74);
    private static final int STILL = 6, MOVING = 8;
    private static Sweep sweep;

    private static final class Sweep {
        final Pose pose;
        final String face;
        final AtomicInteger saved = new AtomicInteger();
        int frame;
        long lastSequence;
        Sweep(Pose pose,String face) { this.pose=pose; this.face=face; }
        double x() { return pose.x+Math.max(0,frame-STILL+1)*.015625; }
    }

    static void run(ClientGameTestContext ctx) {
        try {
            ctx.runOnClient(c -> {
                c.options.setCameraType(CameraType.FIRST_PERSON); c.options.bobView().set(false);
                c.options.fov().set(70); c.options.fovEffectScale().set(0.0);
                c.options.pauseOnLostFocus=false;
                c.options.renderDistance().set(Integer.getInteger("mcvulkanrt.benchmarkRenderDistance", 12));
                c.createWorldOpenFlows().openWorld("lamp-face-1122", () -> {throw new AssertionError("1122 open cancelled");});
            });
            ctx.waitFor(c -> c.player!=null && c.level!=null && c.gui.screen()==null,2400);
            command(ctx,"gamemode spectator @a","gamerule minecraft:advance_time false");
            if(!ctx.computeOnClient(c -> c.gui.hud.isHidden())) ctx.getInput().pressKey(o -> o.keyToggleGui);
            for (var pose : new Pose[]{UP,DOWN}) {
                String face = pose==UP ? "up" : "down";
                position(ctx,pose);
                ctx.waitFor(c -> c.level.getBlockState(SEA).is(Blocks.SEA_LANTERN)
                        && c.level.getBlockState(PUMPKIN).is(Blocks.JACK_O_LANTERN),1200);
                ready(ctx);
                var track = new Sweep(pose,face);
                ctx.runOnClient(c -> sweep=track);
                ctx.waitFor(c -> track.saved.get()==STILL+MOVING,1200);
                ctx.runOnClient(c -> sweep=null);
                position(ctx,pose);
                for (String mode : new String[]{"no-local","no-fill","no-atmosphere","native"}) {
                    var option = switch (mode) {
                        case "no-local" -> RenderSettings.LOCAL_LIGHTS;
                        case "no-fill" -> RenderSettings.LOCAL_DIFFUSE_FILL;
                        case "no-atmosphere" -> RenderSettings.CINEMATIC_ATMOSPHERE;
                        case "native" -> RenderSettings.RT;
                        default -> throw new AssertionError(mode);
                    };
                    setting(ctx,option,0);
                    if(option==RenderSettings.RT)ctx.waitFor(c -> RenderStatus.current().mode()==RenderStatus.Mode.DISABLED,360);
                    else ready(ctx);
                    ctx.waitTicks(3);
                    String name="lamp-face-"+face+"-"+mode+"-0";
                    ctx.takeScreenshot(name);
                    ctx.runOnClient(c -> logCorners(c,face,name));
                    setting(ctx,option,null);
                }
            }
        } finally { ctx.runOnClient(c -> sweep=null); AcceptanceBenchmark.disconnectAcceptanceWorld(ctx); }
    }
    private static void position(ClientGameTestContext ctx,Pose p) {
        command(ctx,String.format(Locale.ROOT,"tp @a %.5f %.5f %.5f %.2f %.2f",p.x,p.y,p.z,p.yaw,p.pitch));
        ctx.waitFor(c -> c.player.position().distanceToSqr(p.x,p.y,p.z)<1.e-6
                && Math.abs(c.player.getXRot()-p.pitch)<.01,360);
        ctx.waitTicks(4);
    }
    private static void ready(ClientGameTestContext ctx) {
        long start=TerrainRenderer.tracedFrames();
        ctx.waitFor(c -> TerrainBridge.worldPresented() && RenderStatus.current().mode()==RenderStatus.Mode.ACTIVE
                && TerrainRenderer.tracedFrames()>=start+16,2400);
    }
    public static void beforeFrame() {
        if(sweep==null || sweep.frame>=STILL+MOVING) return;
        var p=Minecraft.getInstance().player;
        p.setPos(sweep.x(),sweep.pose.y,sweep.pose.z);
        p.setOldPosAndRot();
    }

    public static void captureWorld() {
        var s=sweep;
        if(s==null || s.frame>=STILL+MOVING) return;
        var c=Minecraft.getInstance();
        var view=TerrainBridge.cameraFrame();
        if(view==null || !TerrainBridge.worldPresented() || (s.frame>0 && view.sequence!=s.lastSequence+1)
                || Math.abs(c.gameRenderer.mainCamera().position().x-s.x())>.001)
            throw new AssertionError("Lamp sweep lost RT frame or camera at "+s.frame);
        s.lastSequence=view.sequence;
        String name="lamp-face-"+s.face+"-"+(s.frame<STILL?"active-"+s.frame:"move-"+(s.frame-STILL+1));
        Path path=c.gameDirectory.toPath().resolve("screenshots").resolve(name+".png");
        try { java.nio.file.Files.createDirectories(path.getParent()); } catch(IOException e) { throw new UncheckedIOException(e); }
        Screenshot.takeScreenshot(c.gameRenderer.mainRenderTarget(), image -> {
            try(image) { image.writeToFile(path); s.saved.incrementAndGet(); }
            catch(IOException e) { throw new UncheckedIOException(e); }
        });
        logCorners(c,s.face,name);
        s.frame++;
    }

    private static void logCorners(Minecraft c,String face,String name) {
        var camera=c.gameRenderer.gameRenderState().levelRenderState.cameraRenderState;
        for(var pos:new BlockPos[]{SEA,PUMPKIN}) {
            StringBuilder corners=new StringBuilder();
            for(int z=0;z<2;z++)for(int x=0;x<2;x++) {
                var v=new Vector4f((float)(pos.getX()+x-camera.pos.x),
                        (float)(pos.getY()+(face.equals("up")?1:0)-camera.pos.y),(float)(pos.getZ()+z-camera.pos.z),1);
                camera.viewRotationMatrix.transform(v);camera.projectionMatrix.transform(v);
                if(v.w<=0)throw new AssertionError("Lamp behind camera");
                corners.append(String.format(Locale.ROOT," %.6f,%.6f",.5+.5*v.x/v.w,.5-.5*v.y/v.w));
            }
            MCVulkanRTClient.LOG.info("LAMP_FACE_ROI shot={} block={} corners={}",name,pos==SEA?"sea":"pumpkin",corners);
        }
    }
}
