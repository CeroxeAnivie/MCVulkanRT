package top.ceroxe.mcvulkanrt.oracle;

import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Map;
import net.minecraft.SharedConstants;
import net.minecraft.client.ClientBootstrap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.LightLayer;
import top.ceroxe.mcvulkanrt.renderer.rt.pipeline.RtGBufferSnapshot;
import top.ceroxe.mcvulkanrt.renderer.rt.pipeline.RtGBufferSnapshotCodec;
import top.ceroxe.mcvulkanrt.renderer.oracle.OracleBaselineManifest;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionVoxelSnapshot;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionVoxelSnapshotCodec;

/** Replays one runtime MCVS through target-Jar model emission and exports a semantic MCGB frame. */
public final class HeadlessVanillaSnapshotGBufferExporter {
    private static final String PREFIX = "mcvulkanrt.oracleGBuffer.";

    private HeadlessVanillaSnapshotGBufferExporter() {
    }

    public static void main(String[] args) throws Exception {
        OracleBaselineManifest baseline = OracleBaselineManifest.read(existingAbsoluteFile(PREFIX + "baselineManifest"));
        baseline.applyGBufferSystemProperties();
        Path snapshotPath = existingAbsoluteFile(PREFIX + "snapshotFile");
        Path outputPath = externalOutputFile(PREFIX + "outputFile");
        int width = positiveInt(PREFIX + "width");
        int height = positiveInt(PREFIX + "height");
        long sequence = nonNegativeLong(PREFIX + "frameSequence", 0L);
        int mediumId = boundedInt(PREFIX + "cameraMediumId", 0, 255, 0);
        int fixedAnimationFrame = boundedInt(PREFIX + "fixedAnimationFrame", 0, Integer.MAX_VALUE, 0);
        HeadlessVanillaSemanticRasterizer.Camera camera = camera(PREFIX);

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
            Map<BlockPos, net.minecraft.world.level.block.state.BlockState> blocks = snapshotBlocks(snapshot);
            HeadlessVanillaSectionOracle.OwnedTrace owned = HeadlessVanillaSectionOracle.compileOwnedBlocks(
                    models,
                    snapshot.key(),
                    blocks,
                    (layer, position) -> brightness(snapshot, layer, position),
                    true,
                    position -> tint(snapshot, position));
            RtGBufferSnapshot gBuffer = HeadlessVanillaSectionOracle.rasterizeOwnedBlocks(
                    owned, camera, width, height, sequence, mediumId, fixedAnimationFrame);
            writeAtomically(outputPath, gBuffer);
            System.out.println("headless vanilla semantic G-buffer exported: key=" + snapshot.key()
                    + ", extent=" + width + 'x' + height + ", quads=" + owned.quads().size());
        }
    }

    static Map<BlockPos, net.minecraft.world.level.block.state.BlockState> snapshotBlocks(
            SectionVoxelSnapshot snapshot
    ) {
        java.util.HashMap<BlockPos, net.minecraft.world.level.block.state.BlockState> blocks = new java.util.HashMap<>();
        BlockPos origin = SectionPos.of(snapshot.key().x(), snapshot.key().y(), snapshot.key().z()).origin();
        for (int y = -1; y <= SectionVoxelSnapshot.SECTION_SIZE; y++) {
            for (int z = -1; z <= SectionVoxelSnapshot.SECTION_SIZE; z++) {
                for (int x = -1; x <= SectionVoxelSnapshot.SECTION_SIZE; x++) {
                    int stateId;
                    if (inside(x, y, z)) {
                        stateId = snapshot.blockStateIdAt(x, y, z);
                    } else if (snapshot.capturedBoundary() != null) {
                        stateId = snapshot.capturedBoundary().blockStateIdAt(x, y, z);
                    } else {
                        continue;
                    }
                    net.minecraft.world.level.block.state.BlockState state =
                            net.minecraft.world.level.block.Block.stateById(stateId);
                    if (state == null) {
                        throw new IllegalArgumentException("snapshot contains unknown block-state ID " + stateId);
                    }
                    blocks.put(origin.offset(x, y, z), state);
                }
            }
        }
        return Map.copyOf(blocks);
    }

    static int brightness(SectionVoxelSnapshot snapshot, LightLayer layer, BlockPos position) {
        int x = position.getX() - (snapshot.key().x() << 4);
        int y = position.getY() - (snapshot.key().y() << 4);
        int z = position.getZ() - (snapshot.key().z() << 4);
        int packed = inside(x, y, z)
                ? SectionVoxelSnapshot.packedLight(snapshot.mapColorAt(x, y, z))
                : snapshot.capturedBoundary() == null ? 0
                : SectionVoxelSnapshot.packedLight(snapshot.capturedBoundary().packedMapColorAt(x, y, z));
        return layer == LightLayer.SKY ? (packed >>> 4) & 15 : packed & 15;
    }

    static int tint(SectionVoxelSnapshot snapshot, BlockPos position) {
        int x = position.getX() - (snapshot.key().x() << 4);
        int y = position.getY() - (snapshot.key().y() << 4);
        int z = position.getZ() - (snapshot.key().z() << 4);
        return inside(x, y, z) ? snapshot.blockTintLayerColorAt(x, y, z, 0)
                : SectionVoxelSnapshot.NO_BLOCK_TINT_LAYER_COLOR;
    }

    static HeadlessVanillaSemanticRasterizer.Camera camera(String prefix) {
        double[] position = vector(prefix + "cameraPosition");
        double[] forward = normalize(vector(prefix + "cameraForward"), "cameraForward");
        double[] upInput = normalize(vector(prefix + "cameraUp"), "cameraUp");
        double[] right = normalize(cross(forward, upInput), "cameraRight");
        double[] up = cross(right, forward);
        double fov = finiteDouble(prefix + "verticalFovDegrees");
        if (!(fov > 0.0 && fov < 180.0)) throw new IllegalArgumentException("vertical FOV must be in (0, 180)");
        return new HeadlessVanillaSemanticRasterizer.Camera(
                position[0], position[1], position[2],
                forward[0], forward[1], forward[2],
                right[0], right[1], right[2],
                up[0], up[1], up[2],
                Math.toRadians(fov), 0.001);
    }

    private static double[] vector(String property) {
        String value = required(property);
        String[] parts = value.split(",", -1);
        if (parts.length != 3) throw new IllegalArgumentException(property + " must be x,y,z");
        return new double[]{parseFinite(parts[0], property), parseFinite(parts[1], property), parseFinite(parts[2], property)};
    }

    private static double[] normalize(double[] vector, String name) {
        double length = Math.sqrt(vector[0] * vector[0] + vector[1] * vector[1] + vector[2] * vector[2]);
        if (!(length > 1.0e-9)) throw new IllegalArgumentException(name + " must not be zero or parallel");
        return new double[]{vector[0] / length, vector[1] / length, vector[2] / length};
    }

    private static double[] cross(double[] left, double[] right) {
        return new double[]{left[1] * right[2] - left[2] * right[1],
                left[2] * right[0] - left[0] * right[2],
                left[0] * right[1] - left[1] * right[0]};
    }

    private static boolean inside(int x, int y, int z) {
        return x >= 0 && x < 16 && y >= 0 && y < 16 && z >= 0 && z < 16;
    }

    private static Path existingAbsoluteFile(String property) {
        Path path = Path.of(required(property));
        if (!path.isAbsolute() || !Files.isRegularFile(path)) throw new IllegalArgumentException(property + " must be an existing absolute file");
        return path.toAbsolutePath().normalize();
    }

    private static Path externalOutputFile(String property) throws Exception {
        Path path = Path.of(required(property));
        if (!path.isAbsolute()) throw new IllegalArgumentException(property + " must be absolute");
        Path output = path.toAbsolutePath().normalize();
        Path repository = Path.of(System.getProperty("user.dir")).toAbsolutePath().normalize();
        if (output.startsWith(repository)) throw new IllegalArgumentException("output must be outside repository");
        Files.createDirectories(output.getParent());
        if (output.getParent().toRealPath().startsWith(repository.toRealPath())) throw new IllegalArgumentException("output resolves inside repository");
        return output;
    }

    private static int positiveInt(String property) { int value = Integer.parseInt(required(property)); if (value <= 0) throw new IllegalArgumentException(property + " must be positive"); return value; }
    private static int boundedInt(String property, int min, int max, int fallback) { int value = Integer.getInteger(property, fallback); if (value < min || value > max) throw new IllegalArgumentException(property + " outside range"); return value; }
    private static long nonNegativeLong(String property, long fallback) { long value = Long.getLong(property, fallback); if (value < 0L) throw new IllegalArgumentException(property + " must not be negative"); return value; }
    private static double finiteDouble(String property) { return parseFinite(required(property), property); }
    private static double parseFinite(String value, String property) { double parsed = Double.parseDouble(value.trim()); if (!Double.isFinite(parsed)) throw new IllegalArgumentException(property + " must be finite"); return parsed; }
    private static String required(String property) { String value = System.getProperty(property); if (value == null || value.isBlank()) throw new IllegalArgumentException("set -D" + property); return value; }

    private static void writeAtomically(Path output, RtGBufferSnapshot snapshot) throws Exception {
        Path temporary = Files.createTempFile(output.getParent(), output.getFileName().toString(), ".tmp");
        try {
            try (OutputStream stream = Files.newOutputStream(temporary)) { RtGBufferSnapshotCodec.write(snapshot, stream); }
            try { Files.move(temporary, output, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING); }
            catch (java.nio.file.AtomicMoveNotSupportedException ignored) { Files.move(temporary, output, StandardCopyOption.REPLACE_EXISTING); }
        } finally { Files.deleteIfExists(temporary); }
    }

}
