package top.ceroxe.mcvulkanrt.oracle;

import net.minecraft.SharedConstants;
import net.minecraft.client.ClientBootstrap;
import net.minecraft.core.BlockPos;
import net.minecraft.server.Bootstrap;
import top.ceroxe.mcvulkanrt.renderer.oracle.ForwardColorSnapshot;
import top.ceroxe.mcvulkanrt.renderer.oracle.ForwardColorSnapshotCodec;
import top.ceroxe.mcvulkanrt.renderer.oracle.OracleBaselineManifest;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionVoxelSnapshot;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionVoxelSnapshotCodec;

import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Map;

/** Replays one runtime MCVS through the target Jar and exports terrain forward color. */
public final class HeadlessVanillaSnapshotForwardColorExporter {
    private static final String PREFIX = "mcvulkanrt.oracleForwardColor.";

    private HeadlessVanillaSnapshotForwardColorExporter() {
    }

    public static void main(String[] args) throws Exception {
        OracleBaselineManifest baseline = OracleBaselineManifest.read(existingAbsoluteFile(PREFIX + "baselineManifest"));
        baseline.applyForwardColorSystemProperties();
        Path snapshotPath = existingAbsoluteFile(PREFIX + "snapshotFile");
        Path outputPath = externalOutputFile(PREFIX + "outputFile");
        int width = positiveInt(PREFIX + "width");
        int height = positiveInt(PREFIX + "height");
        long sequence = nonNegativeLong(PREFIX + "frameSequence", 0L);
        int animationFrame = boundedInt(PREFIX + "fixedAnimationFrame", 0, Integer.MAX_VALUE, 0);
        int clearRgba8 = unsignedInt(PREFIX + "clearRgba8", 0xff00_0000);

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
            Map<BlockPos, net.minecraft.world.level.block.state.BlockState> blocks =
                    HeadlessVanillaSnapshotGBufferExporter.snapshotBlocks(snapshot);
            HeadlessVanillaSectionOracle.OwnedTrace owned = HeadlessVanillaSectionOracle.compileOwnedBlocks(
                    models,
                    snapshot.key(),
                    blocks,
                    (layer, position) -> HeadlessVanillaSnapshotGBufferExporter.brightness(snapshot, layer, position),
                    true,
                    position -> HeadlessVanillaSnapshotGBufferExporter.tint(snapshot, position));
            ForwardColorSnapshot color = HeadlessVanillaSectionOracle.rasterizeForwardColor(
                    owned,
                    HeadlessVanillaSnapshotGBufferExporter.camera(PREFIX),
                    width,
                    height,
                    sequence,
                    animationFrame,
                    clearRgba8);
            writeAtomically(outputPath, color);
            System.out.println("headless vanilla forward color exported: key=" + snapshot.key()
                    + ", extent=" + width + 'x' + height + ", quads=" + owned.quads().size());
        }
    }

    private static Path existingAbsoluteFile(String property) {
        Path path = Path.of(required(property));
        if (!path.isAbsolute() || !Files.isRegularFile(path)) {
            throw new IllegalArgumentException(property + " must be an existing absolute file");
        }
        return path.toAbsolutePath().normalize();
    }

    private static Path externalOutputFile(String property) throws Exception {
        Path path = Path.of(required(property));
        if (!path.isAbsolute()) {
            throw new IllegalArgumentException(property + " must be absolute");
        }
        Path output = path.toAbsolutePath().normalize();
        Path repository = Path.of(System.getProperty("user.dir")).toAbsolutePath().normalize();
        if (output.startsWith(repository)) {
            throw new IllegalArgumentException("output must be outside repository");
        }
        Files.createDirectories(output.getParent());
        if (output.getParent().toRealPath().startsWith(repository.toRealPath())) {
            throw new IllegalArgumentException("output resolves inside repository");
        }
        return output;
    }

    private static void writeAtomically(Path output, ForwardColorSnapshot snapshot) throws Exception {
        Path temporary = Files.createTempFile(output.getParent(), output.getFileName().toString(), ".tmp");
        try {
            try (OutputStream stream = Files.newOutputStream(temporary)) {
                ForwardColorSnapshotCodec.write(snapshot, stream);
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

    private static int positiveInt(String property) {
        int value = Integer.parseInt(required(property));
        if (value <= 0) throw new IllegalArgumentException(property + " must be positive");
        return value;
    }

    private static int boundedInt(String property, int minimum, int maximum, int fallback) {
        int value = Integer.getInteger(property, fallback);
        if (value < minimum || value > maximum) throw new IllegalArgumentException(property + " outside range");
        return value;
    }

    private static long nonNegativeLong(String property, long fallback) {
        long value = Long.getLong(property, fallback);
        if (value < 0L) throw new IllegalArgumentException(property + " must not be negative");
        return value;
    }

    private static int unsignedInt(String property, int fallback) {
        String value = System.getProperty(property);
        return value == null ? fallback : (int) Long.decode(value).longValue();
    }

    private static String required(String property) {
        String value = System.getProperty(property);
        if (value == null || value.isBlank()) throw new IllegalArgumentException("set -D" + property);
        return value;
    }
}
