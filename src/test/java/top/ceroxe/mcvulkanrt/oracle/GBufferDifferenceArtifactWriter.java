package top.ceroxe.mcvulkanrt.oracle;

import java.awt.image.BufferedImage;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import javax.imageio.ImageIO;
import top.ceroxe.mcvulkanrt.renderer.rt.pipeline.RtGBufferComparator;
import top.ceroxe.mcvulkanrt.renderer.rt.pipeline.RtGBufferSnapshot;

/** Failure-only report and heatmap publication for semantic G-buffer comparison. */
final class GBufferDifferenceArtifactWriter {
    private GBufferDifferenceArtifactWriter() {
    }

    static Artifact write(
            Path directory,
            RtGBufferSnapshot expected,
            RtGBufferSnapshot actual,
            RtGBufferComparator.Difference firstDifference,
            float depthTolerance,
            RtGBufferComparator.Fields fields
    ) throws Exception {
        Files.createDirectories(directory);
        Path report = directory.resolve("gbuffer-difference.txt");
        Path heatmap = directory.resolve("gbuffer-difference.png");
        int pixel = firstDifference.pixelIndex();
        int x = pixel < 0 ? -1 : pixel % expected.width();
        int y = pixel < 0 ? -1 : pixel / expected.width();
        writeText(report, "field=" + firstDifference.field() + '\n'
                + "pixel=" + pixel + '\n'
                + "x=" + x + '\n'
                + "y=" + y + '\n'
                + "expected=" + firstDifference.expected() + '\n'
                + "actual=" + firstDifference.actual() + '\n');
        writeHeatmap(heatmap, expected, actual, depthTolerance, fields);
        return new Artifact(report, heatmap);
    }

    private static void writeHeatmap(
            Path target,
            RtGBufferSnapshot expected,
            RtGBufferSnapshot actual,
            float depthTolerance,
            RtGBufferComparator.Fields fields
    ) throws Exception {
        BufferedImage image = new BufferedImage(expected.width(), expected.height(), BufferedImage.TYPE_INT_ARGB);
        Attachments expectedAttachments = Attachments.copyOf(expected);
        Attachments actualAttachments = Attachments.copyOf(actual);
        for (int y = 0; y < expected.height(); y++) {
            for (int x = 0; x < expected.width(); x++) {
                int pixel = y * expected.width() + x;
                boolean differs = pixelDiffers(expectedAttachments, actualAttachments, pixel, depthTolerance, fields);
                image.setRGB(x, y, differs ? 0xffff0000 : 0x00000000);
            }
        }
        Path temporary = Files.createTempFile(target.getParent(), target.getFileName().toString(), ".tmp");
        try {
            if (!ImageIO.write(image, "PNG", temporary.toFile())) throw new IllegalStateException("PNG writer unavailable");
            publish(temporary, target);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private static boolean pixelDiffers(
            Attachments expected,
            Attachments actual,
            int pixel,
            float depthTolerance,
            RtGBufferComparator.Fields fields
    ) {
        float expectedDepth = expected.depth[pixel];
        float actualDepth = actual.depth[pixel];
        if (fields.depth() && expectedDepth != actualDepth
                && !(Float.isFinite(expectedDepth) && Float.isFinite(actualDepth)
                && Math.abs(expectedDepth - actualDepth) <= depthTolerance)) return true;
        if (fields.material() && expected.material[pixel] != actual.material[pixel]) return true;
        if (fields.normal() && expected.normal[pixel] != actual.normal[pixel]) return true;
        if (fields.albedo() && expected.albedo[pixel] != actual.albedo[pixel]) return true;
        if (fields.emissive() && expected.emissive[pixel] != actual.emissive[pixel]) return true;
        return fields.cameraMedium() && expected.medium[pixel] != actual.medium[pixel];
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
        try { Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING); }
        catch (java.nio.file.AtomicMoveNotSupportedException ignored) { Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING); }
    }

    record Artifact(Path report, Path heatmap) {
    }

    private record Attachments(
            float[] depth,
            int[] normal,
            int[] albedo,
            int[] material,
            int[] emissive,
            byte[] medium
    ) {
        private static Attachments copyOf(RtGBufferSnapshot snapshot) {
            return new Attachments(snapshot.depth(), snapshot.normalOct16(), snapshot.albedoRgba8(),
                    snapshot.materialIds(), snapshot.emissiveRgba8(), snapshot.cameraMediumIds());
        }
    }
}
