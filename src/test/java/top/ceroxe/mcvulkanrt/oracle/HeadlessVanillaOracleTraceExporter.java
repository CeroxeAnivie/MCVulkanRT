package top.ceroxe.mcvulkanrt.oracle;

import java.io.OutputStream;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Map;
import java.util.Arrays;
import java.util.HashMap;
import net.minecraft.SharedConstants;
import net.minecraft.client.ClientBootstrap;
import net.minecraft.core.BlockPos;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.state.BlockState;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionRenderTrace;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionRenderTraceCodec;

/**
 * Batch producer for versioned vanilla SectionCompiler evidence.
 *
 * <p>It has no default output location by design. A caller must provide an
 * absolute directory outside this repository through
 * {@code mcvulkanrt.oracleTrace.outputDirectory}; this prevents a diagnostic
 * run from creating source-tree artifacts or silently filling a game folder.</p>
 */
public final class HeadlessVanillaOracleTraceExporter {
    private static final String OUTPUT_DIRECTORY_PROPERTY = "mcvulkanrt.oracleTrace.outputDirectory";

    private HeadlessVanillaOracleTraceExporter() {
    }

    public static void main(String[] args) throws Exception {
        Path outputDirectory = externalOutputDirectory();
        System.setProperty("java.awt.headless", "true");
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        ClientBootstrap.bootstrap();
        Bootstrap.validate();

        try (HeadlessVanillaModelOracle.BakedModels models = HeadlessVanillaModelOracle.load(
                HeadlessVanillaModelOracle.AtlasConfiguration.deterministicDefaults())) {
            Map<String, SectionRenderTrace> traces = new HashMap<>();
            for (Scenario scenario : scenarios()) {
                SectionRenderTrace trace = HeadlessVanillaSectionOracle.compile(
                        models,
                        scenario.key(),
                        scenario.blocks(),
                        scenario.blockLight(),
                        scenario.skyLight(),
                        scenario.ambientOcclusion());
                Path destination = outputDirectory.resolve(scenario.name() + ".mcrt");
                writeAtomically(destination, trace);
                verifyRoundTrip(destination, trace);
                traces.put(scenario.name(), trace);
                System.out.println("headless vanilla oracle exported " + scenario.name()
                        + ": key=" + trace.key() + ", quads=" + trace.quads().size());
            }
            verifyFlowingWaterProducesDistinctGeometry(traces.get("water"), traces.get("flowing-water"));
        }
    }

    private static List<Scenario> scenarios() {
        return List.of(
                scenario("solid", 0, Map.of(new BlockPos(1, 1, 1), Blocks.STONE.defaultBlockState()), 0, 15, true),
                scenario("neighbor-occlusion", 1, Map.of(
                        new BlockPos(17, 1, 1), Blocks.STONE.defaultBlockState(),
                        new BlockPos(18, 1, 1), Blocks.STONE.defaultBlockState()), 0, 15, true),
                scenario("cutout", 2, Map.of(new BlockPos(33, 1, 1), Blocks.OAK_LEAVES.defaultBlockState()), 0, 15, true),
                scenario("water", 3, Map.of(new BlockPos(49, 1, 1), Blocks.WATER.defaultBlockState()), 0, 15, true),
                scenario("flowing-water", 4, Map.of(
                        new BlockPos(65, 1, 1), Blocks.WATER.defaultBlockState().setValue(LiquidBlock.LEVEL, 3)), 0, 15, true),
                scenario("lava", 5, Map.of(new BlockPos(81, 1, 1), Blocks.LAVA.defaultBlockState()), 0, 0, true),
                scenario("emissive", 6, Map.of(new BlockPos(97, 1, 1), Blocks.TORCH.defaultBlockState()), 0, 0, false)
        );
    }

    private static Scenario scenario(
            String name,
            int sectionX,
            Map<BlockPos, BlockState> blocks,
            int blockLight,
            int skyLight,
            boolean ambientOcclusion
    ) {
        return new Scenario(name, new SectionKey(sectionX, 0, 0), Map.copyOf(blocks), blockLight, skyLight, ambientOcclusion);
    }

    private static Path externalOutputDirectory() throws Exception {
        String configured = System.getProperty(OUTPUT_DIRECTORY_PROPERTY);
        if (configured == null || configured.isBlank()) {
            throw new IllegalArgumentException("set -D" + OUTPUT_DIRECTORY_PROPERTY + " to an absolute directory outside the repository");
        }
        Path configuredPath = Path.of(configured);
        if (!configuredPath.isAbsolute()) {
            throw new IllegalArgumentException("oracle output directory must be absolute: " + configured);
        }
        Path output = configuredPath.normalize();
        Path repository = Path.of(System.getProperty("user.dir")).toAbsolutePath().normalize();
        if (output.startsWith(repository)) {
            throw new IllegalArgumentException("oracle output directory must be outside repository: " + output);
        }
        Files.createDirectories(output);
        Path resolvedOutput = output.toRealPath();
        Path resolvedRepository = repository.toRealPath();
        if (resolvedOutput.startsWith(resolvedRepository)) {
            throw new IllegalArgumentException("oracle output directory resolves inside repository: " + resolvedOutput);
        }
        return resolvedOutput;
    }

    private static void writeAtomically(Path destination, SectionRenderTrace trace) throws Exception {
        Path directory = destination.getParent();
        Path temporary = Files.createTempFile(directory, destination.getFileName().toString(), ".tmp");
        try {
            try (OutputStream output = Files.newOutputStream(temporary)) {
                SectionRenderTraceCodec.write(trace, output);
            }
            try {
                Files.move(temporary, destination, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (java.nio.file.AtomicMoveNotSupportedException unsupported) {
                Files.move(temporary, destination, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private static void verifyRoundTrip(Path source, SectionRenderTrace expected) throws Exception {
        try (InputStream input = Files.newInputStream(source)) {
            SectionRenderTrace actual = SectionRenderTraceCodec.read(input);
            if (actual.formatVersion() != expected.formatVersion()
                    || actual.source() != expected.source()
                    || !actual.key().equals(expected.key())
                    || actual.contentRevision() != expected.contentRevision()
                    || actual.quads().size() != expected.quads().size()) {
                throw new IllegalStateException("headless oracle trace round-trip metadata mismatch: " + source);
            }
            for (int index = 0; index < expected.quads().size(); index++) {
                SectionRenderTrace.Quad left = expected.quads().get(index);
                SectionRenderTrace.Quad right = actual.quads().get(index);
                if (left.layer() != right.layer()
                        || left.blockStateId() != right.blockStateId()
                        || left.textureId() != right.textureId()
                        || left.materialFlags() != right.materialFlags()
                        || left.normalOct16() != right.normalOct16()
                        || !Arrays.equals(left.positions(), right.positions())
                        || !Arrays.equals(left.uv0(), right.uv0())
                        || !Arrays.equals(left.colors(), right.colors())
                        || !Arrays.equals(left.lightmaps(), right.lightmaps())) {
                    throw new IllegalStateException("headless oracle trace round-trip payload mismatch at quad " + index + ": " + source);
                }
            }
        }
    }

    private static void verifyFlowingWaterProducesDistinctGeometry(
            SectionRenderTrace stillWater,
            SectionRenderTrace flowingWater
    ) {
        if (stillWater == null || flowingWater == null) {
            throw new IllegalStateException("headless oracle fluid scenarios were not both produced");
        }
        if (stillWater.quads().size() != flowingWater.quads().size()) {
            return;
        }
        for (int index = 0; index < stillWater.quads().size(); index++) {
            SectionRenderTrace.Quad still = stillWater.quads().get(index);
            SectionRenderTrace.Quad flowing = flowingWater.quads().get(index);
            if (!Arrays.equals(still.positions(), flowing.positions())
                    || !Arrays.equals(still.uv0(), flowing.uv0())) {
                return;
            }
        }
        throw new IllegalStateException("flowing-water fixture produced the same geometry and UVs as still water");
    }

    private record Scenario(
            String name,
            SectionKey key,
            Map<BlockPos, BlockState> blocks,
            int blockLight,
            int skyLight,
            boolean ambientOcclusion
    ) {
    }
}
