package top.ceroxe.mcvulkanrt;

import com.mojang.blaze3d.opengl.GlTexture;
import java.nio.ByteBuffer;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL45;
import org.lwjgl.system.MemoryStack;
import top.ceroxe.mcvulkanrt.bridge.LiquidMedia;
import top.ceroxe.mcvulkanrt.bridge.TerrainBridge;

/** Reads the MRT attachment written alongside the resolved water color. Render thread only. */
public final class WaterfallCoverage {
    private static final int FRAME_COUNT = 4;
    private static Result reading;
    private static String view;
    private static boolean open, maskPresent;
    private static int worldEnds;
    private static long sequence;
    private static double water, dry;

    record Result(int frames, int badWorldFrames, int missingMasks, double waterMin, double waterMax, double dryMax) {}

    private WaterfallCoverage() {}

    static void begin(String name) {
        view = name;
        open = false; // If armed between world render and present, start with the next whole frame.
        reading = new Result(0, 0, 0, 1, 0, 0);
    }
    static boolean done() { return reading != null && reading.frames == FRAME_COUNT; }
    static Result result() { return reading; }
    static void end() { reading = null; open = false; }

    public static void newDisplayFrame() {
        open = reading != null && !done();
        if (!open) return;
        worldEnds = 0;
        sequence = -1;
        maskPresent = false;
        water = dry = 0;
    }

    public static void worldFinished() {
        if (!open) return;
        worldEnds++;
        var camera = TerrainBridge.cameraFrame();
        sequence = camera == null ? -1 : camera.sequence;
        var coverage = LiquidMedia.dielectricCoverage();
        maskPresent = coverage != null;
        if (coverage != null) {
            if (!(coverage.texture() instanceof GlTexture texture)) throw new AssertionError("Waterfall capture requires OpenGL");
            int width = coverage.getWidth(0);
            int height = coverage.getHeight(0);
            // At 5 blocks and 70-degree FOV, this patch stays inside the central third of a cell.
            int half = Math.max(1, height / 48);
            int size = 2 * half;
            int x = width / 2 - half;
            int y = height / 2 - half;
            int dryX = x + height / 5;
            if (dryX + size > width) throw new AssertionError("Waterfall capture viewport too narrow: " + width + "x" + height);
            try (var pack = new ReadbackPack(); var stack = MemoryStack.stackPush()) {
                var pixels = stack.malloc(size * size);
                water = coveredFraction(texture, x, y, size, pixels);
                dry = coveredFraction(texture, dryX, y, size, pixels);
            }
            int error = GL11.glGetError();
            if (error != GL11.GL_NO_ERROR) throw new AssertionError("Waterfall mask readback GL error: 0x" + Integer.toHexString(error));
        }
    }

    public static void presented() {
        if (!open) return;
        open = false;
        var status = RenderStatus.current();
        if (status.mode() != RenderStatus.Mode.ACTIVE) throw new AssertionError("Waterfall present: " + status);
        var previous = reading;
        reading = new Result(previous.frames + 1, previous.badWorldFrames + (worldEnds == 1 ? 0 : 1),
                previous.missingMasks + (maskPresent ? 0 : 1), Math.min(previous.waterMin, water),
                Math.max(previous.waterMax, water), Math.max(previous.dryMax, dry));
        MCVulkanRTClient.LOG.info("WATERFALL_PRESENT view={} present={} worldEnds={} cameraSequence={} maskPresent={} coverage={} dry={}",
                view, reading.frames, worldEnds, sequence, maskPresent, water, dry);
    }

    private static double coveredFraction(GlTexture texture, int x, int y, int size, ByteBuffer pixels) {
        GL45.glGetTextureSubImage(texture.glId(), 0, x, y, 0, size, size, 1, GL11.GL_RED, GL11.GL_UNSIGNED_BYTE, pixels);
        int covered = 0;
        for (int i = 0; i < pixels.capacity(); i++) if (Byte.toUnsignedInt(pixels.get(i)) >= 128) covered++;
        return (double) covered / pixels.capacity();
    }
}
