package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.opengl.GlTexture;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.textures.GpuTextureView;
import java.util.ArrayList;
import java.util.Arrays;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL21;
import org.lwjgl.opengl.GL45;
import org.lwjgl.system.MemoryStack;
import top.ceroxe.mcvulkanrt.MCVulkanRTClient;

/** One-shot render-thread readback of the native bridge probe's texel and its Minecraft destination. */
final class DielectricProbe {
    private static final String ENV = "RTR_DIELECTRIC_PROBE";
    private static final Config CONFIG = Config.fromEnvironment();
    static final boolean ENABLED = CONFIG != null;
    private static boolean recorded;
    private static Completion completion;

    record Completion(long sequence, boolean readbackOk) {}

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
    private final Pixel signalPixel, nativePixel;
    private final int nativeGlY;
    private boolean resolvedPass;
    private boolean submergedPass;
    private boolean readbackOk = true;

    static DielectricProbe start(long sequence, long sceneRevision, CameraFrame camera, GpuTextureView signal) {
        if (!ENABLED || recorded || Long.compareUnsigned(sequence, CONFIG.firstSequence) < 0) return null;
        recorded = true;
        return new DielectricProbe(sequence, sceneRevision, camera, signal);
    }

    boolean matches(CameraFrame current) { return camera == current; }

    static Completion completion() { return completion; }

    private DielectricProbe(long sequence, long sceneRevision, CameraFrame camera, GpuTextureView signal) {
        this.sequence = sequence;
        this.camera = camera;
        int width = signal.getWidth(0), height = signal.getHeight(0);
        signalPixel = Pixel.fromUv(CONFIG, width, height);
        nativePixel = Pixel.fromUv(CONFIG, camera.width, camera.height);
        nativeGlY = camera.height - 1 - nativePixel.y;
        // Interface reconstruction uses the actual native pixel center; it need not
        // coincide with the UV sent to the trace. The signal's GL rows are top-first.
        double sx = (nativePixel.x + .5) * width / camera.width;
        double sy = (nativePixel.y + .5) * height / camera.height;
        MCVulkanRTClient.LOG.info("MC_DIELECTRIC_PROBE stage=coordinates sequence={} revision={} firstSequence={} cameraSequence={} uv={},{} "
                + "signalExtent={}x{} signalPixelTopLeft={} nativeExtent={}x{} nativePixelTopLeft={} nativePixelGL={},{} "
                + "nativeNearestSignal={},{} nativeBilinearBase={},{} nativeSignalCenter={},{}",
                sequence, sceneRevision, Long.toUnsignedString(CONFIG.firstSequence), camera.sequence,
                CONFIG.u, CONFIG.v, width, height, signalPixel,
                camera.width, camera.height, nativePixel, nativePixel.x, nativeGlY, (int) sx, (int) sy,
                (int) Math.floor(sx - .5), (int) Math.floor(sy - .5), sx, sy);
        MCVulkanRTClient.LOG.info("MC_DIELECTRIC_PROBE stage=camera sequence={} cameraSequence={} cameraToWorldRowMajor={} clipFromViewForwardZRowMajor={}",
                sequence, camera.sequence, Arrays.toString(camera.cameraToWorld()), Arrays.toString(camera.projection()));
        capture("loaded", () -> loaded(signal.texture(), width, height));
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

    void finish(RenderTarget target) {
        framebuffer("world-final", "main", target, null);
        MCVulkanRTClient.LOG.info("MC_DIELECTRIC_PROBE stage=complete sequence={} cameraSequence={} interfacePass={} submergedPass={} readbackOk={}",
                sequence, camera.sequence, resolvedPass, submergedPass, readbackOk);
        completion = new Completion(sequence, readbackOk);
    }

    private void framebuffer(String stage, String layer, RenderTarget target, GpuTextureView coverage) {
        capture(stage, () -> {
            if (target.width != camera.width || target.height != camera.height)
                throw new IllegalStateException("target extent " + target.width + "x" + target.height + " differs from camera");
            int x = nativePixel.x;
            float[] color = read(target.getColorTexture(), x, nativeGlY, 1, 1, GL11.GL_RGBA, 4);
            GpuTexture depth = target.getDepthTexture();
            Float reverseDepth = depth == null ? null : read(depth, x, nativeGlY, 1, 1, GL11.GL_DEPTH_COMPONENT, 1)[0];
            Float covered = coverage == null ? null : read(coverage.texture(), x, nativeGlY, 1, 1, GL11.GL_RED, 1)[0];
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
