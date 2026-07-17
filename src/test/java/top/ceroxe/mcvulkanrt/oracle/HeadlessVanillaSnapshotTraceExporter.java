package top.ceroxe.mcvulkanrt.oracle;

import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import net.minecraft.SharedConstants;
import net.minecraft.client.ClientBootstrap;
import net.minecraft.server.Bootstrap;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionRenderTrace;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionRenderTraceCodec;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionVoxelSnapshot;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionVoxelSnapshotCodec;

/** Converts one runtime-captured MCVS snapshot into a target-Jar vanilla MCRT trace. */
public final class HeadlessVanillaSnapshotTraceExporter {
    private static final String SNAPSHOT_PROPERTY = "mcvulkanrt.oracleTrace.snapshotFile";
    private static final String OUTPUT_PROPERTY = "mcvulkanrt.oracleTrace.outputFile";
    private static final String OUTPUT_MODE_PROPERTY = "mcvulkanrt.oracleTrace.outputMode";

    private HeadlessVanillaSnapshotTraceExporter() {
    }

    public static void main(String[] args) throws Exception {
        Path snapshotPath = requiredExistingAbsoluteFile(SNAPSHOT_PROPERTY);
        Path outputPath = requiredExternalOutputFile(OUTPUT_PROPERTY);
        System.setProperty("java.awt.headless", "true");
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        ClientBootstrap.bootstrap();
        Bootstrap.validate();
        SectionVoxelSnapshot snapshot;
        try (InputStream input = Files.newInputStream(snapshotPath)) {
            snapshot = SectionVoxelSnapshotCodec.read(input);
        }
        try (HeadlessVanillaModelOracle.BakedModels models = HeadlessVanillaModelOracle.load(
                HeadlessVanillaModelOracle.AtlasConfiguration.deterministicDefaults())) {
            HeadlessVanillaSectionOracle.OwnedTrace owned =
                    HeadlessVanillaSectionOracle.compileOwnedSnapshot(models, snapshot, true);
            String outputMode = System.getProperty(OUTPUT_MODE_PROPERTY, "canonical").trim();
            SectionRenderTrace trace = switch (outputMode) {
                case "canonical" -> owned.canonical();
                case "raw" -> owned.authoritative();
                default -> throw new IllegalArgumentException(
                        "unsupported -D" + OUTPUT_MODE_PROPERTY + "=" + outputMode
                                + "; expected canonical or raw"
                );
            };
            writeAtomically(outputPath, trace);
            System.out.println("headless vanilla snapshot trace exported: key=" + trace.key()
                    + ", quads=" + trace.quads().size() + ", mode=" + outputMode);
        }
    }

    private static Path requiredExistingAbsoluteFile(String property) {
        String value = System.getProperty(property);
        if (value == null || value.isBlank()) throw new IllegalArgumentException("set -D" + property + "=<absolute .mcvs file>");
        Path path = Path.of(value);
        if (!path.isAbsolute() || !Files.isRegularFile(path)) throw new IllegalArgumentException(property + " must be an existing absolute file");
        return path.toAbsolutePath().normalize();
    }

    private static Path requiredExternalOutputFile(String property) throws Exception {
        String value = System.getProperty(property);
        if (value == null || value.isBlank()) throw new IllegalArgumentException("set -D" + property + "=<absolute .mcrt file outside repository>");
        Path path = Path.of(value);
        if (!path.isAbsolute()) throw new IllegalArgumentException(property + " must be absolute");
        Path output = path.toAbsolutePath().normalize();
        Path repository = Path.of(System.getProperty("user.dir")).toAbsolutePath().normalize();
        if (output.startsWith(repository)) throw new IllegalArgumentException("output file must be outside repository");
        Files.createDirectories(output.getParent());
        if (output.getParent().toRealPath().startsWith(repository.toRealPath())) {
            throw new IllegalArgumentException("output file resolves inside repository");
        }
        return output;
    }

    private static void writeAtomically(Path output, SectionRenderTrace trace) throws Exception {
        Path temporary = Files.createTempFile(output.getParent(), output.getFileName().toString(), ".tmp");
        try {
            try (OutputStream stream = Files.newOutputStream(temporary)) {
                SectionRenderTraceCodec.write(trace, stream);
            }
            try {
                Files.move(temporary, output, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (java.nio.file.AtomicMoveNotSupportedException ignored) {
                Files.move(temporary, output, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }
}
