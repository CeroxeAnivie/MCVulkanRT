package top.ceroxe.mcvulkanrt.trailer;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.mojang.blaze3d.opengl.GlTexture;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.CameraType;
import net.minecraft.client.CloudStatus;
import net.minecraft.client.InactivityFpsLimit;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.client.TextureFilteringMethod;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.components.events.ContainerEventHandler;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.worldselection.WorldCreationUiState;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ParticleStatus;
import net.minecraft.world.entity.player.ChatVisiblity;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import org.lwjgl.glfw.GLFW;
import top.ceroxe.mcvulkanrt.MCVulkanRTClient;
import top.ceroxe.mcvulkanrt.RenderOptionsScreen;
import top.ceroxe.mcvulkanrt.RenderSettings;
import top.ceroxe.mcvulkanrt.RenderStatus;
import top.ceroxe.mcvulkanrt.benchmark.mixin.TrailerStatusHudAccessor;
import top.ceroxe.mcvulkanrt.bridge.FrameDeliveryProbe;
import top.ceroxe.mcvulkanrt.bridge.TerrainBridge;
import top.ceroxe.mcvulkanrt.renderer.TerrainRenderer;
import top.ceroxe.mcvulkanrt.trailer.TrailerCamera.Pose;
import top.ceroxe.mcvulkanrt.trailer.TrailerTimeline.ActorCue;
import top.ceroxe.mcvulkanrt.trailer.TrailerTimeline.HudMode;
import top.ceroxe.mcvulkanrt.trailer.TrailerTimeline.Shot;
import top.ceroxe.rt.renderer.api.FrameClock;

/**
 * Automated, zero-core-invasion trailer studio director for MCVulkanRT.
 *
 * Modes (-Dmcvulkanrt.trailerMode=...):
 *   build-only : Build the 4-theater studio world + companion optical resource pack, export save, exit.
 *   internal   : Deterministic 60fps lossless/CRF-14 per-shot frame capture via OpenGL mainRenderTarget.
 *   realtime   : Visible focused window live playback with DLSS 2x FG enabled for OBS / DXGI capture.
 */
public final class TrailerDirectorGameTest {
    private static final Gson JSON = new GsonBuilder().setPrettyPrinting().create();
    private static final int CHUNK_WAIT_TICKS = 2400;
    private static final int RT_STARTUP_WAIT_TICKS = 4800;

    // Active render-thread state for internal capture hook (called from BenchmarkFrameMixin after renderFrame)
    private static volatile ActiveCapture activeCapture;
    private static volatile boolean deterministicClockActive;
    private static volatile long deterministicWaveNanos;

    private static final class ActiveCapture {
        final Shot shot;
        final TrailerFrameRecorder recorder;
        final int targetFrames;
        final int fps;
        volatile boolean finished;
        volatile IOException failure;

        ActiveCapture(Shot shot, TrailerFrameRecorder recorder, int targetFrames, int fps) {
            this.shot = shot;
            this.recorder = recorder;
            this.targetFrames = targetFrames;
            this.fps = fps;
        }
    }

    private TrailerDirectorGameTest() {}

    /** Deterministic 60Hz wave clock during internal offline capture; null outside trailer capture. */
    public static FrameClock frameClock() {
        return deterministicClockActive ? FrameClock.of(deterministicWaveNanos, 0) : null;
    }

    /** Called on the render thread at the end of Minecraft.renderFrame (after GUI/HUD composition). */
    public static void onRenderFrameEnd() {
        ActiveCapture cap = activeCapture;
        if (cap == null || cap.finished) return;
        Minecraft client = Minecraft.getInstance();
        if (client.level == null) return;
        var target = client.gameRenderer.mainRenderTarget();
        if (!(target.getColorTexture() instanceof GlTexture color)) return;

        int frameIndex = cap.recorder.capturedFrames();
        if (frameIndex >= cap.targetFrames) {
            cap.finished = true;
            return;
        }
        try {
            cap.recorder.captureFrame(color);
            int next = cap.recorder.capturedFrames();
            deterministicWaveNanos = next * 1_000_000_000L / cap.fps;
            if (next < cap.targetFrames) {
                double u = cap.targetFrames <= 1 ? 0.0 : (double) next / (cap.targetFrames - 1);
                TrailerCamera.setPose(TrailerCamera.evaluate(cap.shot.rail(), u, cap.shot.easing()));
            } else {
                cap.finished = true;
            }
        } catch (IOException error) {
            cap.failure = error;
            cap.finished = true;
        }
    }

    public static void run(ClientGameTestContext context, String mode) {
        String normalizedMode = mode.trim().toLowerCase(java.util.Locale.ROOT);
        if (!normalizedMode.equals("build-only") && !normalizedMode.equals("internal") && !normalizedMode.equals("realtime")) {
            throw new IllegalArgumentException("Unsupported mcvulkanrt.trailerMode: " + mode
                    + " (expected build-only, internal, or realtime)");
        }
        int fps = Math.clamp(Integer.getInteger("mcvulkanrt.trailerFps", 60), 24, 120);
        Path outputRoot = Path.of(System.getProperty("mcvulkanrt.trailerOutput", "build/trailer-studio")).toAbsolutePath();
        Path shotsDir = outputRoot.resolve("shots");
        String exportSaveProp = System.getProperty("mcvulkanrt.trailerExportSave", "");
        String openSaveProp = System.getProperty("mcvulkanrt.trailerOpenSave", "");
        boolean useOpticalPack = Boolean.parseBoolean(System.getProperty("mcvulkanrt.trailerOpticalPack", "true"));
        List<Shot> shots = selectShots(System.getProperty("mcvulkanrt.trailerShots", "all"));

        MCVulkanRTClient.LOG.info("TRAILER_STUDIO_BEGIN: mode={}, fps={}, shots={}, output={}",
                normalizedMode, fps, shots.size(), outputRoot);

        try {
            Files.createDirectories(outputRoot);
            configureClientOptions(context, normalizedMode.equals("realtime"));

            // Optionally install and enable the companion sapphire-crystal optical resource pack.
            String opticalPackId = null;
            if (useOpticalPack) {
                Path packsDir = context.computeOnClient(Minecraft::getResourcePackDirectory);
                TrailerWorldBuilder.installCompanionOpticalPack(packsDir);
                opticalPackId = "file/mcvulkanrt-trailer-optics.zip";
                enableResourcePack(context, opticalPackId);
            }

            if (!openSaveProp.isBlank()) {
                runWithExistingSave(context, normalizedMode, openSaveProp, shots, shotsDir, outputRoot, fps);
            } else {
                runWithGeneratedWorld(context, normalizedMode, exportSaveProp, shots, shotsDir, outputRoot, fps);
            }

            MCVulkanRTClient.LOG.info("TRAILER_STUDIO_COMPLETE: mode={}, output={}", normalizedMode, outputRoot);
        } catch (IOException failure) {
            throw new UncheckedIOException("Trailer studio failed", failure);
        } finally {
            activeCapture = null;
            deterministicClockActive = false;
            TrailerCamera.clear();
            context.runOnClient(client -> {
                TrailerStatusHudAccessor.mcvulkanrt$setVisible(true);
                if (client.gui.screen() instanceof RenderOptionsScreen) {
                    client.gui.setScreen(null);
                }
            });
        }
    }

    private static void runWithGeneratedWorld(ClientGameTestContext context, String mode, String exportSaveProp,
                                              List<Shot> shots, Path shotsDir, Path outputRoot, int fps) throws IOException {
        Path saveSource;
        try (var world = context.worldBuilder().adjustSettings(creator -> {
            var flat = creator.getSettings().worldgenLoadContext()
                    .lookupOrThrow(Registries.WORLD_PRESET).getOrThrow(WorldPresets.FLAT);
            creator.setWorldType(new WorldCreationUiState.WorldTypeEntry(flat));
            creator.setName("MCVulkanRT Trailer Studio");
            creator.setAllowCommands(true);
            creator.setGenerateStructures(false);
            creator.setSeed("20261205");
        }).create()) {
            saveSource = world.getWorldSave().getSaveDirectory();
            try {
                world.getServer().runOnServer(TrailerWorldBuilder::buildAll);
                world.getConnection().waitForChunksRender(false, CHUNK_WAIT_TICKS);

                if (!mode.equals("build-only")) {
                    awaitRtReady(context);
                    executeShots(context, world.getServer(), mode, shots, shotsDir, outputRoot, fps);
                }
            } finally {
                // Save chunks cleanly before shutdown / export
                world.getServer().runOnServer(server -> {
                    server.saveEverything(false, true, true);
                    server.halt(false);
                });
            }
        }
        // Export standalone save outside the try-with-resources after session.lock is released
        Path exportTarget = !exportSaveProp.isBlank()
                ? Path.of(exportSaveProp).toAbsolutePath()
                : outputRoot.resolve("MCVulkanRT-Trailer-Studio");
        TrailerWorldBuilder.exportWorldSave(saveSource, exportTarget);
    }

    private static void runWithExistingSave(ClientGameTestContext context, String mode, String saveName,
                                            List<Shot> shots, Path shotsDir, Path outputRoot, int fps) throws IOException {
        context.runOnClient(client -> client.createWorldOpenFlows().openWorld(saveName,
                () -> { throw new AssertionError("Trailer world opening cancelled: " + saveName); }));
        context.waitFor(client -> client.player != null && client.level != null && client.gui.screen() == null, 2400);
        try {
            if (!mode.equals("build-only")) {
                awaitRtReady(context);
                var server = context.computeOnClient(Minecraft::getSingleplayerServer);
                executeShotsWithServer(context, server, mode, shots, shotsDir, outputRoot, fps);
            }
        } finally {
            var server = context.computeOnClient(Minecraft::getSingleplayerServer);
            if (server != null) server.submit(() -> server.halt(false)).join();
        }
    }

    private static void executeShots(ClientGameTestContext context,
                                     net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext serverCtx,
                                     String mode, List<Shot> shots, Path shotsDir, Path outputRoot, int fps) throws IOException {
        var server = context.computeOnClient(Minecraft::getSingleplayerServer);
        executeShotsWithServer(context, server, mode, shots, shotsDir, outputRoot, fps);
    }

    private static void executeShotsWithServer(ClientGameTestContext context, MinecraftServer server,
                                               String mode, List<Shot> shots, Path shotsDir, Path outputRoot, int fps) throws IOException {
        int width = context.computeOnClient(client -> client.gameRenderer.mainRenderTarget().width);
        int height = context.computeOnClient(client -> client.gameRenderer.mainRenderTarget().height);
        long sessionStartNanos = System.nanoTime();
        var manifestShots = new ArrayList<Map<String, Object>>();

        for (Shot shot : shots) {
            MCVulkanRTClient.LOG.info("TRAILER_SHOT_PREPARE: id={}, act={}, duration={}s, mode={}",
                    shot.id(), shot.act(), shot.durationSeconds(), mode);

            // Apply optional per-shot shadowScale override via native command path
            if (shot.shadowScaleOverride() > 0) {
                context.runOnClient(client -> {
                    if (client.getConnection() != null) {
                        client.getConnection().sendCommand("mcvulkanrt shadowScale " + shot.shadowScaleOverride());
                    }
                });
            }
            // For the Drop RT-toggle shot, start cleanly with RT OFF so 00:10.0 Drop triggers vanilla -> RTXPT reveal!
            if (shot.actorCue() == ActorCue.OPTIONS_RT_TOGGLE) {
                context.runOnClient(client -> {
                    if (RenderSettings.RT.enabled() && client.getConnection() != null) {
                        client.getConnection().sendCommand("mcvulkanrt rt off");
                    }
                });
            }

            // Configure FOV, initial camera pose, weather, time, and teleport player to load chunks
            Pose startPose = TrailerCamera.evaluate(shot.rail(), 0.0, shot.easing());
            context.runOnClient(client -> {
                client.options.fov().set(shot.fov());
                TrailerCamera.setPose(startPose);
            });
            prepareShotEnvironment(server, shot, startPose);
            waitForShotChunksAndWeather(context, shot, startPose);
            applyShotHudMode(context, shot.hudMode());

            // Let RT scene stabilize for 20 ticks before starting capture
            context.waitTicks(20);

            long wallStartNanos = System.nanoTime();
            double wallStartSec = (wallStartNanos - sessionStartNanos) / 1e9;
            MCVulkanRTClient.LOG.info("TRAILER_SHOT_START: id={}, offsetSec={}, utc={}",
                    shot.id(), String.format(java.util.Locale.ROOT, "%.3f", wallStartSec), Instant.now());

            Map<String, Object> record = new LinkedHashMap<>();
            record.put("id", shot.id());
            record.put("act", shot.act());
            record.put("titleEn", shot.titleEn());
            record.put("kickerEn", shot.kickerEn());
            record.put("titleZh", shot.titleZh());
            record.put("durationSeconds", shot.durationSeconds());
            record.put("fps", fps);
            record.put("hudMode", shot.hudMode().name());
            record.put("wallStartSeconds", Math.round(wallStartSec * 1000.0) / 1000.0);

            if (mode.equals("internal")) {
                captureShotInternal(context, server, shot, shotsDir, width, height, fps, record);
            } else {
                playShotRealtime(context, server, shot, fps, record);
            }

            long wallEndNanos = System.nanoTime();
            double wallEndSec = (wallEndNanos - sessionStartNanos) / 1e9;
            record.put("wallEndSeconds", Math.round(wallEndSec * 1000.0) / 1000.0);
            manifestShots.add(record);

            MCVulkanRTClient.LOG.info("TRAILER_SHOT_END: id={}, offsetSec={}, elapsedSec={}",
                    shot.id(),
                    String.format(java.util.Locale.ROOT, "%.3f", wallEndSec),
                    String.format(java.util.Locale.ROOT, "%.3f", (wallEndNanos - wallStartNanos) / 1e9));

            cleanupShotActors(context, server, shot);
        }

        // Write machine-readable trailer manifest for tools/Assemble-Trailer.py
        Map<String, Object> manifest = new LinkedHashMap<>();
        manifest.put("schema", 1);
        manifest.put("project", "MCVulkanRT");
        manifest.put("mode", mode);
        manifest.put("width", width);
        manifest.put("height", height);
        manifest.put("fps", fps);
        manifest.put("createdUtc", Instant.now().toString());
        manifest.put("shots", manifestShots);
        Path manifestPath = outputRoot.resolve("trailer-manifest.json");
        Files.writeString(manifestPath, JSON.toJson(manifest) + "\n", StandardCharsets.UTF_8);
        MCVulkanRTClient.LOG.info("TRAILER_MANIFEST_WRITTEN: {}", manifestPath);
    }

    /** Mode A: Deterministic frame-by-frame lossless/CRF-14 OpenGL capture. */
    private static void captureShotInternal(ClientGameTestContext context, MinecraftServer server, Shot shot,
                                            Path shotsDir, int width, int height, int fps,
                                            Map<String, Object> record) throws IOException {
        int targetFrames = shot.frameCount(fps);
        try (var recorder = new TrailerFrameRecorder(shotsDir, shot.id(), width, height, fps)) {
            var cap = new ActiveCapture(shot, recorder, targetFrames, fps);
            deterministicWaveNanos = 0L;
            deterministicClockActive = true;
            activeCapture = cap;

            int lastHandledFrame = -1;
            int safetyTicks = Math.max(2400, targetFrames * 6);
            for (int tick = 0; tick < safetyTicks && !cap.finished; tick++) {
                int captured = recorder.capturedFrames();
                if (captured != lastHandledFrame) {
                    lastHandledFrame = captured;
                    double progress = targetFrames <= 1 ? 0.0 : (double) captured / (targetFrames - 1);
                    updateShotChoreography(context, server, shot, progress, captured, fps);
                }
                context.waitTicks(1);
            }
            activeCapture = null;
            deterministicClockActive = false;
            if (cap.failure != null) throw cap.failure;

            record.put("file", shotsDir.getParent().relativize(recorder.outputPath()).toString().replace('\\', '/'));
            record.put("format", recorder.format());
            record.put("capturedFrames", recorder.capturedFrames());
        }
    }

    /** Mode B: Live wall-clock playback in a visible window with DLSS 2x FG active for OBS / DXGI capture. */
    private static void playShotRealtime(ClientGameTestContext context, MinecraftServer server, Shot shot,
                                         int fps, Map<String, Object> record) {
        deterministicClockActive = false;
        long startNanos = System.nanoTime();
        long durationNanos = (long) (shot.durationSeconds() * 1_000_000_000.0);
        int stepIndex = 0;

        while (true) {
            long elapsed = System.nanoTime() - startNanos;
            double u = Math.clamp((double) elapsed / Math.max(1L, durationNanos), 0.0, 1.0);
            Pose pose = TrailerCamera.evaluate(shot.rail(), u, shot.easing());
            context.runOnClient(client -> TrailerCamera.setPose(pose));
            updateShotChoreography(context, server, shot, u, stepIndex++, 20);
            if (elapsed >= durationNanos) break;
            context.waitTicks(1);
        }
        var fgStats = FrameDeliveryProbe.stats();
        record.put("realtimeRenderFps", Math.round(fgStats.renderFps() * 10.0) / 10.0);
        record.put("realtimePresentFps", Math.round(fgStats.presentFps() * 10.0) / 10.0);
        record.put("dlssGenerating", fgStats.generating());
    }

    private static void prepareShotEnvironment(MinecraftServer server, Shot shot, Pose startPose) {
        server.submit(() -> {
            var commands = server.getCommands();
            var source = server.createCommandSourceStack();
            var player = server.getPlayerList().getPlayers().getFirst();
            player.teleportTo(server.overworld(),
                    startPose.position().x, startPose.position().y - player.getEyeHeight(), startPose.position().z,
                    Set.of(), startPose.yaw(), startPose.pitch(), true);
            commands.performPrefixedCommand(source, "kill @e[tag=mcv_trailer]");
            commands.performPrefixedCommand(source, "time set " + shot.startDayTime());
            commands.performPrefixedCommand(source, shot.raining() ? "weather rain 100000" : "weather clear");

            if (shot.actorCue() == ActorCue.CATHEDRAL_TORCH_SWEEP) {
                int cx = TrailerWorldBuilder.CATHEDRAL_X + 17;
                int y = TrailerWorldBuilder.BASE_Y;
                int z = TrailerWorldBuilder.CATHEDRAL_Z + 22;
                commands.performPrefixedCommand(source,
                        "summon minecraft:item " + (cx - 3.5) + " " + (y + 2.3) + " " + (z + 0.5)
                                + " {Tags:[\"mcv_trailer\",\"mcv_torch_a\"],Item:{id:\"minecraft:soul_torch\",count:1},NoGravity:1b,PickupDelay:32767}");
                commands.performPrefixedCommand(source,
                        "summon minecraft:item " + (cx + 3.5) + " " + (y + 2.8) + " " + (z + 4.0)
                                + " {Tags:[\"mcv_trailer\",\"mcv_torch_b\"],Item:{id:\"minecraft:torch\",count:1},NoGravity:1b,PickupDelay:32767}");
            } else if (shot.actorCue() == ActorCue.DYNAMIC_LIGHT_CAVERN_SHOW) {
                int ox = TrailerWorldBuilder.CAVERN_X;
                int y = TrailerWorldBuilder.BASE_Y;
                int oz = TrailerWorldBuilder.CAVERN_Z;
                // End Crystal beam + Guardian laser + Glowing Mobs + Rolling glowing items!
                commands.performPrefixedCommand(source,
                        "summon minecraft:end_crystal " + (ox + 12.5) + " " + (y + 2.0) + " " + (oz + 26.5)
                                + " {Tags:[\"mcv_trailer\"],Invulnerable:1b,ShowBottom:0b,beam_target:[I;" + (ox + 24) + "," + (y + 6) + "," + (oz + 32) + "]}");
                commands.performPrefixedCommand(source,
                        "summon minecraft:guardian " + (ox + 23.5) + " " + (y + 3.0) + " " + (oz + 25.5)
                                + " {Tags:[\"mcv_trailer\"],NoGravity:1b,Invulnerable:1b,PersistenceRequired:1b}");
                commands.performPrefixedCommand(source,
                        "summon minecraft:squid " + (ox + 15.5) + " " + (y + 3.0) + " " + (oz + 25.5)
                                + " {Tags:[\"mcv_trailer\"],NoGravity:1b,Invulnerable:1b,PersistenceRequired:1b}");
                commands.performPrefixedCommand(source,
                        "summon minecraft:blaze " + (ox + 18.5) + " " + (y + 2.5) + " " + (oz + 29.5)
                                + " {Tags:[\"mcv_trailer\"],NoAI:1b,NoGravity:1b,Invulnerable:1b,PersistenceRequired:1b}");
                commands.performPrefixedCommand(source,
                        "summon minecraft:allay " + (ox + 15.5) + " " + (y + 3.5) + " " + (oz + 20.5)
                                + " {Tags:[\"mcv_trailer\"],NoAI:1b,NoGravity:1b,Invulnerable:1b,PersistenceRequired:1b}");
                commands.performPrefixedCommand(source,
                        "summon minecraft:item " + (ox + 17.5) + " " + (y + 6.3) + " " + (oz + 10.8)
                                + " {Tags:[\"mcv_trailer\",\"mcv_roller\"],Item:{id:\"minecraft:soul_torch\",count:1},PickupDelay:32767,Motion:[0.0d,0.05d,0.22d]}");
                commands.performPrefixedCommand(source,
                        "summon minecraft:item " + (ox + 19.5) + " " + (y + 6.3) + " " + (oz + 10.8)
                                + " {Tags:[\"mcv_trailer\",\"mcv_roller\"],Item:{id:\"minecraft:blaze_rod\",count:1},PickupDelay:32767,Motion:[0.02d,0.06d,0.20d]}");
            }
        }).join();
    }

    /** Per-step dynamic scene choreography: sun timelapse, moving torches, lightning, live RT options toggle, HUD reveal. */
    private static void updateShotChoreography(ClientGameTestContext context, MinecraftServer server,
                                               Shot shot, double progress, int step, int rateHz) {
        // 1. Continuous Sun-Arc Timelapse progression
        if (shot.endDayTime() != shot.startDayTime()) {
            long targetTime = Math.round(shot.startDayTime() + (shot.endDayTime() - shot.startDayTime()) * progress);
            server.execute(() -> server.getCommands().performPrefixedCommand(
                    server.createCommandSourceStack(), "time set " + targetTime));
        }

        // 2. Cathedral moving colored-caustic torch sweep
        if (shot.actorCue() == ActorCue.CATHEDRAL_TORCH_SWEEP) {
            double cx = TrailerWorldBuilder.CATHEDRAL_X + 17.0;
            double y = TrailerWorldBuilder.BASE_Y;
            double z = TrailerWorldBuilder.CATHEDRAL_Z + 22.0;
            double ax = cx + Math.sin(progress * Math.PI * 2.0) * 4.2;
            double bx = cx - Math.sin(progress * Math.PI * 2.0) * 4.2;
            server.execute(() -> {
                var cmds = server.getCommands();
                var src = server.createCommandSourceStack();
                cmds.performPrefixedCommand(src, String.format(java.util.Locale.ROOT,
                        "tp @e[tag=mcv_torch_a] %.3f %.3f %.3f", ax, y + 2.35, z + 0.5));
                cmds.performPrefixedCommand(src, String.format(java.util.Locale.ROOT,
                        "tp @e[tag=mcv_torch_b] %.3f %.3f %.3f", bx, y + 2.85, z + 4.2));
            });
        }

        // 3. Dynamic light cavern: spawn fresh rolling items & dramatic lightning bolt right on the mid-shot beat
        if (shot.actorCue() == ActorCue.DYNAMIC_LIGHT_CAVERN_SHOW && step > 0) {
            int interval = Math.max(1, (int) Math.round(rateHz * 1.6));
            if (step == interval) {
                int ox = TrailerWorldBuilder.CAVERN_X, y = TrailerWorldBuilder.BASE_Y, oz = TrailerWorldBuilder.CAVERN_Z;
                server.execute(() -> {
                    var cmds = server.getCommands();
                    var src = server.createCommandSourceStack();
                    cmds.performPrefixedCommand(src, "summon minecraft:lightning_bolt "
                            + (ox + 18.5) + " " + (y + 1.0) + " " + (oz + 32.5) + " {Tags:[\"mcv_trailer\"]}");
                    cmds.performPrefixedCommand(src, "summon minecraft:item " + (ox + 18.0) + " " + (y + 6.4) + " " + (oz + 10.8)
                            + " {Tags:[\"mcv_trailer\"],Item:{id:\"minecraft:sea_lantern\",count:1},PickupDelay:32767,Motion:[0.0d,0.06d,0.24d]}");
                });
            }
        }

        // 4. Authenticity Proof (60s Drop sync): starts RT OFF -> opens RenderOptionsScreen at 2.2s (00:07.7) ->
        //    clicks RT ON at 4.4s (00:09.9, landing right on the 00:10.0 +20dB Drop!) -> closes menu at 5.1s (00:10.6).
        if (shot.actorCue() == ActorCue.OPTIONS_RT_TOGGLE) {
            double sec = progress * shot.durationSeconds();
            context.runOnClient(client -> {
                if (sec >= 2.2 && sec < 5.1 && !(client.gui.screen() instanceof RenderOptionsScreen)) {
                    client.gui.setScreen(new RenderOptionsScreen(null, client.options));
                }
                if (client.gui.screen() instanceof RenderOptionsScreen screen) {
                    if (sec >= 4.4 && !RenderSettings.RT.enabled()) {
                        clickRtToggle(screen);
                    }
                }
                if (sec >= 5.1 && client.gui.screen() instanceof RenderOptionsScreen screen) {
                    screen.onClose();
                }
            });
        }

        // 5. Shot 08: Show StatusHud (DLSS 2x FPS) during first 3.0s (video 45.0-48.0s), then hide cleanly at 48.0s drum cut!
        if (shot.hudMode() == HudMode.STATUS_HUD_VISIBLE && shot.id().equals("08_realtime_dlss_and_outro_glide")) {
            double sec = progress * shot.durationSeconds();
            boolean showHud = sec < 3.0;
            context.runOnClient(client -> TrailerStatusHudAccessor.mcvulkanrt$setVisible(showHud));
        }
    }

    private static void cleanupShotActors(ClientGameTestContext context, MinecraftServer server, Shot shot) {
        server.submit(() -> server.getCommands().performPrefixedCommand(
                server.createCommandSourceStack(), "kill @e[tag=mcv_trailer]")).join();
        context.runOnClient(client -> {
            if (client.gui.screen() instanceof RenderOptionsScreen screen) screen.onClose();
            if (!RenderSettings.RT.enabled() && client.getConnection() != null) {
                client.getConnection().sendCommand("mcvulkanrt rt on");
            }
        });
    }

    private static void applyShotHudMode(ClientGameTestContext context, HudMode mode) {
        context.runOnClient(client -> {
            boolean wantVanillaHudHidden = (mode != HudMode.STATUS_HUD_VISIBLE);
            if (client.gui.hud.isHidden() != wantVanillaHudHidden) {
                // Keep vanilla hotbar/crosshair hidden on clean shots; StatusHud draws only when gui.hud is not hidden!
                client.gui.hud.toggle();
            }
            TrailerStatusHudAccessor.mcvulkanrt$setVisible(mode == HudMode.STATUS_HUD_VISIBLE);
        });
    }

    private static void waitForShotChunksAndWeather(ClientGameTestContext context, Shot shot, Pose startPose) {
        BlockPos center = BlockPos.containing(startPose.position());
        context.waitFor(client -> {
            if (client.level == null) return false;
            boolean loaded = client.level.getChunk(center.getX() >> 4, center.getZ() >> 4, ChunkStatus.FULL, false) != null;
            if (!loaded) return false;
            float rain = client.level.getRainLevel(1.0f);
            boolean weatherReady = shot.raining() ? rain > 0.90f : rain < 0.05f;
            return weatherReady && client.levelRenderer.hasRenderedAllSections();
        }, CHUNK_WAIT_TICKS);
    }

    private static void awaitRtReady(ClientGameTestContext context) {
        context.waitFor(client -> {
            var status = RenderStatus.current();
            if (status.mode() == RenderStatus.Mode.FALLBACK) {
                throw new AssertionError("MCVulkanRT fell back during trailer studio startup: " + status.detail());
            }
            return status.mode() == RenderStatus.Mode.ACTIVE && TerrainRenderer.deliveredFrames() >= 4;
        }, RT_STARTUP_WAIT_TICKS);
    }

    private static void configureClientOptions(ClientGameTestContext context, boolean visibleWindow) {
        context.runOnClient(client -> {
            if (visibleWindow) {
                int w = Integer.getInteger("mcvulkanrt.benchmarkWidth", 1920);
                int h = Integer.getInteger("mcvulkanrt.benchmarkHeight", 1080);
                client.options.fullscreen().set(false);
                client.getWindow().setWindowed(w, h);
                GLFW.glfwShowWindow(client.getWindow().handle());
                GLFW.glfwFocusWindow(client.getWindow().handle());
                client.getWindow().setTitle("MCVulkanRT · Trailer Studio");
            }
            client.options.renderDistance().set(Integer.getInteger("mcvulkanrt.benchmarkRenderDistance", 14));
            client.options.simulationDistance().set(6);
            client.options.setCameraType(CameraType.FIRST_PERSON);
            client.options.bobView().set(false);
            client.options.fov().set(68);
            client.options.fovEffectScale().set(0.0);
            client.options.screenEffectScale().set(0.0);
            client.options.vignette().set(false);
            client.options.cloudStatus().set(CloudStatus.OFF);
            client.options.particles().set(ParticleStatus.ALL);
            client.options.chatVisibility().set(ChatVisiblity.HIDDEN);
            client.options.pauseOnLostFocus = false;
            client.options.inactivityFpsLimit().set(InactivityFpsLimit.MINIMIZED);
            client.options.enableVsync().set(false);
            client.options.framerateLimit().set(Options.UNLIMITED_FRAMERATE_CUTOFF);
            client.options.maxAnisotropyBit().set(3);
            client.options.textureFiltering().set(TextureFilteringMethod.ANISOTROPIC);
        });
    }

    private static void enableResourcePack(ClientGameTestContext context, String packId) {
        var reload = context.computeOnClient(client -> {
            var repo = client.getResourcePackRepository();
            repo.reload();
            if (!repo.getSelectedIds().contains(packId)) {
                repo.addPack(packId);
            }
            return client.reloadResourcePacks();
        });
        context.waitFor(client -> reload.isDone(), CHUNK_WAIT_TICKS);
        reload.join();
    }

    private static void clickRtToggle(Screen screen) {
        String rtLabel = Component.translatable("mcvulkanrt.setting.rt").getString();
        AbstractWidget widget = findWidget(screen, w -> w instanceof CycleButton<?> && w.getMessage().getString().contains(rtLabel));
        if (widget == null) return;
        var event = new MouseButtonEvent(widget.getX() + widget.getWidth() / 2.0,
                widget.getY() + widget.getHeight() / 2.0, new MouseButtonInfo(0, 0));
        screen.mouseClicked(event, false);
        screen.mouseReleased(event);
    }

    private static AbstractWidget findWidget(GuiEventListener listener, java.util.function.Predicate<AbstractWidget> predicate) {
        if (listener instanceof AbstractWidget w && predicate.test(w)) return w;
        if (listener instanceof ContainerEventHandler container) {
            for (var child : container.children()) {
                AbstractWidget found = findWidget(child, predicate);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static List<Shot> selectShots(String spec) {
        List<Shot> all = TrailerTimeline.defaultShots();
        if (spec == null || spec.isBlank() || spec.equalsIgnoreCase("all")) return all;
        Set<String> wanted = Arrays.stream(spec.split(","))
                .map(String::trim).filter(s -> !s.isEmpty()).collect(Collectors.toSet());
        List<Shot> filtered = all.stream().filter(s -> wanted.contains(s.id())).toList();
        if (filtered.isEmpty()) {
            throw new IllegalArgumentException("No trailer shots matched: " + spec
                    + " (available: " + all.stream().map(Shot::id).collect(Collectors.joining(", ")) + ")");
        }
        return filtered;
    }
}
