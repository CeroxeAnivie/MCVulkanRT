package top.ceroxe.mcvulkanrt.oracle;

import net.minecraft.SharedConstants;
import net.minecraft.client.ClientBootstrap;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import top.ceroxe.mcvulkanrt.renderer.oracle.ForwardColorComparator;
import top.ceroxe.mcvulkanrt.renderer.oracle.ForwardColorSnapshot;
import top.ceroxe.mcvulkanrt.renderer.oracle.ForwardColorSnapshotCodec;
import top.ceroxe.mcvulkanrt.renderer.oracle.OracleBaselineManifest;
import top.ceroxe.mcvulkanrt.renderer.rt.pipeline.RtFrameSnapshot;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionVoxelSnapshot;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionVoxelSnapshotCodec;

import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Comparator;
import javax.imageio.ImageIO;
import java.util.HashMap;
import java.util.Map;

/** Complete external MCVS -> target-Jar MCFC -> RT-format MCFC comparison check. */
public final class HeadlessVanillaSnapshotForwardColorExporterSelfTest {
    private static final String PREFIX = "mcvulkanrt.oracleForwardColor.";

    private HeadlessVanillaSnapshotForwardColorExporterSelfTest() {
    }

    public static void main(String[] args) throws Exception {
        System.setProperty("java.awt.headless", "true");
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        ClientBootstrap.bootstrap();
        Bootstrap.validate();
        Path directory = Files.createTempDirectory("mcvulkanrt-headless-forward-");
        Map<String, String> previous = new HashMap<>();
        try {
            Path snapshotFile = directory.resolve("stone.mcvs");
            Path vanillaFile = directory.resolve("stone-vanilla.mcfc");
            Path rtFile = directory.resolve("stone-rt.mcfc");
            Path manifestFile = directory.resolve("baseline.properties");
            try (OutputStream output = Files.newOutputStream(snapshotFile)) {
                SectionVoxelSnapshotCodec.write(stoneSnapshot(), output);
            }
            writeBaseline(manifestFile);
            set(previous, PREFIX + "baselineManifest", manifestFile.toString());
            set(previous, PREFIX + "snapshotFile", snapshotFile.toString());
            set(previous, PREFIX + "outputFile", vanillaFile.toString());
            set(previous, PREFIX + "clearRgba8", "0xff000000");
            HeadlessVanillaSnapshotForwardColorExporter.main(new String[0]);

            ForwardColorSnapshot vanilla = read(vanillaFile);
            int center = vanilla.rgba8()[32 * 64 + 32];
            if (center == 0xff00_0000 || (center & 0x00ff_ffff) == 0) {
                throw new AssertionError("exported Vanilla MCFC center pixel is not the controlled stone surface");
            }
            byte[] rtBytes = rgbaBytes(vanilla.rgba8());
            ForwardColorSnapshot rt = ForwardColorSnapshot.fromRtFrame(
                    RtFrameSnapshot.capture(rtBytes, vanilla.width(), vanilla.height(), vanilla.frameSequence()));
            try (OutputStream output = Files.newOutputStream(rtFile)) {
                ForwardColorSnapshotCodec.write(rt, output);
            }
            set(previous, PREFIX + "vanillaFile", vanillaFile.toString());
            set(previous, PREFIX + "rtFile", rtFile.toString());
            set(previous, PREFIX + "channelTolerance", "0");
            ForwardColorArtifactComparator.main(new String[0]);
            if (!ForwardColorComparator.compare(vanilla, rt, 0).matches()) {
                throw new AssertionError("RT frame conversion must preserve exported Vanilla RGBA exactly");
            }
            verifyFailureHeatmap(previous, directory, vanilla, rtFile);
        } finally {
            previous.forEach(HeadlessVanillaSnapshotForwardColorExporterSelfTest::restore);
            try (var paths = Files.walk(directory)) {
                paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                    try {
                        Files.deleteIfExists(path);
                    } catch (Exception failure) {
                        throw new AssertionError(failure);
                    }
                });
            }
        }
    }

    private static void verifyFailureHeatmap(
            Map<String, String> previous,
            Path directory,
            ForwardColorSnapshot vanilla,
            Path rtFile
    ) throws Exception {
        int changedPixel = 17;
        int[] pixels = vanilla.rgba8();
        pixels[changedPixel] ^= 0x0000_0008;
        try (OutputStream output = Files.newOutputStream(rtFile)) {
            ForwardColorSnapshotCodec.write(
                    new ForwardColorSnapshot(vanilla.frameSequence(), vanilla.width(), vanilla.height(), pixels),
                    output);
        }
        Path difference = directory.resolve("difference");
        set(previous, PREFIX + "differenceDirectory", difference.toString());
        try {
            ForwardColorArtifactComparator.main(new String[0]);
            throw new AssertionError("single-pixel final-color mismatch must fail comparison");
        } catch (AssertionError expected) {
            if (!expected.getMessage().contains("pixel=" + changedPixel)) {
                throw expected;
            }
        }
        String report = Files.readString(difference.resolve("forward-color-difference.txt"));
        if (!report.contains("pixel=" + changedPixel) || !report.contains("field=red")) {
            throw new AssertionError("forward difference report lost first pixel/channel identity");
        }
        var heatmap = ImageIO.read(difference.resolve("forward-color-difference.png").toFile());
        int marked = 0;
        for (int y = 0; y < heatmap.getHeight(); y++) {
            for (int x = 0; x < heatmap.getWidth(); x++) {
                if ((heatmap.getRGB(x, y) >>> 24) != 0) {
                    marked++;
                }
            }
        }
        if (marked != 1 || (heatmap.getRGB(changedPixel % vanilla.width(), changedPixel / vanilla.width()) >>> 24) == 0) {
            throw new AssertionError("forward heatmap must mark exactly the changed pixel");
        }
    }

    private static ForwardColorSnapshot read(Path path) throws Exception {
        try (InputStream input = Files.newInputStream(path)) {
            return ForwardColorSnapshotCodec.read(input);
        }
    }

    private static byte[] rgbaBytes(int[] pixels) {
        byte[] bytes = new byte[Math.multiplyExact(pixels.length, 4)];
        for (int pixel = 0; pixel < pixels.length; pixel++) {
            int rgba8 = pixels[pixel];
            int offset = pixel * 4;
            bytes[offset] = (byte) rgba8;
            bytes[offset + 1] = (byte) (rgba8 >>> 8);
            bytes[offset + 2] = (byte) (rgba8 >>> 16);
            bytes[offset + 3] = (byte) (rgba8 >>> 24);
        }
        return bytes;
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

    private static void set(Map<String, String> previous, String key, String value) {
        previous.putIfAbsent(key, System.getProperty(key));
        System.setProperty(key, value);
    }

    private static void restore(String key, String value) {
        if (value == null) {
            System.clearProperty(key);
        } else {
            System.setProperty(key, value);
        }
    }
}
