package top.ceroxe.mcvulkanrt;

import java.nio.file.Files;
import java.nio.file.Path;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.world.phys.Vec3;
import top.ceroxe.mcvulkanrt.bridge.TerrainBridge;
import top.ceroxe.mcvulkanrt.bridge.WorldFrameCapture;

/** Advance the camera once per base frame, not once per server teleport or screenshot. */
public final class WorldStageSweep {
    private static WorldStageSweep active;
    private final Path output;
    private final Vec3 eye, lateral;
    private final int frames;
    private int next;

    private final float yaw, yawStep;
    private WorldStageSweep(Vec3 eye,float yaw,int frames,Path output,float yawStep,double forward){
        this.eye=eye; this.frames=frames;this.output=output;this.yaw=yaw;this.yawStep=yawStep;
        double radians=Math.toRadians(yaw);
        if(!Double.isFinite(forward))throw new IllegalArgumentException("Invalid captureForwardStep");
        lateral=yawStep!=0 ? Vec3.ZERO : forward==0 ? new Vec3(-Math.cos(radians)*.075,0,-Math.sin(radians)*.075)
                : new Vec3(-Math.sin(radians)*forward,0,Math.cos(radians)*forward);
    }
    private Path frame(int i){return frames==1?output:output.resolve("frame-"+i);}
    public static float yaw(float original){return active==null||active.yawStep==0?original:active.yaw+(active.next-1)*active.yawStep;}
    public static Vec3 nextPosition(){
        var s=active;
        if (CorridorCrossing.active()) return CorridorCrossing.camera();
        if(s==null || s.next>=s.frames)return null;
        int i=s.next++;
        WorldFrameCapture.request(s.frame(i));
        return s.eye.add(s.lateral.scale(i));
    }
    static void run(ClientGameTestContext ctx){
        String pose=System.getProperty("mcvulkanrt.capturePose");
        if(pose==null)throw new IllegalArgumentException("Missing capturePose: x y z yaw pitch");
        if (Boolean.getBoolean("mcvulkanrt.corridorProbe")) { CorridorCrossing.run(ctx,pose); return; }
        int frames=Integer.getInteger("mcvulkanrt.captureFrames",1);
        if(frames<1 || frames>120)throw new IllegalArgumentException("captureFrames must be 1..120");
        Path root=Path.of("world-stages").toAbsolutePath();
        double forward=Double.parseDouble(System.getProperty("mcvulkanrt.captureForwardStep","0"));
        String route=System.getProperty("mcvulkanrt.captureRoute");
        if(route!=null){
            if(Boolean.getBoolean("mcvulkanrt.receiverFixture"))ReceiverAppearanceFixture.build(ctx);
            int index=0;
            for(String stop:route.split(";")){
                String[] parts=stop.split("\\|",-1);
                if(parts.length<5 || parts.length>7 || !parts[2].matches("clear|rain|rain-no-film"))throw new IllegalArgumentException("Expected pose|time|weather|frames|yawStep[|casters, casters-lamp or bare[|forwardStep]]");
                if(parts.length>=6){
                    if(!parts[5].matches("casters|casters-lamp|bare"))throw new IllegalArgumentException("Unknown caster fixture: "+parts[5]);
                    ReceiverAppearanceFixture.casters(ctx,!parts[5].equals("bare"),parts[5].equals("casters-lamp"));
                }
                int count=Integer.parseInt(parts[3]);float step=Float.parseFloat(parts[4]);
                if(count<1||count>120||!Float.isFinite(step))throw new IllegalArgumentException("Invalid route frame count or yaw step");
                boolean wet=parts[2].startsWith("rain");boolean disable=parts[2].equals("rain-no-film");
                ctx.runOnClient(c->{try{RenderSettings.RAIN_SURFACE_FILM.save(disable?0:null);}catch(java.io.IOException e){throw new java.io.UncheckedIOException(e);}});
                CinematicAtmosphereGameTest.command(ctx,"weather "+(wet?"rain":"clear"),"time set "+Integer.parseInt(parts[1]));
                ctx.waitFor(c->wet?c.level.getRainLevel(1)>.98f:c.level.getRainLevel(1)<.02f,600);
                capture(ctx,parts[0],count,root.resolve("stop-"+index++),step,parts.length==7?Double.parseDouble(parts[6]):forward);
            }
        }else capture(ctx,pose,frames,root,0,forward);
    }
    private static void capture(ClientGameTestContext ctx,String pose,int frames,Path output,float yawStep,double forward){
        CinematicAtmosphereGameTest.command(ctx,"gamemode spectator @a","gamerule minecraft:advance_time false","tp @a "+pose);
        String fixture=System.getProperty("mcvulkanrt.shadowFixture");
        if(fixture!=null){
            String lamp=switch(fixture){
                case "bright" -> "minecraft:light[level=15]";
                case "dim" -> "minecraft:light[level=10]";
                case "torch" -> "minecraft:torch";
                default -> throw new IllegalArgumentException("Unknown shadow fixture: "+fixture);
            };
            // The private capture save has a sealed room with one emitter; all three
            // variants share the support pedestal, occluder, camera and floor.
            var server=ctx.computeOnClient(net.minecraft.client.Minecraft::getSingleplayerServer);
            var loaded=server.submit(()->{for(int x=125>>4;x<=146>>4;x++)for(int z=122>>4;z<=143>>4;z++)server.overworld().getChunk(x,z);});
            ctx.waitFor(c->loaded.isDone(),240);loaded.join();
            CinematicAtmosphereGameTest.command(ctx,"time set midnight","weather clear");
            if(!Boolean.getBoolean("mcvulkanrt.reuseShadowFixture"))CinematicAtmosphereGameTest.command(ctx,
                    "fill 125 254 122 146 264 143 minecraft:stone hollow",
                    "fill 126 254 123 145 254 142 minecraft:quartz_block",
                    "fill 134 255 130 134 257 130 minecraft:stone",
                    "fill 135 255 133 136 256 133 minecraft:stone");
            CinematicAtmosphereGameTest.command(ctx,"setblock 134 258 130 "+lamp);
            var emitter=new net.minecraft.core.BlockPos(134,258,130);
            var floorProbe=new net.minecraft.core.BlockPos(135,255,131);
            int level=switch(fixture){case "bright"->15;case "dim"->10;default->14;};
            ctx.waitFor(c->c.level.getBlockState(new net.minecraft.core.BlockPos(135,254,135)).is(net.minecraft.world.level.block.Blocks.QUARTZ_BLOCK)
                    &&c.level.getBlockState(new net.minecraft.core.BlockPos(135,264,135)).is(net.minecraft.world.level.block.Blocks.STONE)
                    &&c.level.getBlockState(new net.minecraft.core.BlockPos(135,256,133)).is(net.minecraft.world.level.block.Blocks.STONE)
                    &&c.level.getBlockState(emitter).getLightEmission()==level
                    &&c.level.getBrightness(net.minecraft.world.level.LightLayer.BLOCK,floorProbe)==level-5
                    &&c.level.getBrightness(net.minecraft.world.level.LightLayer.SKY,floorProbe)==0,1200);
        }
        Integer time=Integer.getInteger("mcvulkanrt.captureTime");
        if(time!=null)CinematicAtmosphereGameTest.command(ctx,"time set "+time);
        if(!ctx.computeOnClient(c->c.gui.hud.isHidden()))ctx.getInput().pressKey(o->o.keyToggleGui);
        ctx.waitFor(c->{if(RenderStatus.current().mode()==RenderStatus.Mode.FALLBACK)throw new AssertionError(RenderStatus.current());
            return TerrainBridge.worldPresented() && c.gui.hud.isHidden();},12000);
        ctx.waitTicks(160);
        var sweep=ctx.computeOnClient(c->new WorldStageSweep(c.gameRenderer.mainCamera().position(),c.player.getYRot(),frames,output,yawStep,forward));
        if(Files.exists(sweep.output))throw new IllegalStateException("Use an empty capture directory: "+sweep.output);
        try {
            ctx.runOnClient(c->active=sweep);
            ctx.waitFor(c->Files.isRegularFile(sweep.frame(frames-1).resolve("13-world-final.png")),1200);
            for(int i=0;i<frames;i++)if(!Files.isRegularFile(sweep.frame(i).resolve("camera.json")))throw new AssertionError("Missing RT frame "+i);
        } finally {ctx.runOnClient(c->active=null);}
    }
}
