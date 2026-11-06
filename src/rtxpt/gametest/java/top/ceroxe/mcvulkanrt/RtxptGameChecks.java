package top.ceroxe.mcvulkanrt;

import java.time.Duration;
import java.util.Set;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.gui.screens.worldselection.WorldCreationUiState;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import top.ceroxe.mcvulkanrt.renderer.TerrainRenderer;
import top.ceroxe.mcvulkanrt.benchmark.RealtimeWindow;
import top.ceroxe.rt.renderer.rtxpt.RtxptAccess;

/** Real Fabric/MC acceptance for full RTXPT color, native UI, movement and resize. */
final class RtxptGameChecks {
    static void run(ClientGameTestContext context) {
        net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents.CLIENT_STOPPING.register(client -> {
            if(top.ceroxe.mcvulkanrt.bridge.CompiledTerrainStream.trackedSections()!=0)
                throw new AssertionError("Compiled terrain retained after client shutdown");
            MCVulkanRTClient.LOG.info("MCVULKANRT_TERRAIN_RELEASE_OK: trackedSections=0");
        });
        context.runOnClient(client -> {
            client.options.renderDistance().set(4); client.options.simulationDistance().set(4);
            client.options.framerateLimit().set(net.minecraft.client.Options.UNLIMITED_FRAMERATE_CUTOFF);
            client.options.enableVsync().set(false);
            client.options.inactivityFpsLimit().set(net.minecraft.client.InactivityFpsLimit.MINIMIZED);
            client.options.cloudStatus().set(net.minecraft.client.CloudStatus.OFF);
            client.options.vignette().set(false);
        });
        try (var world = context.worldBuilder().adjustSettings(creator -> {
            var preset = creator.getSettings().worldgenLoadContext().lookupOrThrow(Registries.WORLD_PRESET).getOrThrow(WorldPresets.FLAT);
            creator.setWorldType(new WorldCreationUiState.WorldTypeEntry(preset)); creator.setSeed("70020261102");
        }).create()) {
            BlockPos[] torch = new BlockPos[1];
            double[] origin = new double[3];
            long rigidBefore = top.ceroxe.mcvulkanrt.bridge.RigidFeatureCapture.capturedTotal();
            try {
                world.getServer().runOnServer(server -> {
                    var source=server.createCommandSourceStack();
                    for (String command : new String[]{"time set 2000", "gamerule minecraft:advance_time false", "gamerule minecraft:advance_weather false", "weather clear", "gamemode spectator @a"})
                        server.getCommands().performPrefixedCommand(source, command);
                    var player=server.getPlayerList().getPlayers().getFirst();var level=server.overworld();
                    int x=player.blockPosition().getX(),z=player.blockPosition().getZ(),y=level.getHeight(Heightmap.Types.WORLD_SURFACE,x,z);
                    origin[0]=x;origin[1]=y;origin[2]=z;
                    for(int dx=-5;dx<=5;dx++)for(int dz=5;dz<=12;dz++) level.setBlockAndUpdate(new BlockPos(x+dx,y,z+dz),Blocks.CONCRETE.pick(net.minecraft.world.item.DyeColor.WHITE).defaultBlockState());
                    for(int dy=1;dy<=4;dy++)for(int dx=-4;dx<=4;dx++) level.setBlockAndUpdate(new BlockPos(x+dx,y+dy,z+11),Blocks.CONCRETE.pick(
                            Boolean.getBoolean("mcvulkanrt.rtxptShowcase") ? net.minecraft.world.item.DyeColor.WHITE
                                    : dx<0 ? net.minecraft.world.item.DyeColor.RED : net.minecraft.world.item.DyeColor.BLUE).defaultBlockState());
                    torch[0] = new BlockPos(x-2,y+1,z+7);
                    level.setBlockAndUpdate(torch[0],Blocks.TORCH.defaultBlockState());
                    level.setBlockAndUpdate(new BlockPos(x+2,y+1,z+7),Blocks.GLASS.defaultBlockState());
                    server.getCommands().performPrefixedCommand(source,"summon minecraft:pig "+(x+.5)+" "+(y+1)+" "+(z+7.5)+" {NoAI:1b,Silent:1b}");
                    player.teleportTo(level,x+.5,y+4,z+.5,Set.of(),0,15,true);
                });
                world.getConnection().waitForChunksRender();
                waitFrames(context,4);
                if(Boolean.getBoolean("mcvulkanrt.rtxptShowcase")) {
                    RtxptShowcaseChecks.run(context,origin,command -> world.getServer().runOnServer(server ->
                            server.getCommands().performPrefixedCommand(server.createCommandSourceStack(),command)));
                    return;
                }
                if(!top.ceroxe.mcvulkanrt.diagnostics.RenderCosts.AVAILABLE) {
                    context.runOnClient(client -> RtxptCompositionChecks.verifyDisabled());
                    MCVulkanRTClient.LOG.info("MCVULKANRT_DIAGNOSTICS_DISABLED_OK: fresh frames={}, no CPU/CSV/JFR/provider GPU collection",TerrainRenderer.deliveredFrames());
                    return;
                }
                context.waitFor(client -> top.ceroxe.mcvulkanrt.lighting.ClientBlockLights.index().level(torch[0].getX(),torch[0].getY(),torch[0].getZ())>0,200);
                context.runOnClient(client -> {
                    var pos=torch[0];
                    client.level.doAnimateTick(pos.getX(),pos.getY(),pos.getZ(),1,net.minecraft.util.RandomSource.create(42),null,new BlockPos.MutableBlockPos());
                    if(top.ceroxe.mcvulkanrt.lighting.BlockParticleSource.current()!=null) throw new AssertionError("Particle source scope leaked");
                    var independent=client.particleEngine.createParticle(net.minecraft.core.particles.ParticleTypes.FLAME,pos.getX()+2,pos.getY()+1,pos.getZ(),0,0,0);
                    if(independent==null) throw new AssertionError("Independent flame was not created");
                    try (var probe=top.ceroxe.mcvulkanrt.lighting.IntrinsicLightProbe.open()) {
                        var lights=new top.ceroxe.mcvulkanrt.lighting.DynamicLightBuffer();lights.begin();
                        ((top.ceroxe.mcvulkanrt.lighting.ParticleEmitter)independent).mcvulkanrt$capture(lights,.5f,null);
                        if(lights.sourceCount()!=1) throw new AssertionError("Independent particle light was suppressed");
                    } finally { independent.remove(); }
                });
                waitFrames(context,4);
                context.takeScreenshot("rtxpt-705-world-hud");
                RtxptCompositionChecks.verify(context);
                long before=TerrainRenderer.tracedFrames();
                context.runOnClient(client -> client.player.setYRot(8));
                waitFrames(context,4);
                context.runOnClient(client -> {
                    if(TerrainRenderer.tracedFrames()<=before)throw new AssertionError("Camera did not submit fresh RTXPT frames");
                    client.getWindow().setWindowed(640,360);
                });
                context.waitFor(client -> client.gameRenderer.mainRenderTarget().width==640 && client.gameRenderer.mainRenderTarget().height==360,200);
                waitFrames(context,4); context.takeScreenshot("rtxpt-705-resize");
                context.runOnClient(client -> client.getWindow().setWindowed(960,540));
                context.waitFor(client -> client.gameRenderer.mainRenderTarget().width==960 && client.gameRenderer.mainRenderTarget().height==540,200);
                waitFrames(context,4);
                RealtimeWindow.waitFor(Duration.ofSeconds(5));
                context.runOnClient(client -> {
                    var limiter=client.getFramerateLimitTracker();
                    if(limiter.getFramerateLimit()<net.minecraft.client.Options.UNLIMITED_FRAMERATE_CUTOFF || client.options.enableVsync().get())
                        throw new AssertionError("Acceptance window is throttled: limit="+limiter.getFramerateLimit()+", reason="+limiter.getThrottleReason());
                    MCVulkanRTClient.LOG.info("MCVULKANRT_PACING: setting={}, effective={}, throttle={}, vsync={}, inactivity={}",
                            client.options.framerateLimit().get(),limiter.getFramerateLimit(),limiter.getThrottleReason(),
                            client.options.enableVsync().get(),client.options.inactivityFpsLimit().get());
                });
                long steadyFrames=TerrainRenderer.tracedFrames(), steadyExports=TerrainRenderer.sceneExports(), steadyStarted=System.nanoTime();
                long stableLightRevision=top.ceroxe.mcvulkanrt.lighting.ClientBlockLights.index().revision();
                long stableShapeQueries=top.ceroxe.mcvulkanrt.lighting.ClientBlockLights.index().emitterShapeQueries();
                RealtimeWindow.waitFor(Duration.ofSeconds(15));
                context.runOnClient(client -> {
                    if(RenderStatus.current().mode()!=RenderStatus.Mode.ACTIVE) throw new AssertionError("RTXPT delivery stopped");
                    if(top.ceroxe.mcvulkanrt.bridge.RigidFeatureCapture.capturedTotal()<=rigidBefore) throw new AssertionError("Rigid capture validation did not run");
                    if(top.ceroxe.mcvulkanrt.lighting.BlockParticleSource.attributed()==0 || top.ceroxe.mcvulkanrt.lighting.BlockParticleSource.suppressed()==0)
                        throw new AssertionError("Block-particle provenance validation did not run");
                    if(top.ceroxe.mcvulkanrt.bridge.TerrainAlbedo.capturedQuads()==0
                            || top.ceroxe.mcvulkanrt.bridge.TerrainAlbedo.correctedQuads()==0)
                        throw new AssertionError("Native block tint capture did not remove baked raster shading: captured="
                                +top.ceroxe.mcvulkanrt.bridge.TerrainAlbedo.capturedQuads()+", corrected="
                                +top.ceroxe.mcvulkanrt.bridge.TerrainAlbedo.correctedQuads());
                    var index=top.ceroxe.mcvulkanrt.lighting.ClientBlockLights.index();
                    long shapeQueries=index.emitterShapeQueries()-stableShapeQueries;
                    if(index.revision()==stableLightRevision && shapeQueries!=0)
                        throw new AssertionError("Unchanged block sources repeated native shape queries: "+shapeQueries);
                    MCVulkanRTClient.LOG.info("MCVULKANRT_MC_CAPTURE_OK: albedoQuads={}, correctedQuads={}, staticShapeQueries={}, staticRevisionChanged={}, sectionBuilds={}",
                            top.ceroxe.mcvulkanrt.bridge.TerrainAlbedo.capturedQuads(),top.ceroxe.mcvulkanrt.bridge.TerrainAlbedo.correctedQuads(),
                            shapeQueries,index.revision()!=stableLightRevision,index.sceneSectionBuilds());
                    MCVulkanRTClient.LOG.info("MCVULKANRT_RTXPT_STEADY: frames={}, exports={}, seconds={}, attributed={}, suppressed={}, rigidParts={}",
                            TerrainRenderer.tracedFrames()-steadyFrames,TerrainRenderer.sceneExports()-steadyExports,(System.nanoTime()-steadyStarted)/1e9,
                            top.ceroxe.mcvulkanrt.lighting.BlockParticleSource.attributed(),top.ceroxe.mcvulkanrt.lighting.BlockParticleSource.suppressed(),
                            top.ceroxe.mcvulkanrt.bridge.RigidFeatureCapture.capturedTotal()-rigidBefore);
                    MCVulkanRTClient.LOG.info("MCVULKANRT_RTXPT_DELIVERY_OK: frames={}, runtime={}, diagnostics={}, timings={}",
                            TerrainRenderer.deliveredFrames(),TerrainRenderer.runtimeDescription(),top.ceroxe.mcvulkanrt.diagnostics.RenderCosts.directory(),FrameTimings.current());
                });
                context.takeScreenshot("rtxpt-705-final");
                world.getServer().runOnServer(server -> server.getCommands().performPrefixedCommand(server.createCommandSourceStack(),"time set midnight"));
                context.waitFor(client -> top.ceroxe.mcvulkanrt.bridge.TerrainBridge.environment().sunIntensity()==0,200);
                waitForTelemetry(context);
                long editLoads=TerrainRenderer.lightingTimings().nativeSceneLoads(), editExports=TerrainRenderer.sceneExports();
                var editResources=TerrainRenderer.retainedTimings();
                for (var entry : java.util.Map.of("torch",Blocks.TORCH.defaultBlockState(),"glowstone",Blocks.GLOWSTONE.defaultBlockState()).entrySet()) {
                    world.getServer().runOnServer(server -> server.overworld().setBlockAndUpdate(torch[0],entry.getValue()));
                    context.waitFor(client -> client.level.getBlockState(torch[0])==entry.getValue(),200);
                    world.getConnection().waitForChunksRender();
                    context.runOnClient(client -> System.setProperty("mcvulkanrt.localLightsDisabled","true"));
                    waitFrames(context,40);
                    var dark=context.takeScreenshot("rtxpt-705-night-"+entry.getKey()+"-off");
                    context.runOnClient(client -> System.clearProperty("mcvulkanrt.localLightsDisabled"));
                    waitFrames(context,40);
                    var lit=context.takeScreenshot("rtxpt-705-night-"+entry.getKey()+"-on");
                    compareLighting(dark,lit,entry.getKey());
                }
                waitForTelemetry(context);
                context.runOnClient(client -> {
                    var resources=TerrainRenderer.retainedTimings();
                    var lights=TerrainRenderer.lightSampling();
                    long loads=TerrainRenderer.lightingTimings().nativeSceneLoads()-editLoads;
                    long exports=TerrainRenderer.sceneExports()-editExports;
                    if(loads!=0 || exports!=0) throw new AssertionError("Local block edits reloaded the full scene: loads="+loads+", exports="+exports);
                    if(resources.resourceBatches()<=editResources.resourceBatches() || resources.builtBlases()<=editResources.builtBlases())
                        throw new AssertionError("Block edit did not execute native mesh deltas: "+resources);
                    if(lights.mode()!=RtxptAccess.LightSamplingMode.SPATIAL_TREE || lights.representedLights()<7)
                        throw new AssertionError("Analytic block lights did not use the retained spatial tree: "+lights);
                    MCVulkanRTClient.LOG.info("MCVULKANRT_RETAINED_705_OK: fullExports={}, nativeLoads={}, resourceBatches={}, builtBlases={}, retainedBlases={}, sampling={}",
                            exports,loads,resources.resourceBatches()-editResources.resourceBatches(),resources.builtBlases()-editResources.builtBlases(),
                            resources.retainedBlases()-editResources.retainedBlases(),lights);
                });
                // Real daylight evolution must be tested too; fixed-time screenshots cannot prove normal-play cost.
                // Cross a telemetry poll after the last structural edit, so its load cannot enter this window.
                var previousPoll=TerrainRenderer.lightingTimings();
                context.waitFor(client -> TerrainRenderer.lightingTimings()!=previousPoll,200);
                world.getServer().runOnServer(server -> {
                    var source=server.createCommandSourceStack();
                    server.getCommands().performPrefixedCommand(source,"time set 2000");
                });
                waitFrames(context,40);waitForTelemetry(context);
                var evolving=new DaylightBaseline[1];
                context.runOnClient(client -> evolving[0]=new DaylightBaseline(TerrainRenderer.sceneExports(),
                        TerrainRenderer.tracedFrames(),TerrainRenderer.lightingTimings(),TerrainRenderer.historyActions()));
                world.getServer().runOnServer(server -> server.getCommands().performPrefixedCommand(
                        server.createCommandSourceStack(),"gamerule minecraft:advance_time true"));
                RealtimeWindow.waitFor(Duration.ofSeconds(5));
                var finalPoll=TerrainRenderer.lightingTimings();
                context.waitFor(client -> TerrainRenderer.lightingTimings()!=finalPoll,200);
                context.runOnClient(client -> {
                    var lightingBefore=evolving[0].lighting();
                    var lightingAfter=TerrainRenderer.lightingTimings();
                    long frames=TerrainRenderer.tracedFrames()-evolving[0].frames();
                    long exports=TerrainRenderer.sceneExports()-evolving[0].sceneExports();
                    long loads=lightingAfter.nativeSceneLoads()-lightingBefore.nativeSceneLoads();
                    long batches=lightingAfter.committedBatches()-lightingBefore.committedBatches();
                    long uploads=lightingAfter.recordedUploads()-lightingBefore.recordedUploads();
                    long invalidations=lightingAfter.historyInvalidations()-lightingBefore.historyInvalidations();
                    MCVulkanRTClient.LOG.info("MCVULKANRT_EVOLVING_DAYLIGHT_705: freshFrames={}, sceneExports={}, nativeLoads={}, batches={}, uploads={}, uploadRecordingNs={}, historyInvalidations={}",
                            frames,exports,loads,batches,uploads,
                            lightingAfter.uploadRecordingNanos()-lightingBefore.uploadRecordingNanos(),invalidations);
                    if(exports!=0 || loads!=0)throw new AssertionError("Environment-only changes rebuilt the RTXPT native scene");
                    if(batches<=0 || uploads<=0)throw new AssertionError("Environment-only changes did not execute native lighting updates");
                    long resets=TerrainRenderer.historyActions().reconstructionResets()-evolving[0].history().reconstructionResets();
                    if(resets!=0)throw new AssertionError("Continuous daylight reset RR reconstruction history: "+resets);
                    if(frames<=0)throw new AssertionError("Daylight evolution did not render fresh RTXPT frames");
                    MCVulkanRTClient.LOG.info("MCVULKANRT_CONTINUOUS_DAYLIGHT_OK: reconstructionResets={}, actions={}",resets,TerrainRenderer.historyActions());
                    MCVulkanRTClient.LOG.info("MCVULKANRT_RTXPT_SMOKE_OK: version=7.0.5, frames={}, diagnostics={}",
                            TerrainRenderer.deliveredFrames(),top.ceroxe.mcvulkanrt.diagnostics.RenderCosts.directory());
                });
                context.takeScreenshot("rtxpt-705-evolving-daylight");
                RtxptCompositionChecks.verifyControls(context);
            } finally {
                System.clearProperty("mcvulkanrt.localLightsDisabled");
                world.getServer().runOnServer(server -> server.halt(false));
            }
        }
    }
    private record DaylightBaseline(long sceneExports,long frames,RtxptAccess.LightingTimings lighting,RtxptAccess.HistoryActions history) {}
    private static void waitForTelemetry(ClientGameTestContext context) {
        var previous=TerrainRenderer.lightingTimings();
        context.waitFor(client -> TerrainRenderer.lightingTimings()!=previous,200);
    }
    private static void compareLighting(java.nio.file.Path dark,java.nio.file.Path lit,String source) {
        try {
            var a=javax.imageio.ImageIO.read(dark.toFile());var b=javax.imageio.ImageIO.read(lit.toFile());
            int bright=0,unchanged=0;
            for(int y=300;y<a.getHeight()-20;y++)for(int x=20;x<a.getWidth()-20;x++) {
                int pa=a.getRGB(x,y),pb=b.getRGB(x,y),delta=0;
                for(int shift=0;shift<24;shift+=8)delta=Math.max(delta,((pb>>>shift)&255)-((pa>>>shift)&255));
                if(delta>12)bright++;else if(delta<3)unchanged++;
            }
            if(bright<500)throw new AssertionError("No visible RTXPT world illumination from "+source+": brightPixels="+bright);
            if(unchanged<500)throw new AssertionError("Local source changed the entire frame unexpectedly");
            MCVulkanRTClient.LOG.info("MCVULKANRT_LIGHTING_PIXELS_OK: source={}, brightPixels={}, unchangedPixels={}",source,bright,unchanged);
        } catch(java.io.IOException e) {throw new java.io.UncheckedIOException(e);}
    }
    private static void waitFrames(ClientGameTestContext context,int count) {
        long before=TerrainRenderer.deliveredFrames();
        context.waitFor(client -> {
            if(RenderStatus.current().mode()==RenderStatus.Mode.FALLBACK)throw new AssertionError("RTXPT failed; see client log");
            return TerrainRenderer.deliveredFrames()>=before+count;
        },1200);
    }
}
