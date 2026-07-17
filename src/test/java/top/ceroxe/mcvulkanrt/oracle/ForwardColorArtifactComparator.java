package top.ceroxe.mcvulkanrt.oracle;

import top.ceroxe.mcvulkanrt.renderer.oracle.ForwardColorComparator;
import top.ceroxe.mcvulkanrt.renderer.oracle.ForwardColorSnapshot;
import top.ceroxe.mcvulkanrt.renderer.oracle.ForwardColorSnapshotCodec;
import top.ceroxe.mcvulkanrt.renderer.oracle.OracleBaselineManifest;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;

/** Compares standalone Vanilla and RT MCFC artifacts without starting Minecraft. */
public final class ForwardColorArtifactComparator {
    private static final String PREFIX = "mcvulkanrt.oracleForwardColor.";

    private ForwardColorArtifactComparator() {
    }

    public static void main(String[] args) throws Exception {
        OracleBaselineManifest baseline = OracleBaselineManifest.read(existingFile(PREFIX + "baselineManifest"));
        baseline.applyForwardColorSystemProperties();
        int tolerance = Integer.getInteger(PREFIX + "channelTolerance", 0);
        ForwardColorSnapshot vanilla = read(existingFile(PREFIX + "vanillaFile"));
        ForwardColorSnapshot rt = read(existingFile(PREFIX + "rtFile"));
        ForwardColorComparator.Result result = ForwardColorComparator.compare(vanilla, rt, tolerance);
        if (!result.matches()) {
            ForwardColorComparator.Difference difference = result.firstDifference();
            String differenceDirectory = System.getProperty(PREFIX + "differenceDirectory", "").trim();
            if (!differenceDirectory.isEmpty() && difference.pixelIndex() >= 0) {
                ForwardColorDifferenceArtifactWriter.write(
                        externalDirectory(differenceDirectory), vanilla, rt, difference, tolerance);
            }
            throw new AssertionError("forward color mismatch: pixel=" + difference.pixelIndex()
                    + ", field=" + difference.field() + ", expected=" + difference.expected()
                    + ", actual=" + difference.actual());
        }
        System.out.println("forward color match: extent=" + vanilla.width() + 'x' + vanilla.height());
    }

    private static ForwardColorSnapshot read(Path path) throws Exception {
        try (InputStream input = Files.newInputStream(path)) {
            return ForwardColorSnapshotCodec.read(input);
        }
    }

    private static Path existingFile(String property) {
        String value = System.getProperty(property);
        if (value == null || value.isBlank()) throw new IllegalArgumentException("set -D" + property);
        Path path = Path.of(value).toAbsolutePath().normalize();
        if (!Path.of(value).isAbsolute() || !Files.isRegularFile(path)) {
            throw new IllegalArgumentException(property + " must be an existing absolute file");
        }
        return path;
    }

    private static Path externalDirectory(String value) throws Exception {
        Path source = Path.of(value);
        if (!source.isAbsolute()) {
            throw new IllegalArgumentException(PREFIX + "differenceDirectory must be absolute");
        }
        Path directory = source.toAbsolutePath().normalize();
        Path repository = Path.of(System.getProperty("user.dir")).toAbsolutePath().normalize();
        if (directory.startsWith(repository)) {
            throw new IllegalArgumentException("differenceDirectory must be outside repository");
        }
        Files.createDirectories(directory);
        if (directory.toRealPath().startsWith(repository.toRealPath())) {
            throw new IllegalArgumentException("differenceDirectory resolves inside repository");
        }
        return directory;
    }
}
