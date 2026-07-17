package top.ceroxe.mcvulkanrt.oracle;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import top.ceroxe.mcvulkanrt.renderer.rt.pipeline.RtGBufferComparator;
import top.ceroxe.mcvulkanrt.renderer.rt.pipeline.RtGBufferSnapshot;
import top.ceroxe.mcvulkanrt.renderer.rt.pipeline.RtGBufferSnapshotCodec;
import top.ceroxe.mcvulkanrt.renderer.oracle.OracleBaselineManifest;

/** Read-only first-pixel comparator for standalone Vanilla and RT MCGB artifacts. */
public final class GBufferArtifactComparator {
    private static final String PREFIX = "mcvulkanrt.oracleGBuffer.";

    private GBufferArtifactComparator() {
    }

    public static void main(String[] args) throws Exception {
        OracleBaselineManifest baseline = OracleBaselineManifest.read(requiredFile(PREFIX + "baselineManifest"));
        baseline.applyGBufferSystemProperties();
        RtGBufferSnapshot vanilla = read(requiredFile(PREFIX + "vanillaFile"));
        RtGBufferSnapshot rt = read(requiredFile(PREFIX + "rtFile"));
        float depthTolerance = Float.parseFloat(System.getProperty(PREFIX + "depthTolerance", "0.001"));
        RtGBufferComparator.Fields fields = fields();
        RtGBufferComparator.Result result = RtGBufferComparator.compare(vanilla, rt, depthTolerance, fields);
        if (!result.matches()) {
            RtGBufferComparator.Difference difference = result.firstDifference();
            int x = difference.pixelIndex() < 0 ? -1 : difference.pixelIndex() % vanilla.width();
            int y = difference.pixelIndex() < 0 ? -1 : difference.pixelIndex() / vanilla.width();
            String output = System.getProperty(PREFIX + "differenceDirectory", "").trim();
            if (!output.isEmpty()) {
                Path directory = Path.of(output);
                if (!directory.isAbsolute()) throw new IllegalArgumentException("differenceDirectory must be absolute");
                directory = directory.toAbsolutePath().normalize();
                Path repository = Path.of(System.getProperty("user.dir")).toAbsolutePath().normalize();
                if (directory.startsWith(repository)) throw new IllegalArgumentException("differenceDirectory must be outside repository");
                GBufferDifferenceArtifactWriter.write(directory, vanilla, rt,
                        difference, depthTolerance, fields);
            }
            throw new AssertionError("G-buffer mismatch: field=" + difference.field()
                    + ", pixel=" + difference.pixelIndex() + " (" + x + ',' + y + ')'
                    + ", expected=" + difference.expected() + ", actual=" + difference.actual());
        }
        System.out.println("G-buffer match: extent=" + vanilla.width() + 'x' + vanilla.height());
    }

    private static RtGBufferComparator.Fields fields() {
        return switch (System.getProperty(PREFIX + "fields", "all")) {
            case "all" -> RtGBufferComparator.Fields.all();
            case "geometry" -> RtGBufferComparator.Fields.geometry();
            default -> throw new IllegalArgumentException("fields must be all or geometry");
        };
    }

    private static Path requiredFile(String property) {
        String configured = System.getProperty(property);
        if (configured == null || configured.isBlank()) throw new IllegalArgumentException("set -D" + property);
        Path path = Path.of(configured);
        if (!path.isAbsolute() || !Files.isRegularFile(path)) throw new IllegalArgumentException(property + " must name an existing absolute MCGB file");
        return path.toAbsolutePath().normalize();
    }

    private static RtGBufferSnapshot read(Path path) throws Exception {
        try (InputStream input = Files.newInputStream(path)) {
            return RtGBufferSnapshotCodec.read(input);
        }
    }
}
