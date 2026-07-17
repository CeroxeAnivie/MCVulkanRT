package top.ceroxe.mcvulkanrt.oracle;

import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Comparator;
import net.minecraft.SharedConstants;
import net.minecraft.client.ClientBootstrap;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import top.ceroxe.mcvulkanrt.renderer.rt.pipeline.RtGBufferSnapshot;
import top.ceroxe.mcvulkanrt.renderer.rt.pipeline.RtGBufferSnapshotCodec;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionVoxelSnapshot;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionVoxelSnapshotCodec;
import top.ceroxe.mcvulkanrt.renderer.oracle.OracleBaselineManifest;

/** Complete external MCVS -> target-Jar semantic MCGB handoff check. */
public final class HeadlessVanillaSnapshotGBufferExporterSelfTest {
    private static final String PREFIX = "mcvulkanrt.oracleGBuffer.";

    private HeadlessVanillaSnapshotGBufferExporterSelfTest() {
    }

    public static void main(String[] args) throws Exception {
        System.setProperty("java.awt.headless", "true");
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        ClientBootstrap.bootstrap();
        Bootstrap.validate();
        Path directory = Files.createTempDirectory("mcvulkanrt-headless-gbuffer-");
        java.util.Map<String, String> previous = new java.util.HashMap<>();
        try {
            Path snapshotFile = directory.resolve("stone.mcvs");
            Path gBufferFile = directory.resolve("stone.mcgb");
            Path manifestFile = directory.resolve("baseline.properties");
            try (OutputStream output = Files.newOutputStream(snapshotFile)) {
                SectionVoxelSnapshotCodec.write(stoneSnapshot(), output);
            }
            set(previous, PREFIX + "snapshotFile", snapshotFile.toString());
            set(previous, PREFIX + "outputFile", gBufferFile.toString());
            writeBaseline(manifestFile);
            set(previous, PREFIX + "baselineManifest", manifestFile.toString());
            rejectTamperedBaseline(directory, manifestFile);
            HeadlessVanillaSnapshotGBufferExporter.main(new String[0]);
            RtGBufferSnapshot snapshot;
            try (InputStream input = Files.newInputStream(gBufferFile)) {
                snapshot = RtGBufferSnapshotCodec.read(input);
            }
            int center = 32 * 64 + 32;
            if (snapshot.materialIds()[center] != Block.getId(Blocks.STONE.defaultBlockState())
                    || Math.abs(snapshot.depth()[center] - 2.0F) > 0.001F
                    || snapshot.normalOct16()[center] != 0
                    || (snapshot.albedoRgba8()[center] & 0x00ff_ffff) == 0) {
                throw new AssertionError("exported Vanilla MCGB center pixel is not the controlled stone surface");
            }
            set(previous, PREFIX + "vanillaFile", gBufferFile.toString());
            set(previous, PREFIX + "rtFile", gBufferFile.toString());
            GBufferArtifactComparator.main(new String[0]);
        } finally {
            previous.forEach(HeadlessVanillaSnapshotGBufferExporterSelfTest::restore);
            try (var paths = Files.walk(directory)) {
                paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                    try { Files.deleteIfExists(path); } catch (Exception failure) { throw new AssertionError(failure); }
                });
            }
        }
    }

    private static void rejectTamperedBaseline(Path directory, Path validManifest) throws Exception {
        Path tampered = directory.resolve("tampered.properties");
        String content = Files.readString(validManifest).replaceFirst(
                "minecraftJarSha256=[0-9A-F]{64}",
                "minecraftJarSha256=" + "0".repeat(64));
        Files.writeString(tampered, content);
        try {
            OracleBaselineManifest.read(tampered);
            throw new AssertionError("tampered target Jar hash was accepted");
        } catch (java.io.IOException expected) {
            // Expected fail-fast boundary.
        }
    }

    private static void writeBaseline(Path path) throws Exception {
        Path jar = Path.of("D:\\local专用\\soft\\games\\mc\\HMCL\\.minecraft\\versions\\26.2-RT-TEST\\26.2-RT-TEST.jar");
        Path cfr = Path.of("<local-root>\\scratch\\mcvulkanrt-mc-26.2-RT-TEST-cfr");
        Path sectionCompiler = cfr.resolve("net/minecraft/client/renderer/chunk/SectionCompiler.java");
        Files.writeString(path, "formatVersion=1\n"
                + "minecraftJar=" + jar + '\n'
                + "minecraftJarSha256=" + OracleBaselineManifest.sha256(jar) + '\n'
                + "cfrDirectory=" + cfr + '\n'
                + "cfrSectionCompilerSha256=" + OracleBaselineManifest.sha256(sectionCompiler) + '\n'
                + "worldSeed=1\n"
                + "gameTime=6000\n"
                + "partialTicks=0.0\n"
                + "weather=CLEAR\n"
                + "randomSeed=2\n"
                + "width=64\n"
                + "height=64\n"
                + "cameraPosition=1.5,1.5,4.0\n"
                + "cameraForward=0,0,-1\n"
                + "cameraUp=0,1,0\n"
                + "verticalFovDegrees=70\n"
                + "cameraMediumId=0\n"
                + "fixedAnimationFrame=0\n"
                + "comparisonFields=all\n");
    }

    private static SectionVoxelSnapshot stoneSnapshot() {
        int count = SectionVoxelSnapshot.BLOCKS_PER_SECTION;
        int[] states = new int[count];
        Arrays.fill(states, Block.getId(Blocks.AIR.defaultBlockState()));
        states[SectionVoxelSnapshot.localBlockIndex(1, 1, 1)] = Block.getId(Blocks.STONE.defaultBlockState());
        return new SectionVoxelSnapshot(new SectionKey(0, 0, 0), states, new byte[count],
                new int[count], new byte[count], new byte[count], false, false);
    }

    private static void set(java.util.Map<String, String> previous, String key, String value) {
        previous.putIfAbsent(key, System.getProperty(key));
        System.setProperty(key, value);
    }

    private static void restore(String key, String value) {
        if (value == null) System.clearProperty(key); else System.setProperty(key, value);
    }
}
