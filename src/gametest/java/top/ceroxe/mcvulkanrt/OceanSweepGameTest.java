package top.ceroxe.mcvulkanrt;

import com.mojang.blaze3d.opengl.GlTexture;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Set;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.Camera;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ParticleStatus;
import net.minecraft.server.MinecraftServer;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.level.material.FogType;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL21;
import org.lwjgl.opengl.GL45;
import org.lwjgl.system.MemoryUtil;
import top.ceroxe.mcvulkanrt.bridge.CameraFrame;
import top.ceroxe.mcvulkanrt.bridge.TerrainBridge;

/** Fixed underwater camera sweep across Z=240 in the 1122 fixture. */
public final class OceanSweepGameTest {
    private static final int STILL_FRAMES = 12;
    private static final int MOVE_FRAMES = 64;
    private static final int FRAME_COUNT = STILL_FRAMES + MOVE_FRAMES + STILL_FRAMES;
    private static final int WIDTH = 2560;
    private static final int HEIGHT = 1494;
    private static final int[] PACK_STATE = {
        GL11.GL_PACK_ALIGNMENT, GL11.GL_PACK_ROW_LENGTH, GL11.GL_PACK_SKIP_ROWS,
        GL11.GL_PACK_SKIP_PIXELS, GL12.GL_PACK_IMAGE_HEIGHT, GL12.GL_PACK_SKIP_IMAGES
    };
    private static final double X = -633.290256;
    private static final double EYE_Y = 56.22;
    private static final double START_Z = 235.5;
    private static final double END_Z = 243.5;
    private static final int SECTION_X = SectionPos.posToSectionCoord(X);
    private static final int START_SECTION_Z = SectionPos.posToSectionCoord(START_Z);
    private static final int END_SECTION_Z = SectionPos.posToSectionCoord(END_Z);
    public static final float YAW = -108.0f;
    public static final float PITCH = 1.5f;
    private static final double POSE_TOLERANCE = 0.002;
    private static final double PROJECTION_TOLERANCE = 1.0e-6;
    private static boolean cameraLocked;
    private static Capture active;

    private OceanSweepGameTest() {}

    static void run(ClientGameTestContext context, String save) {
        try {
            context.runOnClient(client -> {
                client.options.renderDistance().set(12);
                client.options.simulationDistance().set(5);
                client.options.setCameraType(CameraType.FIRST_PERSON);
                client.options.bobView().set(false);
                client.options.fov().set(70);
                client.options.fovEffectScale().set(0.0);
                client.options.screenEffectScale().set(0.0);
                client.options.particles().set(ParticleStatus.MINIMAL);
                client.options.pauseOnLostFocus = false;
                client.createWorldOpenFlows().openWorld(save,
                        () -> { throw new AssertionError("Ocean sweep save opening cancelled: " + save); });
            });
            context.waitFor(client -> client.player != null && client.level != null && client.gui.screen() == null, 2400);
            prepareWorld(context);
            if (!context.computeOnClient(client -> client.gui.hud.isHidden())) {
                context.getInput().pressKey(options -> options.keyToggleGui);
                context.waitFor(client -> client.gui.hud.isHidden(), 120);
            }
            context.runOnClient(client -> cameraLocked = true);
            context.waitFor(client -> {
                requireNoFallback();
                return RenderStatus.current().mode() == RenderStatus.Mode.ACTIVE
                        && TerrainBridge.worldPresented()
                        && client.level.hasChunk(SECTION_X, START_SECTION_Z)
                        && client.level.hasChunk(SECTION_X, END_SECTION_Z);
            }, 3600);
            context.runOnClient(OceanSweepGameTest::verifyRoute);
            context.waitTicks(30);

            Path output = Path.of(System.getProperty("mcvulkanrt.benchmarkOutput", "benchmark-ocean"));
            Files.createDirectories(output);
            try (Capture capture = new Capture(output)) {
                context.runOnClient(client -> active = capture);
                try {
                    context.waitFor(client -> {
                        requireNoFallback();
                        return capture.frames == FRAME_COUNT;
                    }, 2400);
                } finally {
                    context.runOnClient(client -> active = null);
                }
                if (capture.unpresented != 0) {
                    throw new AssertionError("Ocean sweep lost RT presentation on " + capture.unpresented + " frames");
                }
                if (capture.invalidCameraMedium != 0) {
                    throw new AssertionError("Ocean sweep camera left water on " + capture.invalidCameraMedium + " frames");
                }
                if (capture.invalidPose != 0 || capture.invalidProjection != 0) {
                    throw new AssertionError("Ocean sweep camera lock failed: pose=" + capture.invalidPose
                            + ", projection=" + capture.invalidProjection);
                }
                if (capture.sectionCrossings != 1) {
                    throw new AssertionError("Ocean sweep expected one section crossing, saw " + capture.sectionCrossings);
                }
                MCVulkanRTClient.LOG.info(
                        "OCEAN_SWEEP_CAPTURE: frames={}, unpresented={}, invalidMedium={}, invalidPose={}, invalidProjection={}, sectionCrossings={}, output={}",
                        capture.frames, capture.unpresented, capture.invalidCameraMedium, capture.invalidPose,
                        capture.invalidProjection, capture.sectionCrossings, output);
            }
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        } finally {
            context.runOnClient(client -> cameraLocked = false);
            AcceptanceBenchmark.disconnectAcceptanceWorld(context);
        }
    }

    private static void prepareWorld(ClientGameTestContext context) {
        MinecraftServer server = context.computeOnClient(Minecraft::getSingleplayerServer);
        var setup = server.submit(() -> {
            var player = server.getPlayerList().getPlayers().getFirst();
            player.teleportTo(server.overworld(), X, EYE_Y - player.getEyeHeight(), START_Z,
                    Set.of(), YAW, PITCH, true);
            var commands = server.getCommands();
            var source = server.createCommandSourceStack();
            commands.performPrefixedCommand(source, "time set noon");
            commands.performPrefixedCommand(source, "weather clear");
            server.getGameRules().set(GameRules.ADVANCE_TIME, false, server);
            server.getGameRules().set(GameRules.ADVANCE_WEATHER, false, server);
        });
        context.waitFor(client -> setup.isDone(), 120);
        setup.join();
    }

    private static void requireNoFallback() {
        if (RenderStatus.current().mode() == RenderStatus.Mode.FALLBACK) {
            throw new AssertionError("Ocean sweep lost RT");
        }
    }

    /** Applied after entity interpolation and before Minecraft calculates camera projection and culling. */
    public static Vec3 lockedCameraPosition() {
        if (!cameraLocked) return null;
        Capture capture = active;
        return new Vec3(X, EYE_Y, expectedZ(capture == null ? 0 : capture.frames));
    }

    private static double expectedZ(int frame) {
        if (frame < STILL_FRAMES) return START_Z;
        if (frame >= STILL_FRAMES + MOVE_FRAMES) return END_Z;
        double progress = (frame - STILL_FRAMES) / (MOVE_FRAMES - 1.0);
        return START_Z + (END_Z - START_Z) * progress;
    }

    private static void verifyRoute(Minecraft client) {
        for (int z = (int) Math.floor(START_Z); z <= (int) Math.floor(END_Z); z++) {
            BlockPos block = BlockPos.containing(X, EYE_Y, z);
            var fluid = client.level.getFluidState(block);
            if (!fluid.is(FluidTags.WATER) || EYE_Y >= block.getY() + fluid.getHeight(client.level, block)) {
                throw new AssertionError("Ocean sweep route intersects non-water at " + block);
            }
        }
    }

    /** Called after the complete world render so both camera-medium and presentation state match this image. */
    public static void captureWorld() {
        Capture capture = active;
        if (capture == null || capture.frames >= FRAME_COUNT) return;
        requireNoFallback();

        Minecraft client = Minecraft.getInstance();
        Camera camera = client.gameRenderer.mainCamera();
        CameraFrame cameraFrame = TerrainBridge.cameraFrame();
        if (cameraFrame == null) throw new AssertionError("Ocean sweep camera frame was not published");

        var position = camera.position();
        var eyeBlock = BlockPos.containing(position);
        int sectionZ = SectionPos.blockToSectionCoord(eyeBlock.getZ());
        var eyeFluid = client.level.getFluidState(eyeBlock);
        FogType medium = camera.getFluidInCamera();
        double fluidSurfaceY = eyeBlock.getY() + eyeFluid.getHeight(client.level, eyeBlock);
        boolean inWater = medium == FogType.WATER
                && eyeFluid.is(FluidTags.WATER)
                && position.y < fluidSurfaceY;
        if (!inWater) capture.invalidCameraMedium++;

        double expectedZ = expectedZ(capture.frames);
        double[] cameraToWorld = cameraFrame.cameraToWorld();
        if (Math.abs(position.x - X) > POSE_TOLERANCE
                || Math.abs(position.y - EYE_Y) > POSE_TOLERANCE
                || Math.abs(position.z - expectedZ) > POSE_TOLERANCE
                || Math.abs(cameraToWorld[3] - position.x) > POSE_TOLERANCE
                || Math.abs(cameraToWorld[7] - position.y) > POSE_TOLERANCE
                || Math.abs(cameraToWorld[11] - position.z) > POSE_TOLERANCE
                || Math.abs(camera.yRot() - YAW) > 1.0e-4
                || Math.abs(camera.xRot() - PITCH) > 1.0e-4
                || cameraFrame.sequence <= capture.lastSequence) {
            capture.invalidPose++;
        }
        capture.lastSequence = cameraFrame.sequence;
        double[] projection = cameraFrame.projection();
        if (capture.referenceProjection == null) {
            capture.referenceProjection = projection;
        } else if (!sameProjection(capture.referenceProjection, projection)) {
            capture.invalidProjection++;
        }
        if (capture.lastSectionZ != Integer.MIN_VALUE && capture.lastSectionZ != sectionZ) capture.sectionCrossings++;
        capture.lastSectionZ = sectionZ;

        var target = client.gameRenderer.mainRenderTarget();
        var texture = (GlTexture) target.getColorTexture();
        if (target.width != WIDTH || target.height != HEIGHT) {
            throw new AssertionError("Ocean sweep requires a 2560x1494 framebuffer, saw " + target.width + "x" + target.height);
        }
        int previousPbo = GL11.glGetInteger(GL21.GL_PIXEL_PACK_BUFFER_BINDING);
        GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, 0);
        try {
            for (int i = 0; i < PACK_STATE.length; i++) {
                capture.packState[i] = GL11.glGetInteger(PACK_STATE[i]);
                GL11.glPixelStorei(PACK_STATE[i], i == 0 ? 1 : 0);
            }
            GL45.glGetTextureSubImage(texture.glId(), 0, 0, 0, 0, WIDTH, HEIGHT, 1,
                    GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, capture.pixels.clear());
            int error = GL11.glGetError();
            if (error != GL11.GL_NO_ERROR) {
                throw new IllegalStateException("Ocean sweep framebuffer readback failed: 0x" + Integer.toHexString(error));
            }
        } finally {
            for (int i = 0; i < PACK_STATE.length; i++) GL11.glPixelStorei(PACK_STATE[i], capture.packState[i]);
            GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, previousPbo);
        }

        boolean presented = TerrainBridge.worldPresented();
        if (!presented) capture.unpresented++;
        try {
            while (capture.pixels.hasRemaining()) capture.colors.write(capture.pixels);
            var row = new StringBuilder().append(capture.frames).append(',').append(cameraFrame.sequence)
                    .append(',').append(presented).append(',').append(inWater).append(',').append(medium)
                    .append(',').append(fluidSurfaceY).append(',').append(SectionPos.blockToSectionCoord(eyeBlock.getX()))
                    .append(',').append(SectionPos.blockToSectionCoord(eyeBlock.getY())).append(',').append(sectionZ)
                    .append(',').append(expectedZ).append(',').append(camera.yRot()).append(',').append(camera.xRot())
                    .append(',').append(camera.getFov());
            for (double value : cameraToWorld) row.append(',').append(value);
            for (double value : projection) row.append(',').append(value);
            capture.metadata.write(row.toString());
            capture.metadata.newLine();
            capture.frames++;
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    private static boolean sameProjection(double[] expected, double[] actual) {
        if (expected.length != actual.length) return false;
        for (int i = 0; i < expected.length; i++) {
            if (Math.abs(expected[i] - actual[i]) > PROJECTION_TOLERANCE) return false;
        }
        return true;
    }

    private static final class Capture implements AutoCloseable {
        final FileChannel colors;
        final BufferedWriter metadata;
        final ByteBuffer pixels;
        final int[] packState = new int[PACK_STATE.length];
        int frames;
        int unpresented;
        int invalidCameraMedium;
        int invalidPose;
        int invalidProjection;
        long lastSequence = Long.MIN_VALUE;
        int lastSectionZ = Integer.MIN_VALUE;
        int sectionCrossings;
        double[] referenceProjection;

        Capture(Path output) throws IOException {
            colors = FileChannel.open(output.resolve("ocean-2560x1494.rgba"),
                    StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
            try {
                metadata = Files.newBufferedWriter(output.resolve("ocean-camera.csv"), StandardCharsets.UTF_8,
                        StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
            } catch (IOException failure) {
                colors.close();
                throw failure;
            }
            pixels = MemoryUtil.memAlloc(WIDTH * HEIGHT * 4);
            try {
                metadata.write("frame,sequence,presented,cameraInWater,medium,fluidSurfaceY,sectionX,sectionY,sectionZ,expectedZ,yaw,pitch,fov");
                for (int i = 0; i < 16; i++) metadata.write(",cameraToWorld" + i);
                for (int i = 0; i < 16; i++) metadata.write(",projection" + i);
                metadata.newLine();
            } catch (IOException failure) {
                close();
                throw failure;
            }
        }

        @Override public void close() throws IOException {
            try (colors; metadata) {
                MemoryUtil.memFree(pixels);
            }
        }
    }
}
