package top.ceroxe.mcvulkanrt.benchmark;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.Locale;
import javax.imageio.ImageIO;
import org.lwjgl.system.MemoryStack;
import top.ceroxe.mcvulkanrt.MCVulkanRTClient;
import static org.lwjgl.opengl.GL45C.*;

/** One frame per comparison state, along the rain scene's reflected marker. */
public final class ReflectionTrace {
    private record Point(String name, int x, int y) {
        int screenX(int width) { return x * width / 2560; }
        int screenY(int height) { return y * height / 1600; }
    }

    private static final Point[] POINTS = {
        new Point("iron-red", 1150, 700), new Point("iron-white", 1240, 700),
        new Point("stone-red", 1320, 700), new Point("stone-white", 1290, 740),
        new Point("grass", 2050, 745)
    };
    private static String pending;
    private static String composing;

    private ReflectionTrace() {}

    public static void arm(String state) { pending = state; }
    public static boolean captured() { return pending == null && composing == null; }

    public static void transfer(int imported, int copy, int width, int height) {
        if (pending == null) return;
        sample(pending, "shared", imported, width, height, true);
        sample(pending, "copied", copy, width, height, true);
    }

    public static void before(int color, int width, int height) {
        if (pending == null) return;
        composing = pending;
        pending = null;
        sample(composing, "before-composite", color, width, height, false);
    }

    public static void after(int color, int width, int height) {
        if (composing == null) return;
        sample(composing, "after-composite", color, width, height, false);
        composing = null;
    }

    public static void screenshot(String state, Path screenshot, Path output) {
        try {
            Files.createDirectories(output);
            Files.copy(screenshot, output.resolve("reflection-" + state + ".png"), StandardCopyOption.REPLACE_EXISTING);
            var image = ImageIO.read(screenshot.toFile());
            for (var point : POINTS) {
                int rgb = image.getRGB(point.screenX(image.getWidth()), point.screenY(image.getHeight()));
                MCVulkanRTClient.LOG.info("REFLECTION_TRACE state={} stage=screenshot point={} rgb8={},{},{}",
                        state, point.name(), (rgb >> 16) & 255, (rgb >> 8) & 255, rgb & 255);
            }
        } catch (IOException failure) {
            throw new IllegalStateException("Could not save reflection trace screenshot", failure);
        }
    }

    private static void sample(String state, String stage, int texture, int width, int height, boolean topDown) {
        try (var stack = MemoryStack.stackPush()) {
            var value = stack.mallocFloat(4);
            int[] pack = {GL_PACK_ALIGNMENT, GL_PACK_ROW_LENGTH, GL_PACK_SKIP_ROWS, GL_PACK_SKIP_PIXELS,
                    GL_PACK_IMAGE_HEIGHT, GL_PACK_SKIP_IMAGES};
            int[] previous = Arrays.stream(pack).map(p -> glGetInteger(p)).toArray();
            try {
                for (int i = 0; i < pack.length; i++) glPixelStorei(pack[i], i == 0 ? 1 : 0);
                for (var point : POINTS) {
                    int row = point.screenY(height);
                    glGetTextureSubImage(texture, 0, point.screenX(width), topDown ? row : height - 1 - row,
                            0, 1, 1, 1, GL_RGBA, GL_FLOAT, value);
                    MCVulkanRTClient.LOG.info("REFLECTION_TRACE state={} stage={} point={} rgba={}", state, stage,
                            point.name(), String.format(Locale.ROOT, "%.5f,%.5f,%.5f,%.5f",
                                    value.get(0), value.get(1), value.get(2), value.get(3)));
                }
                int error = glGetError();
                if (error != GL_NO_ERROR) throw new IllegalStateException("Reflection readback failed: GL error " + error);
            } finally {
                for (int i = 0; i < pack.length; i++) glPixelStorei(pack[i], previous[i]);
            }
        }
    }
}
