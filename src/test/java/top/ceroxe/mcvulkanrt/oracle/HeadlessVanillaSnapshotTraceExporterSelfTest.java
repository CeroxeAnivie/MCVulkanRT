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
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionRenderTrace;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionRenderTraceCodec;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionVoxelSnapshot;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionVoxelSnapshotCodec;

/** Verifies the on-disk runtime-snapshot to isolated-vanilla-trace handoff. */
public final class HeadlessVanillaSnapshotTraceExporterSelfTest {
    private HeadlessVanillaSnapshotTraceExporterSelfTest() {
    }

    public static void main(String[] args) throws Exception {
        System.setProperty("java.awt.headless", "true");
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        ClientBootstrap.bootstrap();
        Bootstrap.validate();
        Path directory = Files.createTempDirectory("mcvulkanrt-headless-snapshot-");
        String oldSnapshot = System.getProperty("mcvulkanrt.oracleTrace.snapshotFile");
        String oldOutput = System.getProperty("mcvulkanrt.oracleTrace.outputFile");
        String oldOutputMode = System.getProperty("mcvulkanrt.oracleTrace.outputMode");
        try {
            Path snapshotPath = directory.resolve("stone.mcvs");
            Path tracePath = directory.resolve("stone.mcrt");
            try (OutputStream output = Files.newOutputStream(snapshotPath)) {
                SectionVoxelSnapshotCodec.write(stoneSnapshot(), output);
            }
            System.setProperty("mcvulkanrt.oracleTrace.snapshotFile", snapshotPath.toString());
            System.setProperty("mcvulkanrt.oracleTrace.outputFile", tracePath.toString());
            System.setProperty("mcvulkanrt.oracleTrace.outputMode", "canonical");
            HeadlessVanillaSnapshotTraceExporter.main(new String[0]);
            try (InputStream input = Files.newInputStream(tracePath)) {
                SectionRenderTrace trace = SectionRenderTraceCodec.read(input);
                if (trace.quads().size() != 6) {
                    throw new AssertionError("snapshot exporter expected six stone quads, got " + trace.quads().size());
                }
                if (trace.quads().stream().anyMatch(
                        quad -> quad.sourceBlockIndex() != SectionVoxelSnapshot.localBlockIndex(1, 1, 1))) {
                    throw new AssertionError("canonical snapshot exporter must retain exact block ownership");
                }
                if (trace.quads().stream().anyMatch(quad -> quad.faceDirection() == SectionRenderTrace.UNKNOWN)) {
                    throw new AssertionError("canonical block-model trace must retain face ownership");
                }
            }
            Path rawTracePath = directory.resolve("stone-raw.mcrt");
            System.setProperty("mcvulkanrt.oracleTrace.outputFile", rawTracePath.toString());
            System.setProperty("mcvulkanrt.oracleTrace.outputMode", "raw");
            HeadlessVanillaSnapshotTraceExporter.main(new String[0]);
            try (InputStream input = Files.newInputStream(rawTracePath)) {
                SectionRenderTrace raw = SectionRenderTraceCodec.read(input);
                if (raw.quads().stream().anyMatch(
                        quad -> quad.sourceBlockIndex() != SectionRenderTrace.UNKNOWN)) {
                    throw new AssertionError("raw authoritative MeshData trace must not invent erased ownership");
                }
            }
        } finally {
            restoreProperty("mcvulkanrt.oracleTrace.snapshotFile", oldSnapshot);
            restoreProperty("mcvulkanrt.oracleTrace.outputFile", oldOutput);
            restoreProperty("mcvulkanrt.oracleTrace.outputMode", oldOutputMode);
            try (var paths = Files.walk(directory)) {
                paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                    try { Files.deleteIfExists(path); } catch (Exception failure) { throw new AssertionError(failure); }
                });
            }
        }
    }

    private static SectionVoxelSnapshot stoneSnapshot() {
        int count = SectionVoxelSnapshot.BLOCKS_PER_SECTION;
        int[] states = new int[count];
        Arrays.fill(states, Block.getId(Blocks.AIR.defaultBlockState()));
        states[SectionVoxelSnapshot.localBlockIndex(1, 1, 1)] = Block.getId(Blocks.STONE.defaultBlockState());
        return new SectionVoxelSnapshot(new SectionKey(0, 0, 0), states, new byte[count],
                new int[count], new byte[count], new byte[count], false, false);
    }

    private static void restoreProperty(String key, String previous) {
        if (previous == null) System.clearProperty(key); else System.setProperty(key, previous);
    }
}
