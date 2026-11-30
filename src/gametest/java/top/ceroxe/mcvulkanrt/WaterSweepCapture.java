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
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL21;
import org.lwjgl.opengl.GL45;
import org.lwjgl.system.MemoryUtil;
import top.ceroxe.mcvulkanrt.bridge.CameraFrame;
import top.ceroxe.mcvulkanrt.bridge.TerrainBridge;
import top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming;
import top.ceroxe.mcvulkanrt.renderer.TerrainRenderer;

/** RGBA8 rows in GL order, with frame-aligned camera matrices for offline reprojection. */
final class WaterSweepCapture implements AutoCloseable {
    private final FileChannel colors;
    private final BufferedWriter metadata;
    private final int width, height;
    private final ByteBuffer pixels;
    private final long[] finishTimes;
    private final TimingScene[] timingScenes;
    private int frames, crossings, previousSection;
    private long previousSequence;
    private double[] fixedProjection;
    private final WaterSweepResidency.Scene scene = new WaterSweepResidency.Scene();

    private record TimingScene(long cameraSequence, long sceneSequence, int terrainSections, int opticalSections,
                               long tracedFrames, long reusedFrames) {}

    WaterSweepCapture(Path output, String route, int width, int height, boolean timingOnly) throws IOException {
        this.width = width;
        this.height = height;
        int bytes = Math.multiplyExact(Math.multiplyExact(width, height), 4);
        String prefix = route + "-" + width + "x" + height;
        finishTimes = timingOnly ? new long[WaterSweepGameTest.FRAME_COUNT] : null;
        timingScenes = timingOnly && ComponentTiming.ENABLED ? new TimingScene[WaterSweepGameTest.FRAME_COUNT] : null;
        colors = timingOnly ? null : FileChannel.open(output.resolve(prefix + ".rgba"),
                StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
        try {
            metadata = Files.newBufferedWriter(output.resolve(prefix + (timingOnly ? "-timing.csv" : "-camera.csv")),
                    StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
        } catch (IOException failure) {
            if (colors != null) try { colors.close(); } catch (IOException close) { failure.addSuppressed(close); }
            throw failure;
        }
        pixels = timingOnly ? null : MemoryUtil.memAlloc(bytes);
        if (timingOnly) return;
        try {
            var header = new StringBuilder("frame,sequence,sectionZ,yaw,pitch");
            for (int i = 0; i < 16; i++) header.append(",cameraToWorld").append(i);
            for (int i = 0; i < 16; i++) header.append(",projection").append(i);
            header.append(",localReceivers,opticalSections");
            metadata.write(header.toString());
            metadata.newLine();
        } catch (IOException failure) {
            try { close(); } catch (IOException close) { failure.addSuppressed(close); }
            throw failure;
        }
    }

    int frames() { return frames; }

    void frame(CameraFrame view, GlTexture texture, int section, float yaw, float pitch) {
        if (finishTimes != null) {
            finishTimes[frames] = System.nanoTime();
            if (timingScenes != null) {
                long interval = frames == 0 ? 0 : finishTimes[frames] - finishTimes[frames - 1];
                var terrain = TerrainBridge.snapshot();
                timingScenes[frames] = new TimingScene(view.sequence, terrain.sequence(), terrain.sections().size(),
                        terrain.optics().resident().size(), TerrainRenderer.tracedFrames(), TerrainRenderer.reusedFrames());
                ComponentTiming.traceFrame(interval, yaw, pitch);
            }
        }
        if (view.width != width || view.height != height) {
            throw new AssertionError("Water sweep expected " + width + "x" + height + ", got " + view.width + "x" + view.height);
        }
        var projection = view.projection();
        if (frames == 0) {
            fixedProjection = projection;
        } else {
            if (view.sequence != previousSequence + 1) {
                throw new AssertionError("Water sweep lost a camera sequence: " + previousSequence + " -> " + view.sequence);
            }
            for (int i = 0; i < projection.length; i++) {
                if (Math.abs(projection[i] - fixedProjection[i]) > 1e-6) {
                    throw new AssertionError("Water sweep projection changed at frame " + frames);
                }
            }
            if (section != previousSection) crossings++;
        }

        if (finishTimes == null) recordColors(view, texture, section, yaw, pitch, projection);
        previousSequence = view.sequence;
        previousSection = section;
        frames++;
    }

    private void recordColors(CameraFrame view, GlTexture texture, int section, float yaw, float pitch, double[] projection) {
        int previousPbo = GL11.glGetInteger(GL21.GL_PIXEL_PACK_BUFFER_BINDING);
        GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, 0);
        try (var pack = new ReadbackPack()) {
            GL45.glGetTextureSubImage(texture.glId(), 0, 0, 0, 0, width, height, 1, GL11.GL_RGBA,
                    GL11.GL_UNSIGNED_BYTE, pixels.clear());
            int error = GL11.glGetError();
            if (error != GL11.GL_NO_ERROR) throw new IllegalStateException("Water sweep readback: 0x" + Integer.toHexString(error));
        } finally {
            GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, previousPbo);
        }

        try {
            while (pixels.hasRemaining()) colors.write(pixels);
            var row = new StringBuilder().append(frames).append(',').append(view.sequence).append(',')
                    .append(section).append(',').append(yaw).append(',').append(pitch);
            for (double value : view.cameraToWorld()) row.append(',').append(value);
            for (double value : projection) row.append(',').append(value);
            row.append(',').append(scene.sample(top.ceroxe.mcvulkanrt.bridge.TerrainBridge.snapshot(), view));
            metadata.write(row.toString());
            metadata.newLine();
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    void verifyComplete(int expectedCrossings) throws IOException {
        long bytes = colors == null ? 0 : colors.size();
        if (frames != WaterSweepGameTest.FRAME_COUNT || crossings != expectedCrossings
                || (colors != null && bytes != (long) width * height * 4 * frames)) {
            throw new AssertionError("Incomplete water sweep: frames=" + frames + ", crossings=" + crossings + ", bytes=" + bytes);
        }
        if (finishTimes != null) {
            metadata.write("frame,intervalNs");
            if (timingScenes != null)
                metadata.write(",cameraSequence,sceneSequence,terrainSections,opticalSections,tracedFrames,reusedFrames");
            metadata.newLine();
            for (int frame = 1; frame < frames; frame++) {
                metadata.write(frame + "," + (finishTimes[frame] - finishTimes[frame - 1]));
                if (timingScenes != null) {
                    var sample = timingScenes[frame];
                    metadata.write("," + sample.cameraSequence() + "," + sample.sceneSequence() + ","
                            + sample.terrainSections() + "," + sample.opticalSections() + ","
                            + sample.tracedFrames() + "," + sample.reusedFrames());
                }
                metadata.newLine();
            }
        }
    }

    @Override public void close() throws IOException {
        try (colors; metadata) {
            MemoryUtil.memFree(pixels);
        }
    }
}
