package top.ceroxe.mcvulkanrt.oracle;

import top.ceroxe.mcvulkanrt.renderer.oracle.ForwardColorComparator;
import top.ceroxe.mcvulkanrt.renderer.oracle.ForwardColorSnapshot;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/** Failure-only final-color report and per-pixel maximum-channel error heatmap. */
final class ForwardColorDifferenceArtifactWriter {
    private ForwardColorDifferenceArtifactWriter() {
    }

    static Artifact write(
            Path directory,
            ForwardColorSnapshot expected,
            ForwardColorSnapshot actual,
            ForwardColorComparator.Difference firstDifference,
            int channelTolerance
    ) throws Exception {
        Files.createDirectories(directory);
        Path report = directory.resolve("forward-color-difference.txt");
        Path heatmap = directory.resolve("forward-color-difference.png");
        int pixel = firstDifference.pixelIndex();
        int x = pixel < 0 ? -1 : pixel % expected.width();
        int y = pixel < 0 ? -1 : pixel / expected.width();
        writeText(report, "field=" + firstDifference.field() + '\n'
                + "pixel=" + pixel + '\n'
                + "x=" + x + '\n'
                + "y=" + y + '\n'
                + "channel=" + firstDifference.channelIndex() + '\n'
                + "expected=" + firstDifference.expected() + '\n'
                + "actual=" + firstDifference.actual() + '\n'
                + "channelTolerance=" + channelTolerance + '\n');
        writeHeatmap(heatmap, expected, actual, channelTolerance);
        return new Artifact(report, heatmap);
    }

    private static void writeHeatmap(
            Path target,
            ForwardColorSnapshot expected,
            ForwardColorSnapshot actual,
            int tolerance
    ) throws Exception {
        BufferedImage image = new BufferedImage(expected.width(), expected.height(), BufferedImage.TYPE_INT_ARGB);
        int[] expectedPixels = expected.rgba8();
        int[] actualPixels = actual.rgba8();
        for (int pixel = 0; pixel < expectedPixels.length; pixel++) {
            int maximumError = 0;
            for (int channel = 0; channel < 4; channel++) {
                int shift = channel * 8;
                int left = expectedPixels[pixel] >>> shift & 0xff;
                int right = actualPixels[pixel] >>> shift & 0xff;
                maximumError = Math.max(maximumError, Math.abs(left - right));
            }
            int intensity = maximumError <= tolerance ? 0 : Math.max(1, maximumError);
            int alpha = intensity == 0 ? 0 : 255;
            image.setRGB(pixel % expected.width(), pixel / expected.width(), alpha << 24 | intensity << 16);
        }
        Path temporary = Files.createTempFile(target.getParent(), target.getFileName().toString(), ".tmp");
        try {
            if (!ImageIO.write(image, "PNG", temporary.toFile())) {
                throw new IllegalStateException("PNG writer unavailable");
            }
            publish(temporary, target);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private static void writeText(Path target, String content) throws Exception {
        Path temporary = Files.createTempFile(target.getParent(), target.getFileName().toString(), ".tmp");
        try {
            Files.writeString(temporary, content, StandardCharsets.UTF_8);
            publish(temporary, target);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private static void publish(Path temporary, Path target) throws Exception {
        try {
            Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (java.nio.file.AtomicMoveNotSupportedException ignored) {
            Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    record Artifact(Path report, Path heatmap) {
    }
}
