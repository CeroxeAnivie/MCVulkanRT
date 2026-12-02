package top.ceroxe.mcvulkanrt;

import com.mojang.blaze3d.opengl.GlTexture;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.gamerules.GameRules;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL45;
import org.lwjgl.system.MemoryUtil;
import top.ceroxe.mcvulkanrt.bridge.DielectricSweepProbe;
import top.ceroxe.mcvulkanrt.bridge.TerrainBridge;
import top.ceroxe.mcvulkanrt.bridge.TerrainFrame;
import top.ceroxe.rt.renderer.api.FrameClock;

/** Continuous frame capture of the four-block fixture in an isolated 1122 copy. */
public final class GlassSweepGameTest {
    private static final int STILL = 16, SWEEP = 48, FULL_SWEEP_END = STILL + 2 * SWEEP;
    private static final int FINE_SWEEP = 48, FRAMES = FULL_SWEEP_END + 2 * FINE_SWEEP;
    private static final int WIDTH = 1024, HEIGHT = 800;
    private static final double X = -683.9, Y = 66, Z = 257.5;
    private static final float YAW = 145, PITCH = 27;
    private static final boolean NIGHT_OVERVIEW = Boolean.getBoolean("mcvulkanrt.glassSweepNightOverview");
    private static final boolean FORENSICS = Boolean.getBoolean("mcvulkanrt.glassForensics")
            && System.getProperty("mcvulkanrt.glassSweepSave") != null;
    private static final int STABLE_START_FRAMES = 30;
    private static int clockFrame;
    private static StartView starting;
    private static Capture active;

    static void run(ClientGameTestContext context, String save) {
        try {
            context.runOnClient(client -> {
                client.options.renderDistance().set(12);
                client.options.simulationDistance().set(5);
                client.options.setCameraType(CameraType.FIRST_PERSON);
                client.options.bobView().set(false);
                client.options.pauseOnLostFocus = false;
                client.createWorldOpenFlows().openWorld(save,
                        () -> { throw new AssertionError("Glass sweep save opening cancelled: " + save); });
            });
            context.waitFor(client -> client.player != null && client.level != null && client.gui.screen() == null, 2400);
            if (NIGHT_OVERVIEW) setNight(context);
            if (!context.computeOnClient(client -> client.gui.hud.isHidden())) {
                context.getInput().pressKey(options -> options.keyToggleGui);
                context.waitFor(client -> client.gui.hud.isHidden(), 120);
            }
            context.runOnClient(client -> setPose(client, 0));
            context.waitFor(client -> {
                requireNoFallback();
                return RenderStatus.current().mode() == RenderStatus.Mode.ACTIVE
                        && client.level.hasChunkAt(net.minecraft.core.BlockPos.containing(X, Y, Z));
            }, 3600);
            var startView = FORENSICS ? awaitStartView(context) : null;
            if (startView == null) context.waitTicks(30);
            Path output = Path.of(System.getProperty("mcvulkanrt.benchmarkOutput", "benchmark"));
            Files.createDirectories(output);
            try (var sceneLog = FORENSICS ? newCaptureLog(output, "glass-scene.csv") : null;
                 var capture = new Capture(output, startView, sceneLog)) {
                if (sceneLog != null) sceneLog.write("frame,cameraSequence,timeNanos,localReceivers,opticalSections\n");
                context.runOnClient(client -> active = capture);
                try {
                    context.waitFor(client -> { requireNoFallback(); return capture.frames == FRAMES; }, 1200);
                } finally {
                    context.runOnClient(client -> {
                        active = null;
                        DielectricSweepProbe.clear();
                    });
                }
                if (capture.unlit != 0) throw new AssertionError("Glass sweep lost RT on " + capture.unlit + " frames");
                MCVulkanRTClient.LOG.info("GLASS_SWEEP_CAPTURE: frames={}, unlit={}, output={}", capture.frames, capture.unlit, output);
            }
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        } finally {
            AcceptanceBenchmark.disconnectAcceptanceWorld(context);
        }
    }

    private static void requireNoFallback() {
        if (RenderStatus.current().mode() == RenderStatus.Mode.FALLBACK) throw new AssertionError("Glass sweep lost RT");
    }

    private static StartView awaitStartView(ClientGameTestContext context) {
        var start = new StartView();
        context.runOnClient(client -> starting = start);
        try {
            context.waitFor(client -> {
                requireNoFallback();
                return start.ready();
            }, 2400);
        } catch (RuntimeException | AssertionError failure) {
            throw new AssertionError("Glass forensics start: " + start.status, failure);
        } finally {
            context.runOnClient(client -> starting = null);
        }
        return start;
    }

    public static FrameClock forensicClock() {
        return FORENSICS ? FrameClock.of(frameNanos(clockFrame), 0) : null;
    }

    private static long frameNanos(int frame) { return frame * 1_000_000_000L / 60; }

    private static void setNight(ClientGameTestContext context) {
        MinecraftServer server = context.computeOnClient(Minecraft::getSingleplayerServer);
        var setup = server.submit(() -> {
            var commands = server.getCommands();
            var source = server.createCommandSourceStack();
            commands.performPrefixedCommand(source, "time set midnight");
            commands.performPrefixedCommand(source, "weather clear");
            server.getGameRules().set(GameRules.ADVANCE_TIME, false, server);
            server.getGameRules().set(GameRules.ADVANCE_WEATHER, false, server);
        });
        // GameTest owns the frame/tick semaphore while its test code runs.
        context.waitFor(client -> setup.isDone(), 120);
        setup.join();
    }

    public static void beforeFrame() {
        if (starting != null) setPose(Minecraft.getInstance(), 0);
        if (active != null && active.frames < FRAMES) {
            clockFrame = active.frames;
            setPose(Minecraft.getInstance(), active.frames);
            DielectricSweepProbe.frame("glass", active.frames);
        }
    }

    public static void clearParticlesBeforeRender() {
        if (starting != null || active != null) Minecraft.getInstance().particleEngine.clearParticles();
    }

    private static void setPose(Minecraft client, int frame) {
        double offset;
        if (frame < FULL_SWEEP_END) {
            double sweep = frame < STILL ? 0 : (frame - STILL + 1.0) / SWEEP;
            offset = -1.0 + 2.0 * (sweep <= 1.0 ? sweep : 2.0 - sweep);
        } else {
            // Revisit the refracted interior edges at one eighth the speed.
            double sweep = (frame - FULL_SWEEP_END + 1.0) / FINE_SWEEP;
            offset = -5.0 / 6.0 + .25 * (sweep <= 1.0 ? sweep : 2.0 - sweep);
        }
        var player = client.player;
        player.setPos(X + .819 * offset, NIGHT_OVERVIEW ? 68 : Y, Z - .574 * offset);
        player.setDeltaMovement(net.minecraft.world.phys.Vec3.ZERO);
        player.setYRot(NIGHT_OVERVIEW ? 152 : YAW);
        player.setXRot(NIGHT_OVERVIEW ? 42 : PITCH);
        player.setOldPosAndRot();
    }

    public static void captureWorld() {
        if (starting != null) starting.observe();
        if (active == null || active.frames == FRAMES) return;
        var camera = TerrainBridge.cameraFrame();
        if (camera == null) throw new AssertionError("Glass sweep camera was not published");
        var target = Minecraft.getInstance().gameRenderer.mainRenderTarget();
        var texture = (GlTexture) target.getColorTexture();
        int x = (target.width - WIDTH) / 2, y = (target.height - HEIGHT) / 2;
        if (x < 0 || y < 0) throw new AssertionError("Glass sweep framebuffer is too small");
        var capture = active;
        GL45.glGetTextureSubImage(texture.glId(), 0, x, y, 0, WIDTH, HEIGHT, 1, GL11.GL_RGBA,
                GL11.GL_UNSIGNED_BYTE, capture.pixels.clear());
        boolean presented = TerrainBridge.worldPresented();
        if (!presented) capture.unlit++;
        try {
            if (capture.startView != null) {
                String signature = capture.startView.scene.sample(TerrainBridge.snapshot(), camera);
                if (capture.frames == 0 && !capture.startView.signature.equals(signature)) {
                    throw new AssertionError("Glass optical scene changed between the barrier and frame 0");
                }
                capture.sceneLog.write(capture.frames + "," + camera.sequence + "," + frameNanos(clockFrame) + "," + signature);
                capture.sceneLog.newLine();
            }
            while (capture.pixels.hasRemaining()) capture.colors.write(capture.pixels);
            var row = new StringBuilder().append(capture.frames).append(',').append(camera.sequence)
                    .append(',').append(presented).append(',').append(camera.width).append(',').append(camera.height)
                    .append(',').append(x).append(',').append(y);
            for (double v : camera.cameraToWorld()) row.append(',').append(v);
            for (double v : camera.projection()) row.append(',').append(v);
            capture.metadata.write(row.toString());
            capture.metadata.newLine();
            capture.frames++;
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    private static final class StartView {
        private final WaterSweepResidency.Scene scene = new WaterSweepResidency.Scene();
        private String signature, status = "waiting for first presented frame";
        private long sequence = -1;
        private int stable;

        boolean ready() { return stable >= STABLE_START_FRAMES; }

        void observe() {
            var client = Minecraft.getInstance();
            var terrain = TerrainBridge.snapshot();
            var camera = TerrainBridge.cameraFrame();
            int missing = AcceptanceBenchmark.missingViewChunks(client);
            if (!TerrainBridge.worldPresented() || camera == null || terrain == null || !terrain.complete()
                    || missing != 0 || !client.levelRenderer.hasRenderedAllSections() || !fixturePublished(terrain)) {
                stable = 0;
                status = "waiting for RT, complete view and four published panes (missing chunks=" + missing + ")";
                return;
            }
            String current = scene.sample(terrain, camera);
            if (!current.equals(signature) || camera.sequence != sequence + 1) stable = 0;
            signature = current;
            sequence = camera.sequence;
            status = "stable frames=" + ++stable + "/" + STABLE_START_FRAMES;
        }

        private static boolean fixturePublished(TerrainFrame terrain) {
            return published(terrain, "red", -686, 66, 255) && published(terrain, "yellow", -687, 66, 254)
                    && published(terrain, "light_blue", -685, 66, 254) && published(terrain, "lime", -686, 66, 253);
        }

        private static boolean published(TerrainFrame terrain, String color, int x, int y, int z) {
            for (var section : terrain.optics().resident()) {
                if (section.x() != (x & ~15) || section.y() != (y & ~15) || section.z() != (z & ~15)) continue;
                for (var mesh : section.media()) {
                    if (mesh.profileId().equals("stained_glass:" + color)
                            && mesh.contains(x - section.x() + .5f, y - section.y() + .5f, z - section.z() + .5f)) return true;
                }
                return false;
            }
            return false;
        }
    }

    private static BufferedWriter newCaptureLog(Path output, String name) throws IOException {
        return Files.newBufferedWriter(output.resolve(name), StandardOpenOption.CREATE_NEW);
    }

    private static final class Capture implements AutoCloseable {
        final FileChannel colors;
        final BufferedWriter metadata;
        final StartView startView;
        final BufferedWriter sceneLog;
        final ByteBuffer pixels = MemoryUtil.memAlloc(WIDTH * HEIGHT * 4);
        int frames, unlit;

        Capture(Path output, StartView startView, BufferedWriter sceneLog) throws IOException {
            colors = FileChannel.open(output.resolve("glass-1024x800.rgba"), StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
            metadata = newCaptureLog(output, "glass-camera.csv");
            this.startView = startView;
            this.sceneLog = sceneLog;
        }

        @Override public void close() throws IOException {
            try (colors; metadata) {
                MemoryUtil.memFree(pixels);
            }
        }
    }
}
