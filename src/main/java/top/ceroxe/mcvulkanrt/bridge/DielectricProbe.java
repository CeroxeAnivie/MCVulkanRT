package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.opengl.GlTexture;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.textures.GpuTextureView;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import javax.imageio.ImageIO;
import org.joml.Matrix4d;
import org.joml.Vector4d;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL21;
import org.lwjgl.opengl.GL45;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import top.ceroxe.mcvulkanrt.MCVulkanRTClient;

/** Debug-only readback of the bridge probe's texel and its Minecraft destination. */
final class DielectricProbe {
    private static final String ENV = "RTR_DIELECTRIC_PROBE";
    private static final int MAX_READBACKS_PER_POSE = 4;
    private static final String STAGE_OUTPUT = System.getProperty("mcvulkanrt.dielectricStageOutput");
    private static final String STAGE_PHASE = System.getProperty("mcvulkanrt.dielectricStagePhase", "sweep-14");
    private static final Motion MOTION = Motion.fromEnvironment();
    private static final Config CONFIG = Config.fromEnvironment();
    static final boolean ENABLED = MOTION != null || CONFIG != null;
    static final boolean TRACKS_MOTION = MOTION != null;
    private static String motionPhase;
    private static long lastMotionCamera = Long.MIN_VALUE;
    private static int motionFrames;
    private static int poseFrames;
    private static boolean recorded;
    private static Completion completion;

    record Completion(long sequence, boolean readbackOk, Float coverage, float[] finalRgba, LiquidTransfer liquid) {}
    record LiquidTransfer(int pixels, int attenuated, int mismatched, double maxError) {}

    private record Motion(double x, double y, double z, long firstSequence, int count) {
        static Motion fromEnvironment() {
            String value = System.getenv("RTR_DIELECTRIC_PROBE_MOTION");
            if (value == null || value.isBlank()) return null;
            try {
                String[] fields = value.split(",", -1);
                if (fields.length != 5) throw new IllegalArgumentException();
                double x = Double.parseDouble(fields[0]), y = Double.parseDouble(fields[1]), z = Double.parseDouble(fields[2]);
                long start = Long.parseUnsignedLong(fields[3]);
                int count = Integer.parseInt(fields[4]);
                if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z) || count < 1 || count > 64)
                    throw new IllegalArgumentException();
                return new Motion(x, y, z, start, count);
            } catch (IllegalArgumentException invalid) {
                MCVulkanRTClient.LOG.warn("Ignoring RTR_DIELECTRIC_PROBE_MOTION: expected x,y,z,firstSequence,count (1..64 native frames)");
                return null;
            }
        }

        Config project(CameraFrame camera) {
            var view = matrix(camera.cameraToWorld()).invert().transform(new Vector4d(x, y, z, 1));
            var clip = matrix(camera.projection()).transform(view);
            double u = .5 + .5 * clip.x / clip.w, v = .5 - .5 * clip.y / clip.w;
            return clip.w > 0 && u >= 0 && u < 1 && v >= 0 && v < 1 ? new Config(u, v, firstSequence) : null;
        }

        private static Matrix4d matrix(double[] rows) {
            return new Matrix4d().set(rows).transpose();
        }
    }

    private record Config(double u, double v, long firstSequence) {
        static Config fromEnvironment() {
            String value = System.getenv(ENV);
            if (value == null || value.isBlank()) return null;
            try {
                String[] fields = value.split(",", -1);
                if (fields.length != 3 || !isDecimal(fields[0]) || !isDecimal(fields[1]) || !fields[2].matches("[0-9]+"))
                    throw new IllegalArgumentException();
                double u = Double.parseDouble(fields[0]), v = Double.parseDouble(fields[1]);
                long firstSequence = Long.parseUnsignedLong(fields[2]);
                if (!(u >= 0 && u < 1 && v >= 0 && v < 1)) throw new IllegalArgumentException();
                return new Config(u, v, firstSequence);
            } catch (IllegalArgumentException invalid) {
                MCVulkanRTClient.LOG.warn("Ignoring {}: expected top-left u,v in [0,1) and a nonnegative first frame sequence", ENV);
                return null;
            }
        }

        private static boolean isDecimal(String field) {
            return field.matches("-?(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)(?:[eE][+-]?[0-9]+)?");
        }
    }

    private record Pixel(int x, int y) {
        static Pixel fromUv(Config uv, int width, int height) {
            return new Pixel(Math.min(width - 1, (int) (uv.u * width)), Math.min(height - 1, (int) (uv.v * height)));
        }

        @Override public String toString() { return x + "," + y; }
    }

    private final long sequence;
    private final CameraFrame camera;
    private final String phase;
    private final Pixel signalPixel, nativePixel;
    private final int nativeGlY;
    private final Path stageOutput;
    private boolean resolvedPass;
    private boolean submergedPass;
    private LiquidTransfer liquidTransfer;
    private boolean readbackOk = true;
    private Float coverage;
    private float[] finalRgba;

    static DielectricProbe start(long sequence, long sceneRevision, CameraFrame camera, GpuTextureView signal, GpuTextureView refinement) {
        if (MOTION != null) return motion(sequence, sceneRevision, camera, signal, refinement);
        if (CONFIG == null || recorded || Long.compareUnsigned(sequence, CONFIG.firstSequence) < 0) return null;
        recorded = true;
        return new DielectricProbe(sequence, sceneRevision, camera, signal, refinement, CONFIG, "parked");
    }

    static void motionPhase(String phase) {
        motionPhase = phase;
        poseFrames = 0;
    }
    static int motionFrames() { return motionFrames; }

    static DielectricProbe missingSignal(CameraFrame camera) {
        return MOTION == null ? null : motion(0, 0, camera, null, null);
    }

    private static DielectricProbe motion(long sequence, long sceneRevision, CameraFrame camera, GpuTextureView signal, GpuTextureView refinement) {
        if (motionPhase == null || camera == null || lastMotionCamera == camera.sequence || poseFrames >= MAX_READBACKS_PER_POSE)
            return null;
        var uv = MOTION.project(camera);
        if (uv == null) return null;
        lastMotionCamera = camera.sequence;
        return new DielectricProbe(sequence, sceneRevision, camera, signal, refinement, uv, motionPhase);
    }

    boolean matches(CameraFrame current) { return camera == current; }
    boolean capturesImages() { return stageOutput != null; }

    static Completion completion() { return completion; }

    private DielectricProbe(long sequence, long sceneRevision, CameraFrame camera, GpuTextureView signal,
            GpuTextureView refinement, Config uv, String phase) {
        this.sequence = sequence;
        this.camera = camera;
        this.phase = phase;
        stageOutput = STAGE_OUTPUT != null && phase.equals(STAGE_PHASE) && poseFrames == 0
                ? Path.of(STAGE_OUTPUT).resolve(Long.toUnsignedString(sequence)) : null;
        nativePixel = Pixel.fromUv(uv, camera.width, camera.height);
        nativeGlY = camera.height - 1 - nativePixel.y;
        if (signal == null) {
            signalPixel = null;
            MCVulkanRTClient.LOG.info("MC_DIELECTRIC_PROBE stage=no-signal cameraSequence={} phase={} uv={},{} nativePixelTopLeft={}",
                    camera.sequence, phase, uv.u, uv.v, nativePixel);
            return;
        }
        int width = signal.getWidth(0), height = signal.getHeight(0);
        signalPixel = Pixel.fromUv(uv, width, height);
        // Interface reconstruction uses the actual native pixel center; it need not
        // coincide with the UV sent to the trace. The signal's GL rows are top-first.
        double sx = (nativePixel.x + .5) * width / camera.width;
        double sy = (nativePixel.y + .5) * height / camera.height;
        MCVulkanRTClient.LOG.info("MC_DIELECTRIC_PROBE stage=coordinates sequence={} revision={} firstSequence={} cameraSequence={} phase={} uv={},{} "
                + "signalExtent={}x{} signalPixelTopLeft={} nativeExtent={}x{} nativePixelTopLeft={} nativePixelGL={},{} "
                + "nativeNearestSignal={},{} nativeBilinearBase={},{} nativeSignalCenter={},{}",
                sequence, sceneRevision, Long.toUnsignedString(uv.firstSequence), camera.sequence,
                phase, uv.u, uv.v, width, height, signalPixel,
                camera.width, camera.height, nativePixel, nativePixel.x, nativeGlY, (int) sx, (int) sy,
                (int) Math.floor(sx - .5), (int) Math.floor(sy - .5), sx, sy);
        MCVulkanRTClient.LOG.info("MC_DIELECTRIC_PROBE stage=camera sequence={} cameraSequence={} cameraToWorldRowMajor={} clipFromViewForwardZRowMajor={}",
                sequence, camera.sequence, Arrays.toString(camera.cameraToWorld()), Arrays.toString(camera.projection()));
        capture("loaded", () -> loaded(signal.texture(), width, height));
        if (refinement != null)
            capture("refinement", () -> refinement(refinement.texture(), width, height, (int) sx, (int) sy));
        lightingPlane("dielectric-coarse-signal", signal.texture(), false);
    }

    private void refinement(GpuTexture atlas, int width, int height, int cellX, int cellY) {
        int cell = cellY * width + cellX;
        float pointer = atlasTexel(atlas, width, cell / 4)[cell % 4];
        int strideX = Math.ceilDiv(camera.width, width), strideY = Math.ceilDiv(camera.height, height);
        int header = Math.ceilDiv(width * height, 4), stride = strideX * strideY;
        float[] sample = null;
        if (pointer != 0) {
            int job = (int) pointer - 1;
            if (pointer != job + 1 || job < 0 || job >= (width * height - header) / stride)
                throw new IllegalStateException("Invalid dielectric refinement pointer: " + pointer);
            int baseX = (2 * cellX * camera.width + width - 1) / (2 * width);
            int baseY = (2 * cellY * camera.height + height - 1) / (2 * height);
            int sampleIndex = header + job * stride + (nativePixel.y - baseY) * strideX + nativePixel.x - baseX;
            sample = atlasTexel(atlas, width, sampleIndex);
        }
        MCVulkanRTClient.LOG.info("MC_DIELECTRIC_PROBE stage=refinement sequence={} cameraSequence={} phase={} nativePixelTopLeft={} coarseCell={},{} pointer={} linearRgbSignedHitDistance={}",
                sequence, camera.sequence, phase, nativePixel, cellX, cellY, pointer, Arrays.toString(sample));
    }

    private static float[] atlasTexel(GpuTexture atlas, int width, int index) {
        return read(atlas, index % width, index / width, 1, 1, GL11.GL_RGBA, 4);
    }

    private void loaded(GpuTexture signal, int width, int height) {
        int x0 = Math.max(0, signalPixel.x - 1), y0 = Math.max(0, signalPixel.y - 1);
        int x1 = Math.min(width, signalPixel.x + 2), y1 = Math.min(height, signalPixel.y + 2);
        int columns = x1 - x0;
        var values = read(signal, x0, y0, columns, y1 - y0, GL11.GL_RGBA, 4);
        var neighborhood = new ArrayList<String>();
        for (int y = y0; y < y1; y++) {
            for (int x = x0; x < x1; x++) {
                int offset = ((y - y0) * columns + x - x0) * 4;
                neighborhood.add(x + "," + y + ":" + Arrays.toString(Arrays.copyOfRange(values, offset, offset + 4)));
            }
        }
        int selected = ((signalPixel.y - y0) * columns + signalPixel.x - x0) * 4;
        MCVulkanRTClient.LOG.info("MC_DIELECTRIC_PROBE stage=loaded sequence={} cameraSequence={} signalPixelTopLeft={} linearRgbSignedHitDistance={} neighborhood={}",
                sequence, camera.sequence, signalPixel, Arrays.toString(Arrays.copyOfRange(values, selected, selected + 4)), neighborhood);
    }

    void interfaceBefore(RenderTarget target, String layer) {
        framebuffer("interface-before", layer, target, null);
    }

    void interfaceAfter(RenderTarget target, String layer, GpuTextureView coverage) {
        resolvedPass = coverage != null;
        framebuffer("interface-after", layer, target, coverage);
    }

    void submerged(RenderTarget target, boolean after, boolean fallback) {
        submergedPass |= after;
        framebuffer(after ? "submerged-after" : "submerged-before", fallback ? "main+legacy-fallback" : "main", target, null);
    }

    void liquidTransfer(RenderTarget target, GpuTexture opaque, GpuTexture optical, GpuTexture lightmap,
                        int lightIndex, float scale, float red, float green, float blue) {
        capture("liquid-transfer", () -> {
            float[] source = {red, green, blue};
            float[] light = lightIndex < 0 ? new float[]{1,1,1} :
                    read(lightmap, lightIndex % 16, lightIndex / 16, 1, 1, GL11.GL_RGBA, 4);
            for (int c = 0; c < 3; c++) source[c] = (float) Math.pow(Math.max(0, source[c] * light[c]), 2.2);
            int pixels = 0, attenuated = 0, mismatched = 0;
            double maxError = 0;
            // Include the tracked point and neighboring screen regions, not just one
            // texel or an average that can hide holes beside fine cutout geometry.
            for (int dy = -1; dy <= 1; dy++) for (int dx = -1; dx <= 1; dx++) {
                int w = Math.min(17, target.width), h = Math.min(17, target.height);
                int x = Math.clamp(nativePixel.x + dx * target.width / 8 - w / 2, 0, target.width - w);
                int y = Math.clamp(nativeGlY + dy * target.height / 8 - h / 2, 0, target.height - h);
                float[] before = read(opaque, x, y, w, h, GL11.GL_RGBA, 4);
                float[] extinction = read(optical, x, y, w, h, GL11.GL_RGBA, 4);
                float[] after = read(target.getColorTexture(), x, y, w, h, GL11.GL_RGBA, 4);
                for (int i = 0; i < before.length; i += 4) {
                    boolean water = Math.max(extinction[i], Math.max(extinction[i+1], extinction[i+2])) >= 1e-5f;
                    double error = 0;
                    for (int c = 0; c < 3; c++) {
                        double expected = before[i+c];
                        if (water) {
                            double t = Math.exp(-Math.min(Math.max(0, extinction[i+c]) * scale, 80));
                            expected = Math.pow(Math.pow(expected, 2.2) * t + source[c] * (1 - t), 1 / 2.2);
                        }
                        error = Math.max(error, Math.abs(after[i+c] - Math.clamp(expected, 0, 1)));
                    }
                    if (water) attenuated++;
                    if (!(error <= 2.0 / 255)) mismatched++;
                    maxError = Math.max(maxError, error);
                    pixels++;
                }
            }
            liquidTransfer = new LiquidTransfer(pixels, attenuated, mismatched, maxError);
            MCVulkanRTClient.LOG.info("MC_DIELECTRIC_PROBE stage=liquid-transfer sequence={} cameraSequence={} phase={} {}",
                    sequence, camera.sequence, phase, liquidTransfer);
        });
    }

    void finish(RenderTarget target) {
        image("09-world-final", target.getColorTexture());
        framebuffer("world-final", "main", target, null);
        MCVulkanRTClient.LOG.info("MC_DIELECTRIC_PROBE stage=complete sequence={} cameraSequence={} phase={} interfacePass={} submergedPass={} readbackOk={}",
                sequence, camera.sequence, phase, resolvedPass, submergedPass, readbackOk);
        completion = new Completion(sequence, readbackOk, coverage, finalRgba, liquidTransfer);
        if (MOTION != null) { motionFrames++; poseFrames++; }
    }

    void image(String stage, GpuTexture source) {
        if (stageOutput == null) return;
        capture(stage, () -> {
            if (!(source instanceof GlTexture texture)) throw new IllegalStateException("stage capture requires OpenGL");
            int width = source.getWidth(0), height = source.getHeight(0);
            var pixels = MemoryUtil.memAllocInt(Math.multiplyExact(width, height));
            try {
                GL45.glGetTextureSubImage(texture.glId(), 0, 0, 0, 0, width, height, 1,
                        GL12.GL_BGRA, GL12.GL_UNSIGNED_INT_8_8_8_8_REV, pixels);
                int error = GL11.glGetError();
                if (error != GL11.GL_NO_ERROR) throw new IllegalStateException("stage readback error 0x" + Integer.toHexString(error));
                var image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
                int[] row = new int[width];
                for (int y = 0; y < height; y++) {
                    pixels.get((height - 1 - y) * width, row);
                    image.setRGB(0, y, width, 1, row, 0, width);
                }
                Files.createDirectories(stageOutput);
                ImageIO.write(image, "png", stageOutput.resolve(stage + ".png").toFile());
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            } finally {
                MemoryUtil.memFree(pixels);
            }
        });
    }

    // Debug-only exact values; PNG clips HDR gains and cannot represent reverse depth.
    // Layout: little-endian width, height, component count, then float32 GL rows.
    void lightingPlane(String stage, GpuTexture source, boolean depth) {
        if (stageOutput == null) return;
        capture(stage, () -> {
            if (!(source instanceof GlTexture texture)) throw new IllegalStateException("stage capture requires OpenGL");
            int width = source.getWidth(0), height = source.getHeight(0), channels = depth ? 1 : 4;
            int bytes = Math.multiplyExact(Math.multiplyExact(width, height), channels * Float.BYTES);
            int header = 3 * Integer.BYTES;
            ByteBuffer raw = MemoryUtil.memAlloc(header + bytes).order(ByteOrder.LITTLE_ENDIAN);
            try {
                raw.putInt(width).putInt(height).putInt(channels);
                GL45.glGetTextureSubImage(texture.glId(), 0, 0, 0, 0, width, height, 1,
                        depth ? GL11.GL_DEPTH_COMPONENT : GL11.GL_RGBA, GL11.GL_FLOAT, raw);
                int error = GL11.glGetError();
                if (error != GL11.GL_NO_ERROR) throw new IllegalStateException("stage readback error 0x" + Integer.toHexString(error));
                Files.createDirectories(stageOutput);
                try (var file = java.nio.channels.FileChannel.open(stageOutput.resolve(stage + ".f32"),
                        java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.TRUNCATE_EXISTING,
                        java.nio.file.StandardOpenOption.WRITE)) {
                    raw.rewind();
                    while (raw.hasRemaining()) file.write(raw);
                }
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            } finally {
                MemoryUtil.memFree(raw);
            }
        });
    }

    private void framebuffer(String stage, String layer, RenderTarget target, GpuTextureView coverage) {
        capture(stage, () -> {
            if (target.width != camera.width || target.height != camera.height)
                throw new IllegalStateException("target extent " + target.width + "x" + target.height + " differs from camera");
            int x = nativePixel.x;
            float[] color = read(target.getColorTexture(), x, nativeGlY, 1, 1, GL11.GL_RGBA, 4);
            if (stage.equals("world-final")) finalRgba = color;
            GpuTexture depth = target.getDepthTexture();
            Float reverseDepth = depth == null ? null : read(depth, x, nativeGlY, 1, 1, GL11.GL_DEPTH_COMPONENT, 1)[0];
            Float covered = coverage == null ? null : read(coverage.texture(), x, nativeGlY, 1, 1, GL11.GL_RED, 1)[0];
            if (coverage != null) this.coverage = covered;
            MCVulkanRTClient.LOG.info("MC_DIELECTRIC_PROBE stage={} sequence={} cameraSequence={} layer={} nativePixelTopLeft={} "
                    + "framebufferRgba={} reverseDepth={} coverage={}", stage, sequence, camera.sequence, layer, nativePixel,
                    Arrays.toString(color), reverseDepth, covered);
        });
    }

    private void capture(String stage, Runnable operation) {
        try (var ignored = new PackState()) {
            operation.run();
        } catch (RuntimeException failure) {
            readbackOk = false;
            MCVulkanRTClient.LOG.warn("MC_DIELECTRIC_PROBE stage={} sequence={} cameraSequence={} readbackError={}",
                    stage, sequence, camera.sequence, failure.toString());
        }
    }

    private static float[] read(GpuTexture source, int x, int y, int width, int height, int format, int channels) {
        if (!(source instanceof GlTexture texture)) throw new IllegalStateException("readback requires an OpenGL texture");
        var result = new float[width * height * channels];
        try (var stack = MemoryStack.stackPush()) {
            var values = stack.mallocFloat(result.length);
            GL45.glGetTextureSubImage(texture.glId(), 0, x, y, 0, width, height, 1, format, GL11.GL_FLOAT, values);
            int error = GL11.glGetError();
            if (error != GL11.GL_NO_ERROR) throw new IllegalStateException("OpenGL readback error 0x" + Integer.toHexString(error));
            values.get(result);
        }
        return result;
    }

    private static final class PackState implements AutoCloseable {
        private static final int[] NAMES = {GL11.GL_PACK_ALIGNMENT, GL11.GL_PACK_ROW_LENGTH, GL11.GL_PACK_SKIP_ROWS,
                GL11.GL_PACK_SKIP_PIXELS, GL12.GL_PACK_IMAGE_HEIGHT, GL12.GL_PACK_SKIP_IMAGES, GL11.GL_PACK_SWAP_BYTES};
        private final int packBuffer = GL11.glGetInteger(GL21.GL_PIXEL_PACK_BUFFER_BINDING);
        private final int[] saved = new int[NAMES.length];

        PackState() {
            GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, 0);
            for (int i = 0; i < NAMES.length; i++) {
                saved[i] = GL11.glGetInteger(NAMES[i]);
                GL11.glPixelStorei(NAMES[i], i == 0 ? 1 : 0);
            }
        }

        @Override public void close() {
            for (int i = 0; i < NAMES.length; i++) GL11.glPixelStorei(NAMES[i], saved[i]);
            GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, packBuffer);
        }
    }
}
