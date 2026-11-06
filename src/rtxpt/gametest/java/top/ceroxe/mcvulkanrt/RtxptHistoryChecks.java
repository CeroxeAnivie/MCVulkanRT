package top.ceroxe.mcvulkanrt;

import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Set;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.gui.screens.worldselection.WorldCreationUiState;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import top.ceroxe.mcvulkanrt.benchmark.RealtimeWindow;
import top.ceroxe.mcvulkanrt.bridge.CameraFrame;
import top.ceroxe.mcvulkanrt.bridge.RtxptPresenter;
import top.ceroxe.mcvulkanrt.bridge.TerrainBridge;
import top.ceroxe.mcvulkanrt.renderer.TerrainRenderer;
import top.ceroxe.rt.renderer.api.*;
import top.ceroxe.rt.renderer.rtxpt.MinecraftRtxptSession;

/** Isolated diagnostic replay of real MC assets. No clock/input override exists in the shipped mod. */
final class RtxptHistoryChecks {
    private static final int WARMUP = 96, CAPTURES = 32, MEASURE = 256;
    private static final boolean NATIVE = Boolean.getBoolean("mcvulkanrt.rtxptHistoryNative");
    private static final boolean SR = System.getProperty("mcvulkanrt.rtxptHistoryProfile", "quality").equals("sr");
    private static final String PROFILE = SR ? "sr-relax-quality" : NATIVE ? "rr-dlaa" : "rr-quality";

    static void run(ClientGameTestContext context) {
        context.runOnClient(client -> {
            client.options.renderDistance().set(4);
            client.options.simulationDistance().set(5);
            client.options.framerateLimit().set(net.minecraft.client.Options.UNLIMITED_FRAMERATE_CUTOFF);
            client.options.enableVsync().set(false);
            client.options.inactivityFpsLimit().set(net.minecraft.client.InactivityFpsLimit.MINIMIZED);
            client.options.cloudStatus().set(net.minecraft.client.CloudStatus.OFF);
            client.options.vignette().set(false);
        });
        try (var world = context.worldBuilder().adjustSettings(creator -> {
            var preset = creator.getSettings().worldgenLoadContext().lookupOrThrow(Registries.WORLD_PRESET)
                    .getOrThrow(WorldPresets.NORMAL);
            creator.setWorldType(new WorldCreationUiState.WorldTypeEntry(preset));
            creator.setSeed("70120261102");
        }).create()) {
            try {
                world.getServer().runOnServer(server -> {
                    var commands = server.getCommands();
                    var source = server.createCommandSourceStack();
                    for (String command : new String[]{"time set 2000", "gamerule minecraft:advance_time false",
                            "gamerule minecraft:advance_weather false", "gamerule minecraft:spawn_mobs false",
                            "weather clear", "gamemode spectator @a"})
                        commands.performPrefixedCommand(source, command);
                    var player = server.getPlayerList().getPlayers().getFirst();
                    var level = server.overworld();
                    int x = 0, z = 0;
                    level.getChunk(0, 0);
                    int y = level.getHeight(Heightmap.Types.WORLD_SURFACE, x, z);
                    player.teleportTo(level, x + .5, y + 8, z + .5, Set.of(), 135, 24, true);
                });
                world.getConnection().waitForChunksRender();
                long start = TerrainRenderer.deliveredFrames();
                context.waitFor(client -> TerrainRenderer.deliveredFrames() > start + 200, 1200);
                context.waitFor(client -> top.ceroxe.mcvulkanrt.lighting.ClientBlockLights.pendingChunks()==0, 1200);
                RealtimeWindow.waitFor(Duration.ofSeconds(3));
                context.takeScreenshot("rtxpt-705-world-hud");
                context.runOnClient(client -> {
                    try { replay(); }
                    catch (ReflectiveOperationException | java.io.IOException e) { throw new RuntimeException(e); }
                });
                long end = TerrainRenderer.deliveredFrames();
                context.waitFor(client -> TerrainRenderer.deliveredFrames() > end + 8, 1200);
                MCVulkanRTClient.LOG.info("MCVULKANRT_HISTORY_PROBE_OK: normal MC rendering resumed after replay");
                if (SR) checkResolution(context);
            } finally {
                world.getServer().runOnServer(server -> server.halt(false));
            }
        }
    }

    private static Object field(Class<?> owner, Object target, String name) throws ReflectiveOperationException {
        Field field = owner.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(target);
    }

    private static void checkResolution(ClientGameTestContext context) {
        try {
            RtxptBackgroundOutput.resize(context,1920,1080);
            checkExtent(context,"background-large",1920,1080);
            RtxptBackgroundOutput.resize(context,2560,1600);
            checkExtent(context,"background-2560x1600",2560,1600);
            context.takeScreenshot("rtxpt-705-background-resolution");
        } finally {
            RtxptBackgroundOutput.resize(context,960,540);
        }
        checkExtent(context,"background-restored",960,540);
    }
    private static void checkExtent(ClientGameTestContext context, String mode, int width, int height) {
        long start = TerrainRenderer.deliveredFrames();
        int[] attempts = {0};
        context.waitFor(client -> {
            var target = client.gameRenderer.mainRenderTarget();
            if (++attempts[0] % 100 == 0)
                MCVulkanRTClient.LOG.info("MCVULKANRT_RESOLUTION_WAIT: mode={}, expected={}x{}, window={}x{}, framebuffer={}x{}, runtime={}, deliveredSince={}",
                        mode, width, height, client.getWindow().getWidth(), client.getWindow().getHeight(), target.width, target.height,
                        TerrainRenderer.runtimeDescription(), TerrainRenderer.deliveredFrames() - start);
            return target.width == width && target.height == height && TerrainRenderer.deliveredFrames() > start + 8;
        }, 400);
        context.runOnClient(client -> {
            try {
                var renderer = (TerrainRenderer) field(TerrainBridge.class, null, "sink");
                var session = (MinecraftRtxptSession) field(TerrainRenderer.class, renderer, "session");
                var presentation = session.host().presentationStatus();
                var status = session.host().runtimeStatus();
                if (presentation.outputWidth() != width || presentation.outputHeight() != height)
                    throw new AssertionError("RTXPT output did not track the MC framebuffer: " + presentation);
                if (status.renderWidth() != width * 3 / 4 || status.renderHeight() != height * 3 / 4)
                    throw new AssertionError("Quality input did not track the output: " + status);
                MCVulkanRTClient.LOG.info("MCVULKANRT_RESOLUTION_OK: mode={}, framebuffer={}x{}, output={}x{}, input={}x{}, dlssMode={}, delivered={}",
                        mode, width, height, presentation.outputWidth(), presentation.outputHeight(),
                        status.renderWidth(), status.renderHeight(), status.dlssMode(), TerrainRenderer.deliveredFrames());
            } catch (ReflectiveOperationException e) { throw new RuntimeException(e); }
        });
    }

    private static void replay() throws ReflectiveOperationException, java.io.IOException {
        // Test-only access to the version-pinned MC bridge; no API classes or binaries are replaced.
        var original = (TerrainRenderer) field(TerrainBridge.class, null, "sink");
        var cameraFrame = (CameraFrame) field(TerrainBridge.class, null, "camera");
        var camera = cameraFrame.rtxptCamera();
        int width = cameraFrame.width, height = cameraFrame.height;
        var session = (MinecraftRtxptSession) field(TerrainRenderer.class, original, "session");
        var presenter = (RtxptPresenter) field(TerrainRenderer.class, original, "presenter");
        long revision = (long) field(TerrainRenderer.class, original, "revision");
        Field sequenceField = TerrainRenderer.class.getDeclaredField("sequence");
        sequenceField.setAccessible(true);
        long sequence = sequenceField.getLong(original);
        var environment = TerrainBridge.environment();
        var changed = perturb(environment);
        var lightingControl=session.renderer().extension(SceneLightingControl.class).orElseThrow();
        // Replay freezes the host. Use opaque background here; real transparent sky is checked separately.
        lightingControl.environmentBackground();
        var root = Path.of("diagnostics/history-probe/" + java.time.LocalDateTime.now()
                .format(java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"))).toAbsolutePath();
        Files.createDirectories(root);
        var status = session.host().runtimeStatus();
        if (status.reconstruction() != (SR ? top.ceroxe.rt.renderer.rtxpt.RtxptAccess.Reconstruction.DLSS
                : top.ceroxe.rt.renderer.rtxpt.RtxptAccess.Reconstruction.DLSS_RR))
            throw new AssertionError("Reconstruction silently changed: " + status);
        if (SR && (!status.standaloneDenoiser() || !status.relaxDenoiser() || !status.denoising()))
            throw new AssertionError("SR did not enable standalone RELAX: " + status);
        if (NATIVE && (status.renderWidth() != width || status.renderHeight() != height))
            throw new AssertionError("Native AA did not preserve the output extent: " + status);
        var terrain = TerrainBridge.snapshot();
        long triangles = terrain.sections().stream().mapToLong(s -> s.mesh().indexCount() / 3).sum();
        long geometryHash = 1;
        for (var section : terrain.sections()) {
            geometryHash = 31 * geometryHash + section.x(); geometryHash = 31 * geometryHash + section.y();
            geometryHash = 31 * geometryHash + section.z();
            geometryHash = 31 * geometryHash + section.mesh().vertices().hashCode();
        }
        Files.writeString(root.resolve("metadata.txt"), "world=NORMAL\nseed=70120261102\nprofile=" + PROFILE
                + "\noutput=" + width + "x" + height + "\ncamera=" + camera + "\nenvironment=" + environment
                + "\nperturbedEnvironment=" + changed + "\nsections=" + terrain.sections().size()
                + "\ntriangles=" + triangles + "\ngeometryHash=" + geometryHash + "\nruntime=" + status
                + "\nquality=" + session.host().pathQualityStatus() + "\nbaseline=" + System.getenv("MCVULKANRT_GPU_BASELINE")
                + "\nretained=" + session.host().retainedUpdateTimings() + "\nlightSampling=" + session.host().lightSamplingStatus()
                + "\nGPU timing scope: performance.csv contains the provider total; per-command GPU scopes are available through RtxptDiagnosticAccess and ordinary host diagnostic snapshots.\n"
                + "Timed replay includes API submit and the regular shared GPU transfer; excludes MC collection/draw. Captures excluded from timed windows.\n");
        MCVulkanRTClient.LOG.info("MCVULKANRT_PROBE_SETUP: profile={}, world=NORMAL, output={}x{}, sections={}, triangles={}, geometryHash={}, camera={}, runtime={}, root={}",
                PROFILE, width, height, terrain.sections().size(), triangles, geometryHash, camera, status, root);
        var sampling=session.host().lightSamplingStatus();
        if(sampling.representedLights()>5 && sampling.mode()!=top.ceroxe.rt.renderer.rtxpt.RtxptAccess.LightSamplingMode.SPATIAL_TREE)
            throw new AssertionError("Large MC light set did not use the spatial tree: "+sampling);
        MCVulkanRTClient.LOG.info("MCVULKANRT_WORLD_705_SETUP: sampling={}, retained={}, capturedQuads={}, correctedQuads={}",
                sampling,session.host().retainedUpdateTimings(),
                top.ceroxe.mcvulkanrt.bridge.TerrainAlbedo.capturedQuads(),top.ceroxe.mcvulkanrt.bridge.TerrainAlbedo.correctedQuads());
        // Replay on the existing session. This keeps MC's exact native resources and ownership intact.
        try (var report = Files.newBufferedWriter(root.resolve("cases.csv"));
             var performance = Files.newBufferedWriter(root.resolve("performance.csv"));
             var frames = Files.newBufferedWriter(root.resolve("timed-frames.csv"));
             var resources = Files.newBufferedWriter(root.resolve("retained-cases.csv"))) {
            report.write("profile,case,frames,captures,render_width,render_height,exports,loads,batches,uploads,history_invalidations,upload_recording_ns\n");
            performance.write("profile,case,frames,wall_ns,submit_cpu_mean_ns,submit_cpu_p95_ns,present_cpu_mean_ns,native_frame_cpu_mean_ns,gpu_samples,gpu_total_mean_ns,exports,loads,batches,uploads,history_invalidations\n");
            frames.write("profile,case,frame,sequence,sun_intensity_bits,submit_cpu_ns,present_cpu_ns\n");
            resources.write("case,light_index_builds,light_index_build_ns,resource_batches,built_blases,synchronization_wait_ns,represented_lights\n");
            for (String mode : new String[]{"fixed-before", "ulp-reset", "ulp-every-frame", "fixed-after"}) {
                lightingControl.lightingContinuity(mode.equals("ulp-reset") ? SceneLightingControl.Continuity.DISCONTINUOUS
                        : SceneLightingControl.Continuity.CONTINUOUS);
                var directory = root.resolve(PROFILE + "-" + mode);
                Files.createDirectories(directory);
                var before = session.host().lightingTimings();
                long exports = session.host().bridgeTimings().sceneExports();
                for (int frame = 0; frame < WARMUP; frame++)
                    submit(session, presenter, ++sequence, revision, width, height, camera, input(mode, frame, environment, changed));
                session.host().awaitIdle(); org.lwjgl.opengl.GL11.glFinish();
                var bridgeBefore = session.host().bridgeTimings();
                var lightBefore = session.host().lightingTimings();
                var historyBefore=session.host().historyActions();
                var resourcesBefore=session.host().retainedUpdateTimings();
                var gpuBefore = session.renderer().diagnostics().frameGpuTiming();
                long[] submits = new long[MEASURE], copies = new long[MEASURE];
                long started = System.nanoTime();
                for (int frame = 0; frame < MEASURE; frame++) {
                    var timing = submit(session, presenter, ++sequence, revision, width, height, camera,
                            input(mode, frame, environment, changed));
                    submits[frame] = timing.submit(); copies[frame] = timing.present();
                }
                session.host().awaitIdle(); org.lwjgl.opengl.GL11.glFinish();
                long wall = System.nanoTime() - started;
                var bridgeAfter = session.host().bridgeTimings();
                var lightAfter = session.host().lightingTimings();
                var historyAfter=session.host().historyActions();
                long reconstructionResets=historyAfter.reconstructionResets()-historyBefore.reconstructionResets();
                if(mode.equals("ulp-reset") ? reconstructionResets!=MEASURE : reconstructionResets!=0)
                    throw new AssertionError("Unexpected reconstruction history actions for "+mode+": "+reconstructionResets);
                MCVulkanRTClient.LOG.info("MCVULKANRT_HISTORY_705_ACTIONS: case={}, measuredFrames={}, reconstructionResets={}, pathResets={}, continuousUploads={}",
                        mode,MEASURE,reconstructionResets,historyAfter.pathAccumulationResets()-historyBefore.pathAccumulationResets(),
                        historyAfter.continuousLightingUploads()-historyBefore.continuousLightingUploads());
                var resourcesAfter=session.host().retainedUpdateTimings();
                long indexBuilds=resourcesAfter.lightIndexBuilds()-resourcesBefore.lightIndexBuilds();
                if(indexBuilds!=0)throw new AssertionError("Unchanged MC emitters rebuilt the light index during "+mode+": "+indexBuilds);
                if(resourcesAfter.resourceBatches()!=resourcesBefore.resourceBatches() || resourcesAfter.builtBlases()!=resourcesBefore.builtBlases())
                    throw new AssertionError("Environment-only replay changed native geometry");
                resources.write(mode+","+indexBuilds+","+(resourcesAfter.lightIndexBuildNanos()-resourcesBefore.lightIndexBuildNanos())+","+
                        (resourcesAfter.resourceBatches()-resourcesBefore.resourceBatches())+","+
                        (resourcesAfter.builtBlases()-resourcesBefore.builtBlases())+","+
                        (resourcesAfter.synchronizationWaitNanos()-resourcesBefore.synchronizationWaitNanos())+","+resourcesAfter.representedLights()+"\n");
                resources.flush();
                var gpuAfter = session.renderer().diagnostics().frameGpuTiming();
                long gpuSamples = gpuAfter.completedSamples() - gpuBefore.completedSamples();
                double gpuMean = gpuSamples > 0 ? (gpuAfter.averageTotalNanos() * (double)gpuAfter.completedSamples()
                        - gpuBefore.averageTotalNanos() * (double)gpuBefore.completedSamples()) / gpuSamples : Double.NaN;
                long[] sorted = submits.clone(); java.util.Arrays.sort(sorted);
                double meanSubmit = java.util.Arrays.stream(submits).average().orElseThrow();
                double meanCopy = java.util.Arrays.stream(copies).average().orElseThrow();
                performance.write(PROFILE + "," + mode + "," + MEASURE + "," + wall + "," + meanSubmit + ","
                        + sorted[(int)Math.ceil(.95 * MEASURE) - 1] + "," + meanCopy + ","
                        + (bridgeAfter.frameNanos() - bridgeBefore.frameNanos()) / (double)MEASURE + "," + gpuSamples + "," + gpuMean
                        + "," + (bridgeAfter.sceneExports() - bridgeBefore.sceneExports()) + ","
                        + (lightAfter.nativeSceneLoads() - lightBefore.nativeSceneLoads()) + ","
                        + (lightAfter.committedBatches() - lightBefore.committedBatches()) + ","
                        + (lightAfter.recordedUploads() - lightBefore.recordedUploads()) + ","
                        + (lightAfter.historyInvalidations() - lightBefore.historyInvalidations()) + "\n");
                performance.flush();
                for (int frame = 0; frame < MEASURE; frame++)
                    frames.write(PROFILE + "," + mode + "," + frame + "," + (sequence - MEASURE + frame + 1) + ","
                            + Float.floatToIntBits(input(mode, frame, environment, changed).sunIntensity()) + ","
                            + submits[frame] + "," + copies[frame] + "\n");
                frames.flush();
                MCVulkanRTClient.LOG.info("MCVULKANRT_PROBE_PERFORMANCE: profile={}, case={}, frames={}, wallMs={}, submitMeanMs={}, submitP95Ms={}, presentCpuMeanMs={}, gpuSamples={}, gpuMeanMs={}",
                        PROFILE, mode, MEASURE, wall / 1e6, meanSubmit / 1e6, sorted[(int)Math.ceil(.95 * MEASURE) - 1] / 1e6,
                        meanCopy / 1e6, gpuSamples, gpuMean / 1e6);
                for (int frame = 0; frame < CAPTURES; frame++) {
                    submit(session, presenter, ++sequence, revision, width, height, camera, input(mode, frame, environment, changed));
                    session.host().awaitIdle();
                    session.host().capture(directory.resolve(String.format(java.util.Locale.ROOT, "%03d.png", frame)));
                }
                var after = session.host().lightingTimings();
                long exportDelta = session.host().bridgeTimings().sceneExports() - exports;
                long loads = after.nativeSceneLoads() - before.nativeSceneLoads();
                long batches = after.committedBatches() - before.committedBatches();
                int count = WARMUP + MEASURE + CAPTURES;
                if (exportDelta != 0 || loads != 0) throw new AssertionError("Replay reloaded geometry");
                if (mode.startsWith("ulp-") && batches != count)
                    throw new AssertionError("1 ULP changes did not reach native lighting: " + batches);
                if (!mode.startsWith("ulp-") && batches > 1)
                    throw new AssertionError("Fixed lighting was not fixed: " + batches);
                report.write(PROFILE + "," + mode + "," + count + "," + CAPTURES + ","
                        + status.renderWidth() + "," + status.renderHeight() + "," + exportDelta + "," + loads
                        + "," + batches + "," + (after.recordedUploads() - before.recordedUploads()) + ","
                        + (after.historyInvalidations() - before.historyInvalidations()) + ","
                        + (after.uploadRecordingNanos() - before.uploadRecordingNanos()) + "\n");
                report.flush();
                MCVulkanRTClient.LOG.info("MCVULKANRT_HISTORY_CASE: profile={}, case={}, batches={}, root={}", PROFILE, mode, batches, root);
            }
        } finally {
            lightingControl.lightingContinuity(SceneLightingControl.Continuity.CONTINUOUS);
            lightingControl.transparentBackground();
            // Let the next ordinary MC frame advance beyond every explicitly consumed replay submission.
            sequenceField.setLong(original, sequence);
        }
    }

    private record CpuTiming(long submit, long present) {}
    private static CpuTiming submit(MinecraftRtxptSession session, RtxptPresenter presenter, long sequence, long revision,
            int width, int height, CameraState camera, EnvironmentState environment) {
        long begin = System.nanoTime();
        var result = session.renderer().submit(RenderFrameRequest.builder(sequence, width, height, camera)
                .minimumSceneRevision(revision).environment(environment).build());
        long submitted = System.nanoTime();
        if (result.frameSequence() != sequence || !presenter.present(session.sharedFrame(sequence)))
            throw new AssertionError("Replay frame was not rendered and consumed: " + sequence);
        return new CpuTiming(submitted - begin, System.nanoTime() - submitted);
    }

    private static EnvironmentState input(String mode, int frame, EnvironmentState environment, EnvironmentState changed) {
        return mode.startsWith("ulp-") && (frame & 1) == 0 ? changed : environment;
    }

    private static EnvironmentState perturb(EnvironmentState state) {
        return EnvironmentState.builder().skyRadiance(state.skyRed(), state.skyGreen(), state.skyBlue())
                .ambientIntensity(state.ambientIntensity())
                .sunDirection(state.sunDirectionX(), state.sunDirectionY(), state.sunDirectionZ())
                .sunRadiance(state.sunRed(), state.sunGreen(), state.sunBlue())
                .sunIntensity(Math.nextUp(state.sunIntensity())).build();
    }
}
