package top.ceroxe.mcvulkanrt.integration.capture;

import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.imageio.ImageIO;

/** Deterministic contract test for bounded covered comparison and fail-closed inputs. */
public final class RtMinecraftImageOracleSelfTest {
    private static final int WIDTH = 8;
    private static final int HEIGHT = 8;
    private static final int SKY = 0xffb4cfff;
    private static final int[] TERRAIN = {
        0xff3f9650, 0xff5f9e4a, 0xff9b6b3c, 0xff6d6d6d,
        0xff3f7f42, 0xffb33f32
    };

    private RtMinecraftImageOracleSelfTest() {
    }

    public static void main(String[] args) throws Exception {
        Path directory = Files.createTempDirectory("mcvulkanrt-image-oracle-");
        try {
            Path vanilla = directory.resolve("vanilla.png");
            Path replay = directory.resolve("replay.png");
            write(vanilla, 0xff3366cc);
            write(replay, 0xff3366cc);
            RtMinecraftImageOracle.Result equal = RtMinecraftImageOracle.compare(vanilla, replay);
            check(equal.status() == RtMinecraftImageOracle.Result.Status.PASS
                            && equal.pixels() == 16
                            && equal.expectedFingerprint() == equal.actualFingerprint(),
                    "equal frames did not pass exact image oracle: " + equal);

            write(replay, 0xffcc3311);
            RtMinecraftImageOracle.Result mismatch = RtMinecraftImageOracle.compare(vanilla, replay);
            check(mismatch.status() == RtMinecraftImageOracle.Result.Status.MISMATCH
                            && mismatch.differingPixels() == 16
                            && mismatch.maxChannelDelta() == 187,
                    "changed frame was not rejected: " + mismatch);

            writeScene(vanilla, replay, SceneVariant.BOUNDED_FOG);
            RtMinecraftImageOracle.Result tolerated = RtMinecraftImageOracle.compareCovered(vanilla, replay);
            check(tolerated.status() == RtMinecraftImageOracle.Result.Status.PASS,
                    "small covered sampling delta was not tolerated: " + tolerated);

            writeScene(vanilla, replay, SceneVariant.SKY_TRANSPARENT);
            RtMinecraftImageOracle.Result skyExcluded = RtMinecraftImageOracle.compareCovered(vanilla, replay);
            check(skyExcluded.status() == RtMinecraftImageOracle.Result.Status.PASS,
                    "transparent sky/background was included in covered comparison: " + skyExcluded);

            writeScene(vanilla, replay, SceneVariant.GRADIENT_SKY);
            RtMinecraftImageOracle.Result gradientSky = RtMinecraftImageOracle.compareCovered(vanilla, replay);
            check(gradientSky.status() == RtMinecraftImageOracle.Result.Status.PASS,
                    "sky gradient was included in covered comparison: " + gradientSky);

            writeScene(vanilla, replay, SceneVariant.CLOUD_MISSING);
            RtMinecraftImageOracle.Result cloudExcluded = RtMinecraftImageOracle.compareCovered(vanilla, replay);
            check(cloudExcluded.status() == RtMinecraftImageOracle.Result.Status.PASS,
                    "neutral cloud was included in covered comparison: " + cloudExcluded);

            writeScene(vanilla, replay, SceneVariant.WATER_MISSING);
            RtMinecraftImageOracle.Result waterExcluded = RtMinecraftImageOracle.compareCovered(vanilla, replay);
            check(waterExcluded.status() == RtMinecraftImageOracle.Result.Status.PASS,
                    "water outside the G1 prefix was not excluded: " + waterExcluded);

            writeScene(vanilla, replay, SceneVariant.MAJOR_MATERIAL_ERROR);
            RtMinecraftImageOracle.Result major = RtMinecraftImageOracle.compareCovered(vanilla, replay);
            check(major.status() == RtMinecraftImageOracle.Result.Status.MISMATCH,
                    "major covered color error was not rejected: " + major);

            writeScene(vanilla, replay, SceneVariant.SHIFTED_STRUCTURE);
            RtMinecraftImageOracle.Result shifted = RtMinecraftImageOracle.compareCovered(vanilla, replay);
            check(shifted.status() == RtMinecraftImageOracle.Result.Status.MISMATCH,
                    "shifted terrain structure was not rejected: " + shifted);

            writeScene(vanilla, replay, SceneVariant.EXTRA_BACKGROUND_GEOMETRY);
            RtMinecraftImageOracle.Result extra = RtMinecraftImageOracle.compareCovered(vanilla, replay);
            check(extra.status() == RtMinecraftImageOracle.Result.Status.MISMATCH,
                    "extra background geometry was not rejected: " + extra);

            writeScene(vanilla, replay, SceneVariant.MISSING_TERRAIN);
            RtMinecraftImageOracle.Result missingTerrain = RtMinecraftImageOracle.compareCovered(vanilla, replay);
            check(missingTerrain.status() == RtMinecraftImageOracle.Result.Status.MISMATCH,
                    "missing terrain coverage was not rejected: " + missingTerrain);

            RtMinecraftImageOracle.Result blocked = RtMinecraftImageOracle.compare(
                    vanilla, directory.resolve("missing.png"));
            check(blocked.status() == RtMinecraftImageOracle.Result.Status.BLOCKED,
                    "missing replay frame was not blocked: " + blocked);
            System.out.printf("MC_IMAGE_ORACLE_HOST_PASS pixels=%d fingerprint=0x%x%n",
                    equal.pixels(), equal.expectedFingerprint());
        } finally {
            Files.deleteIfExists(directory.resolve("vanilla.png"));
            Files.deleteIfExists(directory.resolve("replay.png"));
            Files.deleteIfExists(directory);
        }
    }

    private static void write(Path path, int argb) throws Exception {
        BufferedImage image = new BufferedImage(4, 4, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) image.setRGB(x, y, argb);
        }
        if (!ImageIO.write(image, "png", path.toFile())) {
            throw new AssertionError("PNG writer unavailable");
        }
    }

    private static void writeScene(Path vanillaPath, Path replayPath, SceneVariant variant)
            throws Exception {
        BufferedImage vanilla = new BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_INT_ARGB);
        BufferedImage replay = new BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < HEIGHT; y++) {
            for (int x = 0; x < WIDTH; x++) {
                if (y < 2) {
                    vanilla.setRGB(x, y, variant == SceneVariant.GRADIENT_SKY
                            ? gradientSky(x) : SKY);
                    replay.setRGB(x, y, 0x00000000);
                    continue;
                }
                int source = TERRAIN[(x + y * 2) % TERRAIN.length];
                vanilla.setRGB(x, y, source);
                int actual = switch (variant) {
                    case BOUNDED_FOG -> fogTransform(source);
                    case MAJOR_MATERIAL_ERROR -> 0xff3040d8;
                    case SHIFTED_STRUCTURE -> TERRAIN[(x + 3 + y * 2) % TERRAIN.length];
                    default -> source;
                };
                replay.setRGB(x, y, actual);
            }
        }
        if (variant == SceneVariant.MISSING_TERRAIN) {
            for (int y = 2; y < HEIGHT; y++) {
                for (int x = 0; x < WIDTH / 2; x++) replay.setRGB(x, y, 0x00000000);
            }
        }
        if (variant == SceneVariant.SKY_TRANSPARENT) {
            // A transparent replay background must never be compared with the vanilla sky.
            for (int x = 0; x < WIDTH; x++) replay.setRGB(x, 0, 0x00000000);
        }
        if (variant == SceneVariant.WATER_MISSING) {
            for (int y = 4; y < 6; y++) {
                for (int x = 1; x < 5; x++) {
                    vanilla.setRGB(x, y, 0xff376eb4);
                    replay.setRGB(x, y, 0x00000000);
                }
            }
        }
        if (variant == SceneVariant.CLOUD_MISSING) {
            for (int x = 2; x < 6; x++) vanilla.setRGB(x, 1, 0xffafafb4);
        }
        if (variant == SceneVariant.EXTRA_BACKGROUND_GEOMETRY) {
            for (int y = 0; y < 2; y++) {
                for (int x = 0; x < WIDTH; x++) replay.setRGB(x, y, 0xff3f9650);
            }
        }
        writeImage(vanillaPath, vanilla);
        writeImage(replayPath, replay);
    }

    private static int fogTransform(int argb) {
        int r = (argb >>> 16) & 0xff;
        int g = (argb >>> 8) & 0xff;
        int b = argb & 0xff;
        r = Math.min(255, r * 3 / 4 + 32);
        g = Math.min(255, g * 3 / 4 + 32);
        b = Math.min(255, b * 3 / 4 + 48);
        return 0xff000000 | r << 16 | g << 8 | b;
    }

    private static int gradientSky(int x) {
        int red = 160 + x * 8;
        int green = 190 + x * 5;
        int blue = 235 + x * 2;
        return 0xff000000 | red << 16 | green << 8 | Math.min(255, blue);
    }

    private static void writeImage(Path path, BufferedImage image) throws Exception {
        if (!ImageIO.write(image, "png", path.toFile())) {
            throw new AssertionError("PNG writer unavailable");
        }
    }

    private enum SceneVariant {
        BOUNDED_FOG,
        SKY_TRANSPARENT,
        GRADIENT_SKY,
        CLOUD_MISSING,
        WATER_MISSING,
        MAJOR_MATERIAL_ERROR,
        SHIFTED_STRUCTURE,
        EXTRA_BACKGROUND_GEOMETRY,
        MISSING_TERRAIN
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
