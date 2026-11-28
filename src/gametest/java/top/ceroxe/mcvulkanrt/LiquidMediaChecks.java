package top.ceroxe.mcvulkanrt;

import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import javax.imageio.ImageIO;
import net.fabricmc.fabric.impl.client.gametest.threading.ThreadingImpl;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.CameraType;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.worldselection.WorldCreationUiState;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Util;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import top.ceroxe.mcvulkanrt.bridge.*;
import top.ceroxe.mcvulkanrt.benchmark.RealtimeWindow;
import top.ceroxe.mcvulkanrt.benchmark.FrameProbe;
import top.ceroxe.mcvulkanrt.benchmark.mixin.ManualServerClockAccessor;

/** Fixed loaded world: actual liquid surfaces, biome colors, immersion, dry identity and frame cost. */
final class LiquidMediaChecks {
    private static final Path OUT=Path.of(System.getProperty("mcvulkanrt.benchmarkOutput","benchmark"));
    static void run(ClientGameTestContext context){
        context.runOnClient(client->{
            client.options.renderDistance().set(5);client.options.simulationDistance().set(5);
            client.options.framerateLimit().set(260);client.options.enableVsync().set(false);
            client.options.inactivityFpsLimit().set(net.minecraft.client.InactivityFpsLimit.MINIMIZED);
            client.options.cloudStatus().set(net.minecraft.client.CloudStatus.OFF);
            client.options.vignette().set(false);client.options.bobView().set(false);
            client.options.particles().set(net.minecraft.server.level.ParticleStatus.MINIMAL);
            client.options.setCameraType(CameraType.FIRST_PERSON);
            client.options.chatVisibility().set(net.minecraft.world.entity.player.ChatVisiblity.HIDDEN);
            client.options.fullscreen().set(false);client.getWindow().setWindowed(1600,1000);
            System.setProperty("mcvulkanrt.liquidFreezeTime","true");
        });
        var world=context.worldBuilder().adjustSettings(creator->{
            var flat=creator.getSettings().worldgenLoadContext().lookupOrThrow(Registries.WORLD_PRESET).getOrThrow(WorldPresets.FLAT);
            creator.setWorldType(new WorldCreationUiState.WorldTypeEntry(flat));creator.setSeed("20261117");
            creator.setGameMode(WorldCreationUiState.SelectedGameMode.CREATIVE);creator.setAllowCommands(true);
        }).create();
        try (CloseWorld cleanup = () -> {
            // Minecraft takes care of disconnecting and saving once the client loop has exited.
            if (!ThreadingImpl.isClientRunning || !ThreadingImpl.clientCanAcceptTasks) return;
            // Minecraft 26.2 waits for the integrated server from the render thread.
            // Fabric's deterministic phase barrier must be released during that wait.
            var client = context.computeOnClient(instance -> instance);
            var disconnected = client.submit(() -> client.disconnect(new TitleScreen(), false));
            RealtimeWindow.run(Duration.ofMinutes(2), () -> disconnected.isDone() && !ThreadingImpl.isServerRunning);
            disconnected.join();
        }) {
            for(var command:new String[]{"gamerule minecraft:spawn_mobs false","gamerule minecraft:advance_time false","gamerule minecraft:advance_weather false","time set 6000","weather clear","gamemode creative @a","kill @e[type=!minecraft:player]"})world.getServer().runCommand(command);
            int y=-55;
            // Four contained pools: clear, warm-ocean, swamp and emissive lava.
            for(int tank=0;tank<4;tank++){
                int x=tank*18;
                world.getServer().runCommand("fill "+x+" "+(y-1)+" 0 "+(x+12)+" "+(y+6)+" 20 minecraft:stone");
                world.getServer().runCommand("fill "+(x+1)+" "+y+" 1 "+(x+11)+" "+(y+7)+" 19 minecraft:air");
                world.getServer().runCommand("fill "+(x+1)+" "+y+" 1 "+(x+11)+" "+(y+4)+" 19 "+(tank==3?"minecraft:lava":"minecraft:water"));
                if(tank<3)world.getServer().runCommand("fillbiome "+x+" "+(y-2)+" 0 "+(x+12)+" "+(y+8)+" 20 minecraft:"+(tank==0?"plains":tank==1?"warm_ocean":"swamp"));
                world.getServer().runCommand("fill "+(x+1)+" "+y+" 19 "+(x+11)+" "+(y+5)+" 19 minecraft:white_concrete");
                for(int z:new int[]{4,8,13,17})world.getServer().runCommand("setblock "+(x+4)+" "+y+" "+z+" minecraft:sea_lantern");
            }
            world.getServer().runCommand("setblock 8 "+y+" 7 minecraft:oak_slab[waterlogged=true]");
            world.getServer().runCommand("setblock 10 "+(y+6)+" 11 minecraft:water");
            if(Boolean.getBoolean("mcvulkanrt.waterHeightProof")){
                world.getServer().runCommand("fill 5 "+(y+10)+" 2 7 "+(y+10)+" 4 minecraft:orange_concrete");
                world.getServer().runCommand("setblock 6 "+(y+10)+" 3 minecraft:sea_lantern");
            }
            world.getServer().runCommand("effect give @a minecraft:fire_resistance infinite 0 true");
            world.getServer().runOnServer(server->{
                var player=server.getPlayerList().getPlayers().getFirst();
                player.getAbilities().flying=true;player.onUpdateAbilities();player.setNoGravity(true);
            });
            context.waitTicks(4);
            context.runOnClient(client->{client.player.getAbilities().flying=true;client.player.setNoGravity(true);client.player.setDeltaMovement(0,0,0);});
            context.waitFor(client->RenderStatus.current().mode()==RenderStatus.Mode.ACTIVE,1200);
            world.getConnection().waitForChunksRender(false,1200);
            if(Boolean.getBoolean("mcvulkanrt.liquidSmokeOnly")){
                try{LiquidSmokeChecks.run(context,world,y,OUT);}finally{context.runOnClient(client->System.clearProperty("mcvulkanrt.liquidFreezeTime"));}
                return;
            }
            if(Boolean.getBoolean("mcvulkanrt.liquidRegressionChecks")){
                context.runOnClient(client->{client.getWindow().setWindowed(2560,1494);client.options.framerateLimit().set(net.minecraft.client.Options.UNLIMITED_FRAMERATE_CUTOFF);
                    top.ceroxe.mcvulkanrt.benchmark.LiquidRegression.start(client.getSingleplayerServer());});
                RealtimeWindow.run(java.time.Duration.ofMinutes(4),top.ceroxe.mcvulkanrt.benchmark.LiquidRegression::finished);
                MCVulkanRTClient.LOG.info("LIQUID_REGRESSION_COMPLETE");
                for(int view=0;view<3;view++){
                    float look=view==0?-45:view==1?-65:13;
                    double x=view==2?10.5:6.5,py=view==2?y+6.5:y+1.3;
                    world.getServer().runOnServer(server->server.getPlayerList().getPlayers().getFirst().teleportTo(server.overworld(),x,py,3.5,Set.of(),0,look,true));
                    context.waitTicks(12);context.takeScreenshot("water-reflection-"+view);
                }
                if(Boolean.getBoolean("mcvulkanrt.liquidManual"))manualInspection(context,world);
                return;
            }
            // Reopen the validated candidate for human inspection without repeating diagnostics.
            if(Boolean.getBoolean("mcvulkanrt.liquidManualOnly")){
                if(Boolean.getBoolean("mcvulkanrt.checkPresentationHandoff"))
                    context.runOnClient(client->client.getWindow().setWindowed(2560,1494));
                if(Boolean.getBoolean("mcvulkanrt.waterVisibilityProof")){
                    for(int tank=0;tank<3;tank++){
                        double x=6.5+tank*18;
                        for(int view=0;view<3;view++){
                            double z=view==2?14.5:3.5;float pitch=view==0?-45:1;
                            world.getServer().runOnServer(server->server.getPlayerList().getPlayers().getFirst().teleportTo(server.overworld(),x,y+1.3,z,Set.of(),0,pitch,true));
                            context.waitTicks(10);context.takeScreenshot("visibility-"+tank+"-"+view);
                        }
                    }
                    for(int view=0;view<2;view++){
                        double x=view==0?6.5:9.3,z=view==0?3.5:9.3;
                        float yaw=view==0?0:-36,pitch=view==0?-89:-48;
                        world.getServer().runOnServer(server->server.getPlayerList().getPlayers().getFirst().teleportTo(server.overworld(),x,y+2.8,z,Set.of(),yaw,pitch,true));
                        context.waitTicks(10);context.takeScreenshot(view==0?"under-surface-zenith":"under-flowing-column");
                    }
                }
                world.getServer().runOnServer(server->server.getPlayerList().getPlayers().getFirst().teleportTo(server.overworld(),9.3,y+2.8,9.3,Set.of(),-36,-48,true));
                if(Boolean.getBoolean("mcvulkanrt.waterHeightProof")){
                    for(int i=0;i<=24;i++){
                        double h=y+1.0+.16*(12-Math.abs(12-i));
                        world.getServer().runOnServer(server->server.getPlayerList().getPlayers().getFirst().teleportTo(server.overworld(),9.3,h,9.3,Set.of(),-36,-48,true));
                        context.waitTicks(2);context.takeScreenshot("height-"+String.format(java.util.Locale.ROOT,"%02d",i));
                    }
                }
                if(Boolean.getBoolean("mcvulkanrt.waterlineProof")){
                    for(int side=0;side<2;side++)for(int i=0;i<8;i++){
                        double x=4.25+i*.09, offset=side==0?.012:-.012;
                        world.getServer().runOnServer(server->{
                            var player=server.getPlayerList().getPlayers().getFirst();
                            var pos=BlockPos.containing(x,y+4,7.5);
                            var level=server.overworld();
                            double surface=pos.getY()+level.getFluidState(pos).getHeight(level,pos);
                            player.teleportTo(level,x,surface+offset-player.getEyeHeight(),7.5,Set.of(),0,1,true);
                        });
                        context.waitTicks(3);context.takeScreenshot("waterline-"+side+"-"+i);
                    }
                }
                context.waitTicks(8);
                world.getServer().runOnServer(server -> {
                    if (!server.saveEverything(true, true, true))
                        throw new IllegalStateException("Could not flush the liquid inspection world");
                    MCVulkanRTClient.LOG.info("MC_LIQUID_INSPECTION_WORLD_SAVED");
                });
                manualInspection(context,world);
                return;
            }
            if(Boolean.getBoolean("mcvulkanrt.liquidHotspotChecks")){
                context.runOnClient(client->client.getWindow().setWindowed(2560,1494));
                for(int tank:(Boolean.getBoolean("mcvulkanrt.liquidLavaOnly")?new int[]{3}:new int[]{3,0})){
                    int tx=tank*18;
                    world.getServer().runOnServer(server->{var player=server.getPlayerList().getPlayers().getFirst();player.teleportTo(server.overworld(),tx+6.5,-51.5,10.5,Set.of(),0,65,true);player.setDeltaMovement(0,0,0);});
                    context.waitTicks(16);
                    for(int variant:(Boolean.getBoolean("mcvulkanrt.liquidLavaOnly")?new int[]{0,5}:new int[]{0,1,2})){
                        context.runOnClient(client->{System.setProperty("mcvulkanrt.disableLiquidMedia",Boolean.toString(variant==2));System.setProperty("mcvulkanrt.disableLiquidSurface",Boolean.toString(variant==1));System.setProperty("mcvulkanrt.disableStagedBufferReuse",Boolean.toString(variant==3));System.setProperty("mcvulkanrt.localLightsDisabled",Boolean.toString(variant==4));System.setProperty("mcvulkanrt.legacyHostResponse",Boolean.toString(variant==5));});
                        RealtimeWindow.waitFor(java.time.Duration.ofSeconds(2));
                        context.runOnClient(client->{top.ceroxe.mcvulkanrt.benchmark.LiquidPassTiming.reset();FrameProbe.start(true);});
                        RealtimeWindow.waitFor(java.time.Duration.ofSeconds(4));
                        var result=context.computeOnClient(client->FrameProbe.stop());String key="near-"+(tank==3?"lava":"water")+"-"+variant;
                        context.runOnClient(client->top.ceroxe.mcvulkanrt.benchmark.LiquidPassTiming.report(key));
                        MCVulkanRTClient.LOG.info("LIQUID_HOTSPOT: case={}, {}",key,result.summary());
                        try{Files.createDirectories(OUT);Files.writeString(OUT.resolve(key+".txt"),result.summary()+"\n",StandardCharsets.UTF_8);
                            var intervals=new StringBuilder("frame,interval_ms\n");for(int frame=0;frame<result.intervalsNs().length;frame++)intervals.append(frame).append(',').append(result.intervalsNs()[frame]/1e6).append('\n');
                            Files.writeString(OUT.resolve(key+".csv"),intervals,StandardCharsets.UTF_8);}catch(Exception e){throw new IllegalStateException(e);}
                        context.takeScreenshot(key);
                    }
                }
                context.runOnClient(client->{System.clearProperty("mcvulkanrt.disableLiquidMedia");System.clearProperty("mcvulkanrt.disableLiquidSurface");System.clearProperty("mcvulkanrt.disableStagedBufferReuse");System.clearProperty("mcvulkanrt.localLightsDisabled");System.clearProperty("mcvulkanrt.legacyHostResponse");});
                MCVulkanRTClient.LOG.info("LIQUID_HOTSPOT_COMPLETE");
                if(Boolean.getBoolean("mcvulkanrt.liquidHotspotOnly"))return;
            }
            if(Boolean.getBoolean("mcvulkanrt.liquidVisualChecks")){
                for(int view=0;view<2;view++){
                    float pitch=view==0?2:-45;
                    world.getServer().runOnServer(server->server.getPlayerList().getPlayers().getFirst().teleportTo(server.overworld(),6.5,y+1.3,3.5,Set.of(),0,pitch,true));
                    context.waitTicks(24);
                    for(int variant=0;variant<6;variant++){
                        final int mode=variant;
                        context.runOnClient(client->{
                            System.setProperty("mcvulkanrt.disableLiquidSurface",Boolean.toString(mode==1));
                            System.setProperty("mcvulkanrt.keepVanillaWaterOverlay",Boolean.toString(mode==2));
                            System.setProperty("mcvulkanrt.liquidShowNormals",Boolean.toString(mode==3));
                            System.setProperty("mcvulkanrt.localLightsDisabled",Boolean.toString(mode==4));System.setProperty("mcvulkanrt.legacyHostResponse",Boolean.toString(mode==5));
                        });
                        context.waitTicks(5);
                        context.takeScreenshot("underwater-"+view+"-"+variant);
                        if(view==0&&variant==0&&Boolean.getBoolean("mcvulkanrt.liquidCaptureOpticalTargets"))context.runOnClient(client->captureOpticalTargets());
                        context.runOnClient(client->{if(RenderStatus.current().mode()!=RenderStatus.Mode.ACTIVE)throw new AssertionError("Visual diagnostic lost RT: "+RenderStatus.current());});
                    }
                }
                context.runOnClient(client->{System.clearProperty("mcvulkanrt.disableLiquidSurface");System.clearProperty("mcvulkanrt.keepVanillaWaterOverlay");System.clearProperty("mcvulkanrt.liquidShowNormals");System.clearProperty("mcvulkanrt.localLightsDisabled");System.clearProperty("mcvulkanrt.forceNativeColorCopy");System.clearProperty("mcvulkanrt.legacyHostResponse");});
                MCVulkanRTClient.LOG.info("LIQUID_VISUAL_DIAGNOSTIC_COMPLETE");
                if(Boolean.getBoolean("mcvulkanrt.liquidVisualOnly"))return;
            }
            StringBuilder report=new StringBuilder("case,media,center_r,center_g,center_b,optical_r,optical_g,optical_b,active\n");
            for(int tank=0;tank<4;tank++){
                int x=tank*18;
                world.getServer().runOnServer(server->{
                    var player=server.getPlayerList().getPlayers().getFirst();
                    player.teleportTo(server.overworld(),x+6.5,y+1.3,3.5,Set.of(),0,2,true);player.setDeltaMovement(0,0,0);
                });
                context.waitTicks(12);
                context.runOnClient(client->{client.player.setDeltaMovement(0,0,0);if(!client.player.getAbilities().flying)throw new AssertionError("Liquid fixture lost creative flight");});
                context.waitFor(client->RenderStatus.current().mode()==RenderStatus.Mode.ACTIVE&&LiquidMedia.compositedFrames()>0,1200);
                context.waitTicks(8);
                for(boolean disabled:new boolean[]{true,false}){
                    context.runOnClient(client->System.setProperty("mcvulkanrt.disableLiquidMedia",Boolean.toString(disabled)));
                    context.waitTicks(4);
                    String name="liquid-"+tank+(disabled?"-native":"-absorption");
                    Path image=context.takeScreenshot(name);
                    var line=context.computeOnClient(client->sample(name,disabled,image));report.append(line);
                }
                if(tank==0){
                    // Above water and a camera looking out through the real top surface.
                    world.getServer().runOnServer(server->server.getPlayerList().getPlayers().getFirst().teleportTo(server.overworld(),6.5,y+6.5,3.5,Set.of(),0,45,true));
                    context.waitTicks(8);context.takeScreenshot("liquid-above-surface");
                    world.getServer().runOnServer(server->server.getPlayerList().getPlayers().getFirst().teleportTo(server.overworld(),6.5,y+1.3,3.5,Set.of(),0,-65,true));
                    context.waitTicks(8);context.takeScreenshot("liquid-exit-surface");
                    world.getServer().runOnServer(server->server.getPlayerList().getPlayers().getFirst().teleportTo(server.overworld(),6.5,y+6.5,3.5,Set.of(),0,45,true));
                    context.waitTicks(12);
                    context.runOnClient(client->System.setProperty("mcvulkanrt.disableLiquidSurface","true"));
                    context.waitTicks(4);Path unreflected=context.takeScreenshot("liquid-surface-disabled");
                    context.runOnClient(client->System.clearProperty("mcvulkanrt.disableLiquidSurface"));
                    context.waitTicks(4);Path reflected=context.takeScreenshot("liquid-surface-enabled");
                    surfaceChanged(unreflected,reflected);
                    benchmark(context,"surface",report);

                }
            }
            context.runOnClient(client->System.clearProperty("mcvulkanrt.disableLiquidMedia"));
            // A fixed empty view must stay byte-identical when the effect is toggled.
            world.getServer().runOnServer(server->server.getPlayerList().getPlayers().getFirst().teleportTo(server.overworld(),-24.5,y+8,3.5,Set.of(),90,4,true));
            context.waitTicks(8);Path dryA=context.takeScreenshot("liquid-dry-enabled");
            context.runOnClient(client->System.setProperty("mcvulkanrt.disableLiquidMedia","true"));context.waitTicks(4);Path dryB=context.takeScreenshot("liquid-dry-disabled");
            // The dry optical buffer itself must be zero; frames may differ due to native animation.
            context.runOnClient(client->{System.clearProperty("mcvulkanrt.disableLiquidMedia");System.setProperty("mcvulkanrt.checkLiquidDryIdentity","true");});
            context.waitTicks(3);
            context.runOnClient(client->{if(!LiquidMedia.dryIdentityVerified())throw new AssertionError("Dry same-frame identity was not checked");System.clearProperty("mcvulkanrt.checkLiquidDryIdentity");});
            LiquidSmokeChecks.run(context,world,y,OUT);
            context.runOnClient(client->{System.clearProperty("mcvulkanrt.disableLiquidMedia");System.clearProperty("mcvulkanrt.liquidFreezeTime");});
            try{Files.createDirectories(OUT);Files.writeString(OUT.resolve("liquid-checks.csv"),report,StandardCharsets.UTF_8);}catch(Exception e){throw new IllegalStateException(e);}
            MCVulkanRTClient.LOG.info("LIQUID_CHECKS_PASS: waterBiomes=3 lava=true flowFixture=true waterloggedFixture=true surfaceImageChange=true drySameFrameIdentity=true outputs={}",OUT);
            if(Boolean.getBoolean("mcvulkanrt.liquidManual")){
                world.getServer().runOnServer(server->server.getPlayerList().getPlayers().getFirst().teleportTo(server.overworld(),6.5,y+6.5,3.5,Set.of(),0,45,true));
                context.waitTicks(8);
                manualInspection(context,world);
            }
        }
    }
    @FunctionalInterface
    private interface CloseWorld extends AutoCloseable {
        @Override
        void close();
    }

    private static void manualInspection(ClientGameTestContext context,TestSingleplayerContext world){
        boolean check=Boolean.getBoolean("mcvulkanrt.checkPresentationHandoff");
        // Release the screenshot pose once; vanilla owns movement from here on.
        world.getServer().runOnServer(server->{
            var player=server.getPlayerList().getPlayers().getFirst();
            player.setNoGravity(false);
            player.getAbilities().flying=false;
            player.onUpdateAbilities();
        });
        context.runOnClient(client->{
            client.player.setNoGravity(false);
            client.player.getAbilities().flying=false;
            if(check)checkPresentation(client,false);
            System.clearProperty("mcvulkanrt.liquidFreezeTime");
            client.options.chatVisibility().set(net.minecraft.world.entity.player.ChatVisiblity.FULL);
            top.ceroxe.mcvulkanrt.benchmark.ManualInputControl.activate(client);client.mouseHandler.releaseMouse();
            client.getWindow().setTitle("MCVulkanRT · 液体反光 / 折射 / 吸收 · 人工验收");
            RenderStatus.demonstration("液体验收：水池由左至右为普通水、暖海水、沼泽水、岩浆；可自由出入液面");
            org.lwjgl.glfw.GLFW.glfwShowWindow(client.getWindow().handle());org.lwjgl.glfw.GLFW.glfwFocusWindow(client.getWindow().handle());
            if(check)client.pauseGame(false);
        });
        if(check){
            resumeServerClock(world);
            RealtimeWindow.waitFor(java.time.Duration.ofMillis(600));
            context.runOnClient(client->checkPresentation(client,true));
        }
        MCVulkanRTClient.LOG.info("MC_VISIBLE_INSPECTION_READY: liquidMedia=true, fourPools=true, keyboardMouseRestored=true");
        Path releaseFile = Path.of(System.getProperty("mcvulkanrt.acceptanceReleaseFile"));
        resumeServerClock(world);
        RealtimeWindow.runManual(java.time.Duration.ofHours(12), () -> Files.exists(releaseFile));
    }

    private static void resumeServerClock(TestSingleplayerContext world) {
        // Fabric parked this server after waitUntilNextTick. Start its next loop at the
        // current monotonic time to discard harness time spent waiting for the client.
        world.getServer().runOnServer(server ->
                ((ManualServerClockAccessor) server).mcvulkanrt$setNextTickTimeNanos(Util.getNanos()));
    }
    private static void checkPresentation(net.minecraft.client.Minecraft client,boolean verify){
        var win=client.getWindow();var config=client.windowSurface().currentConfiguration().orElseThrow();
        var target=client.gameRenderer.mainRenderTarget();int[] w={0},h={0},fw={0},fh={0};
        org.lwjgl.glfw.GLFW.glfwGetWindowSize(win.handle(),w,h);
        org.lwjgl.glfw.GLFW.glfwGetFramebufferSize(win.handle(),fw,fh);
        var fabric=(net.fabricmc.fabric.impl.client.gametest.util.WindowHooks)(Object)win;
        MCVulkanRTClient.LOG.info("MANUAL_PRESENTATION: after={} client={}x{} framebuffer={}x{} surface={}x{} target={}x{} blitDest={}x{} gui={}x{} scale={}",verify,w[0],h[0],fw[0],fh[0],config.width(),config.height(),target.width,target.height,fabric.fabric_getRealFramebufferWidth(),fabric.fabric_getRealFramebufferHeight(),win.getGuiScaledWidth(),win.getGuiScaledHeight(),win.getGuiScale());
        if(!verify)return;
        var screen=client.gui.screen();
        if(!(screen instanceof net.minecraft.client.gui.screens.PauseScreen)||screen.width!=win.getGuiScaledWidth()||screen.height!=win.getGuiScaledHeight()
                ||win.getScreenWidth()!=w[0]||win.getScreenHeight()!=h[0]||fw[0]!=win.getWidth()||fh[0]!=win.getHeight()
                ||config.width()!=fw[0]||config.height()!=fh[0]||target.width!=fw[0]||target.height!=fh[0]
                ||fabric.fabric_getRealFramebufferWidth()!=fw[0]||fabric.fabric_getRealFramebufferHeight()!=fh[0])throw new AssertionError("Manual presentation geometry mismatch");
        int checked=0;
        for(var child:screen.children())if(child instanceof net.minecraft.client.gui.components.AbstractWidget widget&&widget.visible){
            var b=widget.getRectangle();double x=b.left()+b.width()*.5,y=b.top()+b.height()*.5;
            double mx=net.minecraft.client.MouseHandler.getScaledXPos(win,x*w[0]/screen.width),my=net.minecraft.client.MouseHandler.getScaledYPos(win,y*h[0]/screen.height);
            if(b.left()<0||b.top()<0||b.right()>screen.width||b.bottom()>screen.height||!b.containsPoint((int)mx,(int)my))throw new AssertionError("Pause button outside presentation or input mapping: "+b);
            checked++;
        }
        if(checked==0)throw new AssertionError("Pause menu has no visible controls");
        MCVulkanRTClient.LOG.info("MANUAL_PAUSE_LAYOUT_OK: visibleWidgets={} allBoundsAndCentersChecked=true",checked);
    }
    /** Native screenshot readback leaves PACK_ROW_LENGTH set to the full window width. */
    static final class ReadbackPack implements AutoCloseable {
        private final int[] names={0x0D05,0x0D02,0x0D03,0x0D04,0x806C,0x806B};
        private final int[] saved=new int[names.length];
        ReadbackPack(){for(int i=0;i<names.length;i++){saved[i]=org.lwjgl.opengl.GL11.glGetInteger(names[i]);org.lwjgl.opengl.GL11.glPixelStorei(names[i],i==0?1:0);}}
        @Override public void close(){for(int i=0;i<names.length;i++)org.lwjgl.opengl.GL11.glPixelStorei(names[i],saved[i]);}
    }
    private static void captureOpticalTargets(){
        try(var pack=new ReadbackPack()){capturePackedTargets();}
    }
    private static void capturePackedTargets(){
        try{
            var sinkField=TerrainBridge.class.getDeclaredField("sink");sinkField.setAccessible(true);var renderer=sinkField.get(null);
            var presenterField=renderer.getClass().getDeclaredField("presenter");presenterField.setAccessible(true);var presenter=presenterField.get(renderer);
            var maskField=ShadowPresenter.class.getDeclaredField("mask");maskField.setAccessible(true);var mask=(com.mojang.blaze3d.opengl.GlTexture)maskField.get(presenter);
            int w=mask.getWidth(0),h=mask.getHeight(0);var pixels=org.lwjgl.system.MemoryUtil.memAlloc(w*h*16);
            try{org.lwjgl.opengl.GL45.glGetTextureSubImage(mask.glId(),0,0,0,0,w,h,1,org.lwjgl.opengl.GL11.GL_RGBA,org.lwjgl.opengl.GL11.GL_FLOAT,pixels);
                Files.createDirectories(OUT);try(var channel=java.nio.channels.FileChannel.open(OUT.resolve("gain-"+w+"x"+h+".f32"),StandardOpenOption.CREATE,StandardOpenOption.TRUNCATE_EXISTING,StandardOpenOption.WRITE)){channel.write(pixels);}}
            finally{org.lwjgl.system.MemoryUtil.memFree(pixels);}
            for(String name:new String[]{"nativeColor","reconstruction"}){
                var field=ShadowPresenter.class.getDeclaredField(name);field.setAccessible(true);
                var texture=(com.mojang.blaze3d.opengl.GlTexture)field.get(presenter);if(texture==null)continue;
                int tw=texture.getWidth(0),th=texture.getHeight(0);var data=org.lwjgl.system.MemoryUtil.memAlloc(tw*th*16);
                try{org.lwjgl.opengl.GL45.glGetTextureSubImage(texture.glId(),0,0,0,0,tw,th,1,org.lwjgl.opengl.GL11.GL_RGBA,org.lwjgl.opengl.GL11.GL_FLOAT,data);
                    try(var channel=java.nio.channels.FileChannel.open(OUT.resolve("rt-"+name+"-"+tw+"x"+th+".f32"),StandardOpenOption.CREATE,StandardOpenOption.TRUNCATE_EXISTING,StandardOpenOption.WRITE)){while(data.hasRemaining())channel.write(data);}}
                finally{org.lwjgl.system.MemoryUtil.memFree(data);}
            }
            if(org.lwjgl.opengl.GL11.glGetError()!=0)throw new AssertionError("Lighting readback failed");
            var geometry=new StringBuilder();
            for(var section:TerrainBridge.snapshot().sections()){
                var mesh=section.mesh();var vertices=mesh.sharesOpaquePositions()?mesh.shadowPositions():null;
                var bytes=vertices==null?mesh.vertices():null;
                for(int v=0;v<mesh.vertexCount;v++){
                    float x=vertices!=null?vertices.get(v*3):bytes.getFloat(v*mesh.vertexStride());
                    float y=vertices!=null?vertices.get(v*3+1):bytes.getFloat(v*mesh.vertexStride()+4);
                    float z=vertices!=null?vertices.get(v*3+2):bytes.getFloat(v*mesh.vertexStride()+8);
                    if(Math.abs(section.z()+z-19)>.001||section.x()+x<.9||section.x()+x>12.1||section.y()+y< -55.1||section.y()+y> -49)continue;
                    float local=vertices!=null?mesh.shadowLight(v,0):Short.toUnsignedInt(bytes.getShort(v*mesh.vertexStride()+mesh.lightOffset()))/240f;
                    float sky=vertices!=null?mesh.shadowLight(v,1):Short.toUnsignedInt(bytes.getShort(v*mesh.vertexStride()+mesh.lightOffset()+2))/240f;
                    geometry.append(section.x()+x).append(',').append(section.y()+y).append(',').append(section.z()+z).append(',').append(local).append(',').append(sky).append('\n');
                }
            }
            Files.writeString(OUT.resolve("wall-baselines.csv"),geometry.toString());
            var selectedField=LiquidMedia.class.getDeclaredField("SELECTED");selectedField.setAccessible(true);
            var countField=LiquidMedia.class.getDeclaredField("selected");countField.setAccessible(true);
            var draws=(java.util.List<?>)selectedField.get(null);var liquidGeometry=new StringBuilder();
            for(int i=0;i<countField.getInt(null);i++){
                var draw=draws.get(i);var type=draw.getClass();
                var meshField=type.getDeclaredField("mesh");meshField.setAccessible(true);var mesh=(LiquidMesh)meshField.get(draw);
                float[] origin=new float[3];int axis=0;for(String name:new String[]{"x","y","z"}){var f=type.getDeclaredField(name);f.setAccessible(true);origin[axis++]=f.getInt(draw);}
                var v=mesh.vertices();for(int vertex=0;vertex<mesh.vertexCount();vertex++){
                    int first=vertex*LiquidMesh.STRIDE_FLOATS;
                    liquidGeometry.append(v[first+14]+origin[0]).append(',').append(v[first+15]+origin[1]).append(',').append(v[first+16]+origin[2]).append(',').append(v[first+3]).append('\n');
                }
            }
            Files.writeString(OUT.resolve("liquid-triangles.csv"),liquidGeometry.toString());
            var response=MinecraftLighting.hostResponse().values();var table=new StringBuilder();for(float value:response)table.append(value).append('\n');Files.writeString(OUT.resolve("host-response.txt"),table.toString());
        }catch(Exception e){throw new IllegalStateException(e);}

        for(String name:new String[]{"sceneColor","nativeColor","optical","sceneDepth"}){
            try{
                var field=LiquidMedia.class.getDeclaredField(name);field.setAccessible(true);
                var texture=(com.mojang.blaze3d.opengl.GlTexture)field.get(null);
                int w=texture.getWidth(0),h=texture.getHeight(0),components=name.equals("sceneDepth")?1:4;
                var bytes=org.lwjgl.system.MemoryUtil.memAlloc(w*h*components*4).order(java.nio.ByteOrder.nativeOrder());
                try{
                    org.lwjgl.opengl.GL45.glGetTextureSubImage(texture.glId(),0,0,0,0,w,h,1,components==1?org.lwjgl.opengl.GL11.GL_DEPTH_COMPONENT:org.lwjgl.opengl.GL11.GL_RGBA,org.lwjgl.opengl.GL11.GL_FLOAT,bytes);
                    Files.createDirectories(OUT);
                    try(var channel=java.nio.channels.FileChannel.open(OUT.resolve(name+"-"+w+"x"+h+".f32"),StandardOpenOption.CREATE,StandardOpenOption.TRUNCATE_EXISTING,StandardOpenOption.WRITE)){while(bytes.hasRemaining())channel.write(bytes);}
                }finally{org.lwjgl.system.MemoryUtil.memFree(bytes);}
                if(name.equals("sceneDepth")){
                    var data=LiquidMedia.class.getDeclaredField("FRAME_DATA");data.setAccessible(true);
                    var raw=((java.nio.ByteBuffer)data.get(null)).duplicate().order(java.nio.ByteOrder.nativeOrder());raw.position(0);raw.limit(272);
                    var values=new StringBuilder();while(raw.hasRemaining())values.append(raw.getFloat()).append('\n');
                    Files.writeString(OUT.resolve("frame-uniforms.txt"),values);
                }
            }catch(Exception e){throw new IllegalStateException(e);}
        }
    }
    private static String sample(String name,boolean disabled,Path image){
        try{
            var png=ImageIO.read(image.toFile());int rgb=png.getRGB(png.getWidth()/2,png.getHeight()/2);
            float[] optical=new float[4];
            if(!disabled)try(var pack=new ReadbackPack()){
                var field=LiquidMedia.class.getDeclaredField("optical");field.setAccessible(true);var texture=(com.mojang.blaze3d.opengl.GlTexture)field.get(null);
                org.lwjgl.opengl.GL45.glGetTextureSubImage(texture.glId(),0,png.getWidth()/2,png.getHeight()/2,0,1,1,1,org.lwjgl.opengl.GL11.GL_RGBA,org.lwjgl.opengl.GL11.GL_FLOAT,optical);
                for(int i=0;i<3;i++)if(!Float.isFinite(optical[i])||optical[i]<-.01f)throw new AssertionError("Invalid liquid optical depth "+Arrays.toString(optical));
            }
            if(!disabled&&name.startsWith("liquid-")&&name.endsWith("-absorption")&&optical[0]<.1f)throw new AssertionError("Expected nonzero in-fluid optical path: "+name);
            MCVulkanRTClient.LOG.info("LIQUID_SAMPLE: case={}, medium={}, optical={}, rgb={}, capture={}",name,LiquidMedia.profile(),Arrays.toString(optical),Integer.toHexString(rgb),LiquidMedia.diagnostics());
            return name+","+LiquidMedia.profile()+","+((rgb>>>16)&255)+","+((rgb>>>8)&255)+","+(rgb&255)+","+optical[0]+","+optical[1]+","+optical[2]+","+RenderStatus.current().mode()+"\n";
        }catch(Exception e){throw new IllegalStateException(e);}
    }
    private static void surfaceChanged(Path a,Path b){
        try{var x=ImageIO.read(a.toFile());var y=ImageIO.read(b.toFile());int changed=0;
            for(int row=0;row<x.getHeight();row++)for(int col=0;col<x.getWidth();col++){
                int u=x.getRGB(col,row),v=y.getRGB(col,row);
                if(Math.abs(((u>>16)&255)-((v>>16)&255))+Math.abs(((u>>8)&255)-((v>>8)&255))+Math.abs((u&255)-(v&255))>6)changed++;
            }
            if(changed<1000)throw new AssertionError("Liquid surface optics had no visible effect: "+changed);
            MCVulkanRTClient.LOG.info("LIQUID_SURFACE_VERIFIED: changedPixels={}",changed);
        }catch(java.io.IOException e){throw new IllegalStateException(e);}
    }
    private static void benchmark(ClientGameTestContext context,String name,StringBuilder report){
        for(boolean disabled:new boolean[]{true,false}){
            context.runOnClient(client->System.setProperty("mcvulkanrt.disableLiquidMedia",Boolean.toString(disabled)));
            RealtimeWindow.waitFor(java.time.Duration.ofSeconds(3));
            context.runOnClient(client->{client.options.framerateLimit().set(260);FrameProbe.start(true);});
            RealtimeWindow.waitFor(java.time.Duration.ofSeconds(6));
            var result=context.computeOnClient(client->FrameProbe.stop());
            if(result.fallbackFrames()!=0||result.unexpectedFrames()!=0)throw new AssertionError("Liquid benchmark did not remain ACTIVE: "+result.summary());
            String key="liquid-"+name+(disabled?"-baseline":"-full");
            MCVulkanRTClient.LOG.info("LIQUID_BENCHMARK: case={}, {}",key,result.summary());
            try{Files.createDirectories(OUT);Files.writeString(OUT.resolve(key+".txt"),result.summary()+"\n",StandardCharsets.UTF_8);
                var csv=new StringBuilder("frame,interval_ms\n");for(int i=0;i<result.intervalsNs().length;i++)csv.append(i).append(',').append(result.intervalsNs()[i]/1e6).append('\n');
                Files.writeString(OUT.resolve(key+".csv"),csv,StandardCharsets.UTF_8);
            }catch(Exception e){throw new IllegalStateException(e);}
        }
        context.runOnClient(client->System.clearProperty("mcvulkanrt.disableLiquidMedia"));
    }
}
