package top.ceroxe.mcvulkanrt.oracle;

import net.minecraft.SharedConstants;
import net.minecraft.client.ClientBootstrap;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import top.ceroxe.mcvulkanrt.renderer.oracle.ForwardColorSnapshot;
import top.ceroxe.mcvulkanrt.renderer.oracle.ForwardColorSnapshotCodec;
import top.ceroxe.mcvulkanrt.renderer.oracle.OracleBaselineManifest;
import top.ceroxe.mcvulkanrt.renderer.oracle.VanillaLightmapArtifactCodec;
import top.ceroxe.mcvulkanrt.renderer.rt.pipeline.RtGBufferSnapshot;
import top.ceroxe.mcvulkanrt.renderer.rt.pipeline.RtGBufferSnapshotCodec;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionRenderTrace;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionRenderTraceCodec;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionVoxelSnapshot;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionVoxelSnapshotCodec;

import java.io.InputStream;
import java.io.OutputStream;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Properties;

/** End-to-end two-case validation for the one-process Headless Vanilla host. */
public final class HeadlessVanillaOracleHostSelfTest {
    private static final String REQUEST_PROPERTY = "mcvulkanrt.oracleHost.requestFile";

    private HeadlessVanillaOracleHostSelfTest() {
    }

    public static void main(String[] args) throws Exception {
        System.setProperty("java.awt.headless", "true");
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        ClientBootstrap.bootstrap();
        Bootstrap.validate();
        Path directory = Files.createTempDirectory("mcvulkanrt-oracle-host-");
        String previous = System.getProperty(REQUEST_PROPERTY);
        try {
            Path baseline = directory.resolve("baseline.properties");
            Path stone = directory.resolve("stone.mcvs");
            Path water = directory.resolve("water.mcvs");
            Path output = directory.resolve("output");
            Path request = directory.resolve("request.properties");
            Path lightmap = directory.resolve("daylight.mclm");
            writeBaseline(baseline);
            writeLightmap(lightmap);
            writeSnapshot(stone, snapshot(new SectionKey(0, 0, 0), Blocks.STONE.defaultBlockState()));
            writeSnapshot(water, snapshot(new SectionKey(1, 0, 0), Blocks.WATER.defaultBlockState()));
            Files.writeString(request, "formatVersion=1\n"
                    + "baselineManifest=" + baseline + '\n'
                    + "outputDirectory=" + output + '\n'
                    + "cases=stone,water\n"
                    + "case.stone.snapshot=" + stone + '\n'
                    + "case.stone.frameSequence=10\n"
                    + "case.stone.shadingMode=vanilla\n"
                    + "case.stone.lightmapFile=" + lightmap + '\n'
                    + "case.stone.chunkVisibility=1.0\n"
                    + "case.stone.fogRed=0.5\n"
                    + "case.stone.fogGreen=0.6\n"
                    + "case.stone.fogBlue=0.7\n"
                    + "case.stone.fogAlpha=0.0\n"
                    + "case.stone.environmentalStart=100\n"
                    + "case.stone.environmentalEnd=101\n"
                    + "case.stone.renderDistanceStart=100\n"
                    + "case.stone.renderDistanceEnd=101\n"
                    + "case.water.snapshot=" + water + '\n'
                    + "case.water.frameSequence=11\n"
                    + "case.water.cameraMediumId=1\n"
                    + "case.water.cameraPosition=17.5,1.4,4.0\n",
                    StandardCharsets.UTF_8);
            System.setProperty(REQUEST_PROPERTY, request.toString());
            HeadlessVanillaOracleHost.main(new String[0]);
            verifyResult(output, request, baseline, lightmap);
            failedRerunClearsPriorSuccess(directory, output, baseline, stone);
            rejectUnsafeCaseName(directory, baseline, stone);
        } finally {
            if (previous == null) {
                System.clearProperty(REQUEST_PROPERTY);
            } else {
                System.setProperty(REQUEST_PROPERTY, previous);
            }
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

    private static void verifyResult(Path output, Path request, Path baseline, Path lightmap) throws Exception {
        Path resultPath = output.resolve("oracle-host-result.properties");
        Properties result = new Properties();
        try (Reader reader = Files.newBufferedReader(resultPath, StandardCharsets.UTF_8)) {
            result.load(reader);
        }
        require("1".equals(result.getProperty("formatVersion")), "result version must be explicit");
        require("2".equals(result.getProperty("caseCount")), "result must cover the full request batch");
        require(OracleBaselineManifest.sha256(request).equals(result.getProperty("requestSha256")),
                "result must bind the exact request bytes");
        require(OracleBaselineManifest.sha256(baseline).equals(result.getProperty("baselineSha256")),
                "result must bind the verified baseline bytes");
        verifyCase(result, "stone", new SectionKey(0, 0, 0), 10L, 6);
        verifyCase(result, "water", new SectionKey(1, 0, 0), 11L, 1);
        require("vanilla".equals(result.getProperty("case.stone.shadingMode")),
                "stone must record full Vanilla shading mode");
        require(OracleBaselineManifest.sha256(lightmap).equals(result.getProperty("case.stone.lightmapSha256")),
                "full shading result must bind exact lightmap bytes");
        require("raw".equals(result.getProperty("case.water.shadingMode")),
                "water must record raw shading mode explicitly");
    }

    private static void verifyCase(
            Properties result,
            String name,
            SectionKey key,
            long sequence,
            int minimumQuads
    ) throws Exception {
        String prefix = "case." + name + ".";
        require((key.x() + "," + key.y() + "," + key.z()).equals(result.getProperty(prefix + "sectionKey")),
                name + " result must retain SectionKey");
        require(Long.toString(sequence).equals(result.getProperty(prefix + "frameSequence")),
                name + " result must retain frame sequence");
        int quads = Integer.parseInt(result.getProperty(prefix + "quadCount"));
        require(quads >= minimumQuads, name + " must emit expected geometry");

        Path tracePath = Path.of(result.getProperty(prefix + "traceFile"));
        Path gBufferPath = Path.of(result.getProperty(prefix + "gBufferFile"));
        Path forwardPath = Path.of(result.getProperty(prefix + "forwardColorFile"));
        require(OracleBaselineManifest.sha256(tracePath).equals(result.getProperty(prefix + "traceSha256")),
                name + " trace hash must match current bytes");
        require(OracleBaselineManifest.sha256(gBufferPath).equals(result.getProperty(prefix + "gBufferSha256")),
                name + " G-buffer hash must match current bytes");
        require(OracleBaselineManifest.sha256(forwardPath).equals(result.getProperty(prefix + "forwardColorSha256")),
                name + " forward hash must match current bytes");
        try (InputStream input = Files.newInputStream(tracePath)) {
            SectionRenderTrace trace = SectionRenderTraceCodec.read(input);
            require(trace.key().equals(key) && trace.quads().size() == quads,
                    name + " trace payload must match result metadata");
        }
        try (InputStream input = Files.newInputStream(gBufferPath)) {
            RtGBufferSnapshot gBuffer = RtGBufferSnapshotCodec.read(input);
            require(gBuffer.frameStateSequence() == sequence && gBuffer.width() == 64 && gBuffer.height() == 64,
                    name + " G-buffer payload must match result metadata");
            boolean hit = false;
            for (float depth : gBuffer.depth()) {
                hit |= Float.isFinite(depth);
            }
            require(hit, name + " G-buffer must contain visible geometry");
        }
        try (InputStream input = Files.newInputStream(forwardPath)) {
            ForwardColorSnapshot forward = ForwardColorSnapshotCodec.read(input);
            require(forward.frameSequence() == sequence && forward.width() == 64 && forward.height() == 64,
                    name + " forward payload must match result metadata");
        }
    }

    private static void writeLightmap(Path path) throws Exception {
        int[] packed = new int[256];
        Arrays.fill(packed, 0xffff_ffff);
        try (OutputStream output = Files.newOutputStream(path)) {
            VanillaLightmapArtifactCodec.write(packed, output);
        }
    }

    private static void rejectUnsafeCaseName(Path directory, Path baseline, Path snapshot) throws Exception {
        Path unsafeOutput = directory.resolve("unsafe-output");
        Path request = directory.resolve("unsafe-request.properties");
        Files.writeString(request, "formatVersion=1\n"
                + "baselineManifest=" + baseline + '\n'
                + "outputDirectory=" + unsafeOutput + '\n'
                + "cases=../escape\n"
                + "case.../escape.snapshot=" + snapshot + '\n', StandardCharsets.UTF_8);
        System.setProperty(REQUEST_PROPERTY, request.toString());
        try {
            HeadlessVanillaOracleHost.main(new String[0]);
            throw new AssertionError("unsafe case name must be rejected");
        } catch (IllegalArgumentException expected) {
            require(expected.getMessage().contains("safe file stems"),
                    "unsafe case rejection must identify filename contract");
        }
        require(!Files.exists(unsafeOutput.resolve("oracle-host-result.properties")),
                "rejected batch must never publish a success manifest");
    }

    private static void failedRerunClearsPriorSuccess(
            Path directory,
            Path output,
            Path baseline,
            Path snapshot
    ) throws Exception {
        Path request = directory.resolve("failed-rerun.properties");
        Files.writeString(request, "formatVersion=1\n"
                + "baselineManifest=" + baseline + '\n'
                + "outputDirectory=" + output + '\n'
                + "cases=broken\n"
                + "case.broken.snapshot=" + snapshot + '\n'
                + "case.broken.cameraForward=0,0,0\n", StandardCharsets.UTF_8);
        System.setProperty(REQUEST_PROPERTY, request.toString());
        try {
            HeadlessVanillaOracleHost.main(new String[0]);
            throw new AssertionError("invalid rerun must fail");
        } catch (IllegalArgumentException expected) {
            require(expected.getMessage().contains("cameraForward"),
                    "failed rerun must report its invalid camera");
        }
        require(!Files.exists(output.resolve("oracle-host-result.properties")),
                "failed rerun must remove a stale prior success manifest");
    }

    private static SectionVoxelSnapshot snapshot(SectionKey key, net.minecraft.world.level.block.state.BlockState state) {
        int count = SectionVoxelSnapshot.BLOCKS_PER_SECTION;
        int[] states = new int[count];
        Arrays.fill(states, Block.getId(Blocks.AIR.defaultBlockState()));
        int index = SectionVoxelSnapshot.localBlockIndex(1, 1, 1);
        states[index] = Block.getId(state);
        boolean fluid = !state.getFluidState().isEmpty();
        int[] fluidStates = new int[count];
        int[] fluidTypes = new int[count];
        byte[] mediumAmounts = new byte[count];
        if (fluid) {
            fluidStates[index] = Block.getId(state);
            fluidTypes[index] = Block.getId(state);
            mediumAmounts[index] = 8;
        }
        int[] mapColors = new int[count];
        mapColors[index] = SectionVoxelSnapshot.packMapColorAndLight(0, 15, 0);
        int[] tint0 = SectionVoxelSnapshot.defaultBlockTintLayerColors();
        if (fluid) {
            tint0[index] = 0x3f76e4;
        }
        int[] fluidMapColors = new int[count];
        fluidMapColors[index] = mapColors[index];
        byte[] shade = new byte[count];
        Arrays.fill(shade, (byte) 255);
        return new SectionVoxelSnapshot(
                key,
                states,
                fluidStates,
                fluidTypes,
                mediumAmounts,
                new byte[count],
                new byte[count],
                mapColors,
                tint0,
                SectionVoxelSnapshot.defaultBlockTintLayerColors(),
                SectionVoxelSnapshot.defaultBlockTintLayerColors(),
                SectionVoxelSnapshot.defaultBlockTintLayerColors(),
                fluidMapColors,
                new byte[count],
                new byte[count],
                shade,
                false,
                fluid
        );
    }

    private static void writeSnapshot(Path path, SectionVoxelSnapshot snapshot) throws Exception {
        try (OutputStream output = Files.newOutputStream(path)) {
            SectionVoxelSnapshotCodec.write(snapshot, output);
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
                + "comparisonFields=all\n", StandardCharsets.UTF_8);
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
