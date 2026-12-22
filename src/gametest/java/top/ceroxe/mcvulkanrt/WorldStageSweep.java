package top.ceroxe.mcvulkanrt;

import java.nio.file.Files;
import java.nio.file.Path;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Duration;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.Options;
import net.minecraft.world.phys.Vec3;
import top.ceroxe.mcvulkanrt.benchmark.FrameProbe;
import top.ceroxe.mcvulkanrt.benchmark.RealtimeWindow;
import top.ceroxe.mcvulkanrt.bridge.TerrainBridge;
import top.ceroxe.mcvulkanrt.bridge.WorldFrameCapture;

/** Advance the camera once per base frame, not once per server teleport or screenshot. */
public final class WorldStageSweep {
    private static WorldStageSweep active;
    private final Path output;
    private final Vec3 eye, lateral;
    private final int frames;
    private final boolean opticalMotion;
    private int next;

    // Motion-probe sequence: three identical frames, two bidirectional subpixel
    // sweeps, a diagonal sweep and a final hold at the original pose.
    private static final boolean GLASS_TURN=Boolean.getBoolean("mcvulkanrt.captureGlassTurn");
    private static final int[] TURN={0,1,2,4,2,1,0,-1,-2,-4,-2,-1,0};
    private static float turnOffset(int frame,boolean horizontal){
        int i=frame-2;
        if(i<0 || i>=3*TURN.length)return 0;
        int pass=i/TURN.length;
        if((pass==0 && !horizontal)||(pass==1 && horizontal))return 0;
        return TURN[i%TURN.length]*.04f;
    }
    private final float yaw, yawStep;
    private static final boolean HOLD_CAMERA=Boolean.getBoolean("mcvulkanrt.captureHoldCamera");
    private static final boolean DISTANT=Boolean.getBoolean("mcvulkanrt.distantTest");
    private record Travel(Vec3 displacement, float startPitch, float yawDelta, float pitchDelta) {
        static Travel fromSettings(int frames, Path output) {
            String distance=System.getProperty("mcvulkanrt.captureLinearDolly");
            String end=System.getProperty("mcvulkanrt.captureEndPose");
            if(distance==null&&end==null)return null;
            if(!DISTANT||!output.getFileName().toString().equals("dolly")||frames<2||distance!=null&&end!=null)
                throw new IllegalArgumentException("Expected one linear dolly route in the private fixture");
            var start=pose(System.getProperty("mcvulkanrt.capturePose"));
            if(end!=null){
                var target=pose(end);
                return new Travel(new Vec3(target[0]-start[0],target[1]-start[1],target[2]-start[2]),
                        (float)start[4],(float)Math.IEEEremainder(target[3]-start[3],360),(float)(target[4]-start[4]));
            }
            double length=Double.parseDouble(distance), yaw=Math.toRadians(start[3]), pitch=Math.toRadians(start[4]);
            if(!Double.isFinite(length)||length<=0)throw new IllegalArgumentException("Invalid travel length");
            return new Travel(new Vec3(-Math.sin(yaw)*Math.cos(pitch),-Math.sin(pitch),Math.cos(yaw)*Math.cos(pitch)).scale(length),
                    (float)start[4],0,0);
        }
        static double[] pose(String value){
            double[] p=java.util.Arrays.stream(value.trim().split("\\s+")).mapToDouble(Double::parseDouble).toArray();
            if(p.length!=5||!java.util.Arrays.stream(p).allMatch(Double::isFinite))throw new IllegalArgumentException("Invalid camera pose");
            return p;
        }
    }
    private final Travel travel;
    private final int firstCapture;
    private final int lastCapture;
    private double progress(){return (next-1)/(double)(frames-1);}
    private static final boolean BANK_MOTION=Boolean.getBoolean("mcvulkanrt.waterBankMotion");
    private static final boolean BANK_WALK=Boolean.getBoolean("mcvulkanrt.waterBankWalk");
    private static final boolean GRASS_STILL=Boolean.getBoolean("mcvulkanrt.grassStill");
    private boolean walkingBack;
    private WorldStageSweep(Vec3 eye,float yaw,int frames,Path output,float yawStep,double forward){
        this(eye,yaw,frames,output,yawStep,forward,false);
    }
    private WorldStageSweep(Vec3 eye,float yaw,int frames,Path output,float yawStep,double forward,boolean opticalMotion){
        this.eye=eye; this.frames=frames;this.output=output;this.yaw=yaw;this.yawStep=yawStep;
        this.opticalMotion=opticalMotion;
        travel=Travel.fromSettings(frames,output);
        firstCapture=travel==null?0:Integer.getInteger("mcvulkanrt.captureFirstFrame",0);
        lastCapture=travel==null?frames-1:Integer.getInteger("mcvulkanrt.captureLastFrame",frames-1);
        if(firstCapture<0||firstCapture>lastCapture||lastCapture>=frames)throw new IllegalArgumentException("Invalid capture range");
        double radians=Math.toRadians(yaw);
        if(BANK_MOTION){
            if(frames<5 || frames%4!=1)throw new IllegalArgumentException("Water bank sweep requires 4n+1 frames");
            forward=.60/(frames/4);
        }
        if(!Double.isFinite(forward))throw new IllegalArgumentException("Invalid captureForwardStep");
        if(GLASS_TURN && frames!=4+3*TURN.length)throw new IllegalArgumentException("Glass turn requires 43 frames");
        boolean stationary=DISTANT && output.getFileName().toString().equals("hold");
        lateral=HOLD_CAMERA || stationary || GLASS_TURN || yawStep!=0 ? Vec3.ZERO : forward==0 ? new Vec3(-Math.cos(radians)*.075,0,-Math.sin(radians)*.075)
                : new Vec3(-Math.sin(radians)*forward,0,Math.cos(radians)*forward);
    }
    private Path frame(int i){return frames==1?output:output.resolve("frame-"+i);}
    public static float yaw(float original){
        if(active!=null&&active.travel!=null)return (float)(active.yaw+active.travel.yawDelta*active.progress());
        if(active!=null && GLASS_TURN)return active.yaw+turnOffset(active.next-1,true);
        if(active!=null&&DISTANT)return active.yaw+active.yawStep*active.phase();
        return active==null||active.yawStep==0?original:active.yaw+(active.next-1)*active.yawStep;
    }
    public static float pitch(float original){
        if(active!=null&&active.travel!=null)return (float)(active.travel.startPitch+active.travel.pitchDelta*active.progress());
        return active!=null && GLASS_TURN?original+turnOffset(active.next-1,false):original;
    }
    private float phase(){return (float)Math.sin(2*Math.PI*(next-1)/Math.max(1,frames-1));}
    public static Vec3 nextPosition(){
        var s=active;
        if (CorridorCrossing.active()) return CorridorCrossing.camera();
        if(s==null || s.next>=s.frames)return null;
        int i=s.next++;
        if(BANK_WALK){
            var client=net.minecraft.client.Minecraft.getInstance();
            double dx=client.player.getX()-s.eye.x;
            if(dx<-.75)s.walkingBack=true;
            if(dx>.45)s.walkingBack=false;
            client.options.keyUp.setDown(!s.walkingBack);
            client.options.keyDown.setDown(s.walkingBack);
            WorldFrameCapture.request(s.frame(i));
            return null;
        }
        if(s.opticalMotion){
            WorldFrameCapture.request(s.frame(i));
            // Two stationary poses bracket the out-and-back path, with each
            // interior pose visited in both movement directions.
            int step = Math.min(8, Math.min(i-1,s.frames-2-i));
            return s.eye.add(.08*Math.max(0,step),0,0);
        }
        if(GLASS_TURN){
            if(i==0){
                String ready=System.getProperty("mcvulkanrt.captureDielectricProbeReadyFile");
                if(ready!=null)try{Files.createFile(Path.of(ready));}catch(IOException e){throw new UncheckedIOException(e);}
            }
            top.ceroxe.mcvulkanrt.bridge.DielectricSweepProbe.frame("glass-turn",i);
        }
        if(i>=s.firstCapture&&i<=s.lastCapture)WorldFrameCapture.request(s.frame(i));
        if(BANK_MOTION){
            int quarter=s.frames/4;
            int step=i<=quarter?i:i<=3*quarter?2*quarter-i:i-4*quarter;
            return s.eye.add(s.lateral.scale(step));
        }
        if(s.travel!=null)return s.eye.add(s.travel.displacement.scale(s.progress()));
        // Hidden receiver-motion fixture: identical camera poses on the way back.
        if(DISTANT)return s.eye.add(s.lateral.scale(s.phase()*(s.frames-1)/4.));
        double offset=HOLD_CAMERA ? 0 : Boolean.getBoolean("mcvulkanrt.captureReceiverStrafe") ? Math.min(i,s.frames-1-i)*(.02/.075) : i;
        return s.eye.add(s.lateral.scale(offset));
    }
    static void captureOpticalMotion(ClientGameTestContext ctx,Vec3 eye,Path output) {
        var sweep=new WorldStageSweep(eye,135,20,output,0,0,true);
        if(Files.exists(output))throw new IllegalStateException("Use an empty capture directory: "+output);
        try {
            ctx.runOnClient(c->active=sweep);
            ctx.waitFor(c->Files.isRegularFile(sweep.frame(sweep.frames-1).resolve("13-world-final.png")),1200);
            for(int i=0;i<sweep.frames;i++){
                Path frame=sweep.frame(i);
                for(String stage : new String[]{"camera.json","02-rt-light.png","02-rt-light-zero-indirect.png","13-world-final.png"})
                    if(!Files.isRegularFile(frame.resolve(stage)))throw new AssertionError("Missing "+stage+" for optical motion frame "+i);
            }
        } finally { ctx.runOnClient(c->active=null); }
    }
    static void run(ClientGameTestContext ctx){
        String pose=System.getProperty("mcvulkanrt.capturePose");
        if(pose==null)throw new IllegalArgumentException("Missing capturePose: x y z yaw pitch");
        if (Boolean.getBoolean("mcvulkanrt.corridorProbe")) { CorridorCrossing.run(ctx,pose); return; }
        int frames=Integer.getInteger("mcvulkanrt.captureFrames",1);
        int limit=DISTANT&&System.getProperty("mcvulkanrt.captureEndPose")!=null?360:120;
        if(frames<1 || frames>limit)throw new IllegalArgumentException("captureFrames must be 1.."+limit);
        Path root=Path.of("world-stages").toAbsolutePath();
        if(DISTANT){
            if(!Files.isRegularFile(root.getParent().resolve("distant.fixture")))throw new IllegalStateException("Missing private fixture marker");
            CinematicAtmosphereGameTest.command(ctx,"gamemode spectator @a","gamerule minecraft:advance_time false","weather clear","time set 6000","tp @a "+pose);
            ctx.waitFor(c->TerrainBridge.worldPresented()&&c.levelRenderer.hasRenderedAllSections()
                    &&AcceptanceBenchmark.missingViewChunks(c)==0,12000);
            ctx.waitTicks(50);
            if(Boolean.getBoolean("mcvulkanrt.distantFloor")){
                CinematicAtmosphereGameTest.command(ctx,"fill 145 269 160 215 269 240 minecraft:smooth_quartz",
                    "fill 169 280 176 192 280 178 minecraft:stone","fill 162 280 192 196 280 194 minecraft:stone",
                    "fill 157 280 216 205 280 219 minecraft:stone","fill 177 280 201 178 280 212 minecraft:stone",
                    "fill 182 280 203 184 280 206 minecraft:stone","fill 171 280 222 191 280 222 minecraft:stone");
                ctx.waitFor(c->c.level.getBlockState(new net.minecraft.core.BlockPos(180,280,216)).is(net.minecraft.world.level.block.Blocks.STONE),600);
                ctx.waitTicks(65);
            }
            String[] modes=System.getProperty("mcvulkanrt.distantModes","hold,yaw,side,dolly").split(",");
            for(String mode:modes){
                if(!mode.matches("hold|yaw|side|dolly"))throw new IllegalArgumentException("Unknown distant route: "+mode);
                capture(ctx,pose,mode.equals("hold")?Math.min(frames,6):frames,root.resolve(mode),
                        mode.equals("yaw")?.20f:0,mode.equals("dolly")?.18:0);
            }
            return;
        }
        if(Boolean.getBoolean("mcvulkanrt.surfaceCheck")){
            surfaceCheck(ctx,root,pose);
            return;
        }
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
    private static void surfaceCheck(ClientGameTestContext ctx,Path root,String forest){
        if(!Boolean.getBoolean("mcvulkanrt.acceptanceSuite")||!Files.exists(root.getParent().resolve("surface-check.fixture")))
            throw new IllegalStateException("Expected private surface-check fixture");
        CinematicAtmosphereGameTest.command(ctx,"weather clear","time set 6000","gamemode spectator @a","tp @a "+forest);
        ctx.waitFor(c->TerrainBridge.worldPresented(),12000);
        ctx.waitFor(c->c.levelRenderer.hasRenderedAllSections()&&AcceptanceBenchmark.missingViewChunks(c)==0,1200);
        // Tick count is not a rendered frame count. The diagnostic runner signals
        // only after consecutive complete, equal frames with retained surface hits.
        if(Boolean.getBoolean("mcvulkanrt.waitForSurfaceReuse")){
            Path ready=root.getParent().resolve("surface-reuse.ready");
            MCVulkanRTClient.LOG.info("SURFACE_CHECK waiting for retained faces");
            ctx.waitFor(c->Files.isRegularFile(ready),1200);
            MCVulkanRTClient.LOG.info("SURFACE_CHECK retained faces ready");
        }
        capture(ctx,forest,3,root.resolve("forest"),.4f,0);
        String room="151.5 284 159.5 180 28";
        var lamp=new net.minecraft.core.BlockPos(151,283,148);
        var wall=new net.minecraft.core.BlockPos(151,281,151);
        CinematicAtmosphereGameTest.command(ctx,"tp @a "+room,"time set midnight");
        ctx.waitFor(c->c.level.hasChunkAt(lamp)&&c.player.getY()>280,240);
        CinematicAtmosphereGameTest.command(ctx,"fill 143 279 144 159 279 160 minecraft:smooth_quartz",
            "fill 148 280 151 154 282 151 minecraft:stone","setblock 151 283 148 minecraft:air",
            "setblock 146 280 152 minecraft:red_stained_glass","setblock 155 280 153 minecraft:oak_leaves[persistent=true]",
            "setblock 149 279 155 minecraft:grass_block","setblock 149 280 155 minecraft:short_grass");
        ctx.waitFor(c->c.level.getBlockState(wall).is(net.minecraft.world.level.block.Blocks.STONE)&&c.level.getBlockState(lamp).isAir(),240);
        capture(ctx,room,1,root.resolve("wall"),0,0);
        CinematicAtmosphereGameTest.command(ctx,"setblock 151 283 148 minecraft:sea_lantern");
        ctx.waitFor(c->c.level.getBlockState(lamp).getLightEmission()==15&&c.level.getBrightness(net.minecraft.world.level.LightLayer.BLOCK,lamp.below())==14,240);
        capture(ctx,room,1,root.resolve("lit"),0,0);
        CinematicAtmosphereGameTest.command(ctx,"fill 148 280 151 154 282 151 minecraft:air");
        ctx.waitFor(c->c.level.getBlockState(wall).isAir(),240);
        capture(ctx,room,1,root.resolve("open"),0,0);
        System.setProperty("mcvulkanrt.captureEquipment.held","torch");
        try{capture(ctx,room,3,root.resolve("held"),0,.12);}finally{System.clearProperty("mcvulkanrt.captureEquipment.held");}
        CinematicAtmosphereGameTest.command(ctx,"item replace entity @a weapon.mainhand with air","gamemode spectator @a","tp @a 615 285 150 180 40");
        ctx.waitFor(c->Math.abs(c.player.getX()-615)<1&&c.level.getChunkSource().getChunk(lamp.getX()>>4,lamp.getZ()>>4,
                net.minecraft.world.level.chunk.status.ChunkStatus.FULL,false)==null
                &&c.level.getChunkSource().getChunk(615>>4,150>>4,
                net.minecraft.world.level.chunk.status.ChunkStatus.FULL,false)!=null,600);
        MCVulkanRTClient.LOG.info("SURFACE_CHECK unloaded fixture");
        CinematicAtmosphereGameTest.command(ctx,"tp @a "+room);
        ctx.waitFor(c->Math.abs(c.player.getX()-151.5)<1&&c.level.getChunkSource().getChunk(lamp.getX()>>4,lamp.getZ()>>4,
                net.minecraft.world.level.chunk.status.ChunkStatus.FULL,false)!=null
                &&c.level.getBlockState(lamp).getLightEmission()==15&&c.level.getBlockState(wall).isAir(),600);
        capture(ctx,room,1,root.resolve("returned"),0,0);
        ctx.waitTicks(6);
        MCVulkanRTClient.LOG.info("SURFACE_CHECK completed fixture");
    }
    private static void verifyItemEmission(net.minecraft.client.Minecraft client){
        int types=0, states=0, defaults=0;
        for(var item:net.minecraft.core.registries.BuiltInRegistries.ITEM){
            if(!(item instanceof net.minecraft.world.item.BlockItem block))continue;
            var stack=item.getDefaultInstance();
            var initial=stack.getOrDefault(net.minecraft.core.component.DataComponents.BLOCK_STATE,
                    net.minecraft.world.item.component.BlockItemStateProperties.EMPTY).apply(block.getBlock().defaultBlockState());
            if(initial.getLightEmission()>0){
                defaults++;
                checkEmission(client,stack,initial);
            }
            boolean luminous=false;
            for(var state:block.getBlock().getStateDefinition().getPossibleStates()){
                if(state.getLightEmission()==0)continue;
                var props=net.minecraft.world.item.component.BlockItemStateProperties.EMPTY;
                for(var property:state.getProperties())props=props.with(property,state);
                stack.set(net.minecraft.core.component.DataComponents.BLOCK_STATE,props);
                checkEmission(client,stack,state);
                luminous=true;states++;
            }
            if(luminous)types++;
        }
        if(defaults==0 || states<defaults)throw new AssertionError("Empty block light registry");
        MCVulkanRTClient.LOG.info("BLOCK_ITEM_EMISSION_PASS types={} defaults={} states={}",types,defaults,states);
    }
    private static void checkEmission(net.minecraft.client.Minecraft client,net.minecraft.world.item.ItemStack stack,
                                      net.minecraft.world.level.block.state.BlockState state){
        var light=top.ceroxe.mcvulkanrt.lighting.EmissionMaterials.item(stack,client.player);
        if(light.level()<state.getLightEmission() || (light.rgb()&0xffffff)==0)
            throw new AssertionError("Missing item light: "+state+" -> "+light);
    }
    private static void capture(ClientGameTestContext ctx,String pose,int frames,Path output,float yawStep,double forward){
        String equipment=System.getProperty("mcvulkanrt.captureEquipment."+output.getFileName());
        boolean third=equipment!=null && equipment.startsWith("back:");
        boolean first=output.getFileName().toString().equals(System.getProperty("mcvulkanrt.captureFirstPerson"));
        boolean visible=Boolean.getBoolean("mcvulkanrt.captureThirdPerson")&&!first;
        boolean flying=Boolean.getBoolean("mcvulkanrt.captureFlying");
        if(flying)CinematicAtmosphereGameTest.command(ctx,"gamemode spectator @a");
        CinematicAtmosphereGameTest.command(ctx,"gamemode "+(visible||BANK_WALK||GRASS_STILL||flying?"creative":"spectator")+" @a",
                "gamerule minecraft:advance_time false","tp @a "+pose);
        if(GRASS_STILL)CinematicAtmosphereGameTest.command(ctx,"time set 10578");
        // Only the explicit private-world fixture may replace a lamp. Capturing
        // arbitrary water paths must not modify the scene or constrain the pose.
        boolean waterBank=Boolean.getBoolean("mcvulkanrt.waterBankFixture");
        if(waterBank){
            var lamp=new net.minecraft.core.BlockPos(225,64,42);
            ctx.waitFor(c->c.level.hasChunkAt(lamp),400);
            CinematicAtmosphereGameTest.command(ctx,"setblock 225 64 42 minecraft:torch");
            ctx.waitFor(c->c.level.getBlockState(lamp).is(net.minecraft.world.level.block.Blocks.TORCH),120);
        }
        if(Boolean.getBoolean("mcvulkanrt.captureThirdPerson"))
            ctx.runOnClient(c->c.options.setCameraType(first?net.minecraft.client.CameraType.FIRST_PERSON:net.minecraft.client.CameraType.THIRD_PERSON_BACK));
        if(output.getFileName().toString().equals(System.getProperty("mcvulkanrt.captureSeaLantern"))){
            CinematicAtmosphereGameTest.command(ctx,"setblock 299 16 107 minecraft:sea_lantern");
            ctx.waitFor(c->c.level.getBlockState(new net.minecraft.core.BlockPos(299,16,107).immutable())
                    .is(net.minecraft.world.level.block.Blocks.SEA_LANTERN),120);
        }
        if(output.getFileName().toString().equals(System.getProperty("mcvulkanrt.captureOpenWater"))){
            // Validation-only open basin above the terrain in the private test world.
            ctx.waitFor(c->c.level.hasChunkAt(new net.minecraft.core.BlockPos(243,240,12)),600);
            CinematicAtmosphereGameTest.command(ctx,"fill 231 237 1 253 242 28 minecraft:stone hollow",
                    "fill 232 242 2 252 242 27 minecraft:air", "fill 232 238 2 252 241 27 minecraft:water");
            ctx.waitFor(c->!c.level.getFluidState(new net.minecraft.core.BlockPos(242,240,11)).isEmpty(),600);
        }
        if(equipment!=null){
            String item=equipment.substring(equipment.indexOf(':')+1);
            if(!item.matches("[a-z_]+"))throw new IllegalArgumentException("Invalid fixture item");
            CinematicAtmosphereGameTest.command(ctx,"gamemode creative @a","item replace entity @a weapon.offhand with air",
                    "item replace entity @a weapon.mainhand with minecraft:"+item);
            ctx.runOnClient(c->c.options.setCameraType(third?net.minecraft.client.CameraType.THIRD_PERSON_BACK:net.minecraft.client.CameraType.FIRST_PERSON));
        }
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
        int steadySeconds=Integer.getInteger("mcvulkanrt.captureSteadySeconds",0);
        if(steadySeconds>0){
            AcceptanceBenchmark.awaitStable(ctx,output.getFileName().toString(),5,2400);
            measureSteady(ctx,output,steadySeconds);
            if(Boolean.getBoolean("mcvulkanrt.performanceOnly"))return;
        }else if(Boolean.getBoolean("mcvulkanrt.surfaceCheck")){
            ctx.waitTicks(5);
            ctx.waitFor(c->c.levelRenderer.hasRenderedAllSections()&&TerrainBridge.worldPresented(),600);
            ctx.waitTicks(6);
            MCVulkanRTClient.LOG.info("SURFACE_CHECK stage={}",output.getFileName());
        }else if(waterBank||GRASS_STILL){
            ctx.waitFor(c->TerrainBridge.worldPresented() && top.ceroxe.mcvulkanrt.lighting.ClientBlockLights.pendingChunks()==0
                    && c.gameRenderer.mainCamera().position().distanceToSqr(c.player.getEyePosition())<.001,600);
            ctx.waitTicks(DISTANT?80:24);
        }else ctx.waitTicks(160);
        String probeReadyFile=System.getProperty("mcvulkanrt.captureDielectricProbeReadyFile");
        if(probeReadyFile!=null && !GLASS_TURN){
            try{Files.createFile(Path.of(probeReadyFile));}
            catch(IOException e){throw new UncheckedIOException("Could not signal the settled camera",e);}
        }
        if(output.getFileName().toString().equals(System.getProperty("mcvulkanrt.verifyItemEmission")))
            ctx.runOnClient(WorldStageSweep::verifyItemEmission);
        if(equipment!=null)ctx.runOnClient(c->{
            var player=c.player;
            var stack=player.getMainHandItem();
            MCVulkanRTClient.LOG.info("EQUIPMENT_PROBE stop={} player={} camera={} mode={} item={} emission={} hand={} sources={}",
                    output.getFileName(),player.position(),c.gameRenderer.mainCamera().position(),c.options.getCameraType(),stack,
                    top.ceroxe.mcvulkanrt.lighting.EmissionMaterials.item(stack,player),
                    top.ceroxe.mcvulkanrt.lighting.HeldItemLights.position(player,net.minecraft.world.entity.EquipmentSlot.MAINHAND),
                    top.ceroxe.mcvulkanrt.lighting.ClientDynamicLights.itemSources());
        });
        var sweep=ctx.computeOnClient(c->new WorldStageSweep(c.gameRenderer.mainCamera().position(),c.player.getYRot(),frames,output,yawStep,forward));
        if(Files.exists(sweep.output))throw new IllegalStateException("Use an empty capture directory: "+sweep.output);
        try {
            ctx.runOnClient(c->active=sweep);
            ctx.waitFor(c->Files.isRegularFile(sweep.frame(sweep.lastCapture).resolve("13-world-final.png")),1200);
            for(int i=sweep.firstCapture;i<=sweep.lastCapture;i++)if(!Files.isRegularFile(sweep.frame(i).resolve("camera.json")))throw new AssertionError("Missing RT frame "+i);
        } finally {ctx.runOnClient(c->{
            active=null;
            if(BANK_WALK){c.options.keyUp.setDown(false);c.options.keyDown.setDown(false);}
            if(GLASS_TURN)top.ceroxe.mcvulkanrt.bridge.DielectricSweepProbe.clear();
        });}
    }

    private static void measureSteady(ClientGameTestContext ctx,Path output,int seconds){
        RealtimeWindow.waitFor(Duration.ofSeconds(3));
        awaitProfilerReady(ctx);
        ctx.runOnClient(c->{
            var limiter=c.getFramerateLimitTracker();
            if(limiter.getFramerateLimit()<Options.UNLIMITED_FRAMERATE_CUTOFF || c.options.enableVsync().get())
                throw new AssertionError("Throttled sample: "+limiter.getThrottleReason()+" limit="+limiter.getFramerateLimit());
            MCVulkanRTClient.LOG.info("FIXED_CAMERA feet={} eye={} yaw={} pitch={} flying={} simulation={} fov={} time={}",c.player.position(),c.gameRenderer.mainCamera().position(),c.player.getYRot(),c.player.getXRot(),c.player.getAbilities().flying,c.options.simulationDistance().get(),c.options.fov().get(),java.time.Instant.now());
            FrameProbe.start(true);
        });
        FrameProbe.Result result;
        try{
            RealtimeWindow.waitFor(Duration.ofSeconds(seconds));
            result=ctx.computeOnClient(c->FrameProbe.stop());
        }finally{ctx.runOnClient(c->FrameProbe.stopIfRunning());}
        MCVulkanRTClient.LOG.info("FPS_BASE_RESULT: frames={} seconds={} fps={} meanMs={} p95Ms={} maxMs={} active={} fallback={} unexpected={}",
                result.frames(),result.seconds(),result.fps(),result.meanMs(),result.p95Ms(),result.maxMs(),result.activeFrames(),result.fallbackFrames(),result.unexpectedFrames());
        if(result.unexpectedFrames()!=0 || result.activeFrames()!=result.frames())throw new AssertionError(result.summary());
        double variance=0;
        var csv=new StringBuilder("frame,interval_ns\n");
        for(int i=0;i<result.frames();i++){
            long interval=result.intervalsNs()[i];
            double delta=interval/1e6-result.meanMs();
            variance+=delta*delta;
            csv.append(i).append(',').append(interval).append('\n');
        }
        variance/=result.frames();
        try{
            Files.createDirectories(output.getParent());
            Files.writeString(output.resolveSibling(output.getFileName()+"-timing.csv"),csv);
        }
        catch(IOException e){throw new UncheckedIOException(e);}
        MCVulkanRTClient.LOG.info("FIXED_VIEW_TIMING view={} varianceMs2={} {}",output.getFileName(),variance,result.summary());
    }

    private static void awaitProfilerReady(ClientGameTestContext ctx){
        String marker=System.getProperty("mcvulkanrt.captureProfilerReadyFile");
        if(marker==null)return;
        Path ready=Path.of(marker);
        try{ Files.writeString(ready.resolveSibling("game.pid"),Long.toString(ProcessHandle.current().pid())); }
        catch(IOException ex){throw new UncheckedIOException(ex);}
        MCVulkanRTClient.LOG.info("BENCHMARK_PROFILER_WAIT: file={}",ready);
        ctx.waitFor(client->Files.isRegularFile(ready),1200);
        if(!Files.isRegularFile(ready))throw new IllegalStateException("VTune did not arm before the steady measurement");
        MCVulkanRTClient.LOG.info("BENCHMARK_PROFILER_READY: file={}",ready);
    }
}
