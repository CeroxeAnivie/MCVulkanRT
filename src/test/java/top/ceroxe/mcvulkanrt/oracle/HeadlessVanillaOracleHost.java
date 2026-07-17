package top.ceroxe.mcvulkanrt.oracle;

import net.minecraft.SharedConstants;
import net.minecraft.client.ClientBootstrap;
import net.minecraft.server.Bootstrap;
import top.ceroxe.mcvulkanrt.renderer.oracle.ForwardColorComparator;
import top.ceroxe.mcvulkanrt.renderer.oracle.ForwardColorSnapshot;
import top.ceroxe.mcvulkanrt.renderer.oracle.ForwardColorSnapshotCodec;
import top.ceroxe.mcvulkanrt.renderer.oracle.OracleBaselineManifest;
import top.ceroxe.mcvulkanrt.renderer.oracle.VanillaLightmapArtifactCodec;
import top.ceroxe.mcvulkanrt.renderer.rt.pipeline.RtGBufferComparator;
import top.ceroxe.mcvulkanrt.renderer.rt.pipeline.RtGBufferSnapshot;
import top.ceroxe.mcvulkanrt.renderer.rt.pipeline.RtGBufferSnapshotCodec;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionRenderTrace;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionRenderTraceCodec;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionRenderTraceComparator;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionVoxelSnapshot;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionVoxelSnapshotCodec;

import java.io.InputStream;
import java.io.OutputStream;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;

/**
 * One-process, no-window Vanilla Oracle host for a bounded batch of captured sections.
 *
 * <p>The result manifest is deliberately published last. A caller may treat its
 * absence as an incomplete batch even if an interrupted process left one or more
 * individually valid artifacts in the output directory.</p>
 */
public final class HeadlessVanillaOracleHost {
    private static final int REQUEST_VERSION = 1;
    private static final int RESULT_VERSION = 1;
    private static final int MAX_CASES = 256;
    private static final String REQUEST_PROPERTY = "mcvulkanrt.oracleHost.requestFile";

    private HeadlessVanillaOracleHost() {
    }

    public static void main(String[] args) throws Exception {
        Path requestPath = existingAbsoluteFile(System.getProperty(REQUEST_PROPERTY), REQUEST_PROPERTY);
        Request request = Request.read(requestPath);
        OracleBaselineManifest baseline = OracleBaselineManifest.read(request.baselineManifest());
        Files.createDirectories(request.outputDirectory());
        Path resultManifest = request.outputDirectory().resolve("oracle-host-result.properties");
        Files.deleteIfExists(resultManifest);

        System.setProperty("java.awt.headless", "true");
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        ClientBootstrap.bootstrap();
        Bootstrap.validate();

        List<CaseResult> results = new ArrayList<>(request.cases().size());
        try (HeadlessVanillaModelOracle.BakedModels models = HeadlessVanillaModelOracle.load(
                HeadlessVanillaModelOracle.AtlasConfiguration.deterministicDefaults())) {
            for (CaseInput input : request.cases()) {
                results.add(runCase(request.outputDirectory(), baseline, models, input));
            }
        }
        writeResultManifest(resultManifest, requestPath, request.baselineManifest(), results);
        System.out.println("headless vanilla oracle host passed: cases=" + results.size()
                + ", result=" + resultManifest);
    }

    private static CaseResult runCase(
            Path outputDirectory,
            OracleBaselineManifest baseline,
            HeadlessVanillaModelOracle.BakedModels models,
            CaseInput input
    ) throws Exception {
        SectionVoxelSnapshot snapshot;
        try (InputStream stream = Files.newInputStream(input.snapshot())) {
            snapshot = SectionVoxelSnapshotCodec.read(stream);
        }
        HeadlessVanillaSectionOracle.OwnedTrace owned = HeadlessVanillaSectionOracle.compileOwnedSnapshot(
                models, snapshot, input.ambientOcclusion());
        SectionRenderTrace trace = owned.canonical();
        HeadlessVanillaSemanticRasterizer.Camera camera = camera(
                input.cameraPosition(), input.cameraForward(), input.cameraUp(), baseline.verticalFovDegrees());
        RtGBufferSnapshot gBuffer = HeadlessVanillaSectionOracle.rasterizeOwnedBlocks(
                owned, camera, baseline.width(), baseline.height(), input.frameSequence(),
                input.cameraMediumId(), baseline.fixedAnimationFrame());
        ForwardColorSnapshot forward = HeadlessVanillaSectionOracle.rasterizeForwardColor(
                owned, camera, baseline.width(), baseline.height(), input.frameSequence(),
                baseline.fixedAnimationFrame(), input.clearRgba8(), input.shading());

        Path tracePath = outputDirectory.resolve(input.name() + ".mcrt");
        Path gBufferPath = outputDirectory.resolve(input.name() + ".mcgb");
        Path forwardPath = outputDirectory.resolve(input.name() + ".mcfc");
        writeAtomically(tracePath, output -> SectionRenderTraceCodec.write(trace, output));
        writeAtomically(gBufferPath, output -> RtGBufferSnapshotCodec.write(gBuffer, output));
        writeAtomically(forwardPath, output -> ForwardColorSnapshotCodec.write(forward, output));

        try (InputStream stream = Files.newInputStream(tracePath)) {
            SectionRenderTrace decoded = SectionRenderTraceCodec.read(stream);
            if (!SectionRenderTraceComparator.compare(
                    trace, decoded, SectionRenderTraceComparator.Policy.full()).matches()) {
                throw new IllegalStateException(input.name() + " trace failed post-publish verification");
            }
        }
        try (InputStream stream = Files.newInputStream(gBufferPath)) {
            if (!RtGBufferComparator.compare(gBuffer, RtGBufferSnapshotCodec.read(stream), 0.0F).matches()) {
                throw new IllegalStateException(input.name() + " G-buffer failed post-publish verification");
            }
        }
        try (InputStream stream = Files.newInputStream(forwardPath)) {
            if (!ForwardColorComparator.compare(forward, ForwardColorSnapshotCodec.read(stream), 0).matches()) {
                throw new IllegalStateException(input.name() + " forward color failed post-publish verification");
            }
        }
        return new CaseResult(
                input.name(), snapshot, trace.quads().size(), input.frameSequence(), input.shadingMode(),
                input.lightmapFile(), input.lightmapSha256(),
                tracePath, OracleBaselineManifest.sha256(tracePath),
                gBufferPath, OracleBaselineManifest.sha256(gBufferPath),
                forwardPath, OracleBaselineManifest.sha256(forwardPath));
    }

    private static void writeResultManifest(
            Path output,
            Path request,
            Path baseline,
            List<CaseResult> results
    ) throws Exception {
        Properties properties = new Properties();
        properties.setProperty("formatVersion", Integer.toString(RESULT_VERSION));
        properties.setProperty("requestFile", request.toString());
        properties.setProperty("requestSha256", OracleBaselineManifest.sha256(request));
        properties.setProperty("baselineManifest", baseline.toString());
        properties.setProperty("baselineSha256", OracleBaselineManifest.sha256(baseline));
        properties.setProperty("caseCount", Integer.toString(results.size()));
        for (CaseResult result : results) {
            String prefix = "case." + result.name() + ".";
            properties.setProperty(prefix + "sectionKey", result.snapshot().key().x() + ","
                    + result.snapshot().key().y() + "," + result.snapshot().key().z());
            properties.setProperty(prefix + "quadCount", Integer.toString(result.quadCount()));
            properties.setProperty(prefix + "frameSequence", Long.toString(result.frameSequence()));
            properties.setProperty(prefix + "shadingMode", result.shadingMode());
            if (result.lightmapFile() != null) {
                properties.setProperty(prefix + "lightmapFile", result.lightmapFile().toString());
                properties.setProperty(prefix + "lightmapSha256", result.lightmapSha256());
            }
            properties.setProperty(prefix + "traceFile", result.trace().toString());
            properties.setProperty(prefix + "traceSha256", result.traceSha256());
            properties.setProperty(prefix + "gBufferFile", result.gBuffer().toString());
            properties.setProperty(prefix + "gBufferSha256", result.gBufferSha256());
            properties.setProperty(prefix + "forwardColorFile", result.forwardColor().toString());
            properties.setProperty(prefix + "forwardColorSha256", result.forwardColorSha256());
        }
        writeAtomically(output, stream -> {
            try (Writer writer = new java.io.OutputStreamWriter(stream, StandardCharsets.UTF_8)) {
                properties.store(writer, "MCVulkanRT headless Vanilla Oracle result");
            }
        });
    }

    private static HeadlessVanillaSemanticRasterizer.Camera camera(
            double[] position,
            double[] forwardInput,
            double[] upInput,
            double verticalFovDegrees
    ) {
        double[] forward = normalize(forwardInput, "cameraForward");
        double[] right = normalize(cross(forward, normalize(upInput, "cameraUp")), "cameraRight");
        double[] up = cross(right, forward);
        return new HeadlessVanillaSemanticRasterizer.Camera(
                position[0], position[1], position[2],
                forward[0], forward[1], forward[2],
                right[0], right[1], right[2],
                up[0], up[1], up[2],
                Math.toRadians(verticalFovDegrees), 0.001);
    }

    private static double[] normalize(double[] vector, String name) {
        double length = Math.sqrt(vector[0] * vector[0] + vector[1] * vector[1] + vector[2] * vector[2]);
        if (!(length > 1.0e-9)) throw new IllegalArgumentException(name + " must not be zero or parallel");
        return new double[]{vector[0] / length, vector[1] / length, vector[2] / length};
    }

    private static double[] cross(double[] left, double[] right) {
        return new double[]{
                left[1] * right[2] - left[2] * right[1],
                left[2] * right[0] - left[0] * right[2],
                left[0] * right[1] - left[1] * right[0]
        };
    }

    private static Path existingAbsoluteFile(String value, String name) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException("set -D" + name);
        Path path = Path.of(value);
        if (!path.isAbsolute() || !Files.isRegularFile(path)) {
            throw new IllegalArgumentException(name + " must be an existing absolute file");
        }
        return path.toAbsolutePath().normalize();
    }

    private static Path externalOutputDirectory(String value) throws Exception {
        if (value == null || value.isBlank()) throw new IllegalArgumentException("outputDirectory is required");
        Path source = Path.of(value);
        if (!source.isAbsolute()) throw new IllegalArgumentException("outputDirectory must be absolute");
        Path output = source.toAbsolutePath().normalize();
        Path repository = Path.of(System.getProperty("user.dir")).toAbsolutePath().normalize();
        if (output.startsWith(repository)) throw new IllegalArgumentException("outputDirectory must be outside repository");
        Path existingParent = output;
        while (existingParent != null && !Files.exists(existingParent)) {
            existingParent = existingParent.getParent();
        }
        if (existingParent == null || existingParent.toRealPath().startsWith(repository.toRealPath())) {
            throw new IllegalArgumentException("outputDirectory resolves inside repository");
        }
        return output;
    }

    private static void writeAtomically(Path target, StreamWriter writer) throws Exception {
        Files.createDirectories(target.getParent());
        Path temporary = Files.createTempFile(target.getParent(), target.getFileName().toString(), ".tmp");
        try {
            try (OutputStream output = Files.newOutputStream(temporary)) {
                writer.write(output);
            }
            try {
                Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (java.nio.file.AtomicMoveNotSupportedException ignored) {
                Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private record Request(Path baselineManifest, Path outputDirectory, List<CaseInput> cases) {
        private static Request read(Path path) throws Exception {
            Map<String, String> properties = readStrictProperties(path);
            if (integer(properties, "formatVersion") != REQUEST_VERSION) {
                throw new IllegalArgumentException("unsupported Oracle host request version");
            }
            Path baseline = existingAbsoluteFile(required(properties, "baselineManifest"), "baselineManifest");
            Path output = externalOutputDirectory(required(properties, "outputDirectory"));
            String[] names = required(properties, "cases").split(",", -1);
            if (names.length == 0 || names.length > MAX_CASES) {
                throw new IllegalArgumentException("case count must be in [1, " + MAX_CASES + "]");
            }
            OracleBaselineManifest manifest = OracleBaselineManifest.read(baseline);
            Map<String, CaseInput> inputs = new LinkedHashMap<>();
            for (String rawName : names) {
                String name = rawName.trim();
                if (!name.matches("[a-z0-9][a-z0-9._-]{0,63}") || inputs.containsKey(name)) {
                    throw new IllegalArgumentException("case names must be unique safe file stems: " + name);
                }
                String prefix = "case." + name + ".";
                Path snapshot = existingAbsoluteFile(required(properties, prefix + "snapshot"), prefix + "snapshot");
                long sequence = longValue(properties, prefix + "frameSequence", inputs.size());
                if (sequence < 0L) throw new IllegalArgumentException(prefix + "frameSequence must not be negative");
                int medium = integer(properties, prefix + "cameraMediumId", manifest.cameraMediumId());
                if (medium < 0 || medium > 255) throw new IllegalArgumentException(prefix + "cameraMediumId outside [0, 255]");
                String shadingMode = properties.getOrDefault(prefix + "shadingMode", "raw").trim();
                ShadingInput shading = switch (shadingMode) {
                    case "raw" -> ShadingInput.raw();
                    case "vanilla" -> vanillaShading(properties, prefix);
                    default -> throw new IllegalArgumentException(prefix + "shadingMode must be raw or vanilla");
                };
                inputs.put(name, new CaseInput(
                        name,
                        snapshot,
                        sequence,
                        medium,
                        booleanValue(properties, prefix + "ambientOcclusion", true),
                        unsignedInt(properties, prefix + "clearRgba8", 0xff00_0000),
                        shadingMode,
                        shading.path(),
                        shading.sha256(),
                        shading.shading(),
                        vector(properties, prefix + "cameraPosition", manifest.cameraPosition()),
                        vector(properties, prefix + "cameraForward", manifest.cameraForward()),
                        vector(properties, prefix + "cameraUp", manifest.cameraUp())));
            }
            return new Request(baseline, output, List.copyOf(inputs.values()));
        }

        private static ShadingInput vanillaShading(Map<String, String> properties, String prefix) throws Exception {
            Path lightmap = existingAbsoluteFile(required(properties, prefix + "lightmapFile"), prefix + "lightmapFile");
            int[] packed;
            try (InputStream input = Files.newInputStream(lightmap)) {
                packed = VanillaLightmapArtifactCodec.read(input);
            }
            HeadlessVanillaSemanticRasterizer.ForwardShading shading =
                    new HeadlessVanillaSemanticRasterizer.ForwardShading(
                            packed,
                            finiteDouble(properties, prefix + "chunkVisibility"),
                            finiteDouble(properties, prefix + "fogRed"),
                            finiteDouble(properties, prefix + "fogGreen"),
                            finiteDouble(properties, prefix + "fogBlue"),
                            finiteDouble(properties, prefix + "fogAlpha"),
                            finiteDouble(properties, prefix + "environmentalStart"),
                            finiteDouble(properties, prefix + "environmentalEnd"),
                            finiteDouble(properties, prefix + "renderDistanceStart"),
                            finiteDouble(properties, prefix + "renderDistanceEnd")
                    );
            return new ShadingInput(lightmap, OracleBaselineManifest.sha256(lightmap), shading);
        }

        private static Map<String, String> readStrictProperties(Path path) throws Exception {
            Map<String, String> values = new LinkedHashMap<>();
            int lineNumber = 0;
            for (String rawLine : Files.readAllLines(path, StandardCharsets.UTF_8)) {
                lineNumber++;
                String line = rawLine.strip();
                if (line.isEmpty() || line.startsWith("#")) {
                    continue;
                }
                int separator = rawLine.indexOf('=');
                if (separator <= 0) {
                    throw new IllegalArgumentException("invalid request line " + lineNumber + ": " + rawLine);
                }
                String key = rawLine.substring(0, separator).strip();
                String value = rawLine.substring(separator + 1).strip();
                if (key.isEmpty() || value.isEmpty()) {
                    throw new IllegalArgumentException("empty request key/value at line " + lineNumber);
                }
                if (values.putIfAbsent(key, value) != null) {
                    throw new IllegalArgumentException("duplicate request key: " + key);
                }
            }
            return Map.copyOf(values);
        }

        private static String required(Map<String, String> properties, String key) {
            String value = properties.get(key);
            if (value == null || value.isBlank()) throw new IllegalArgumentException("missing " + key);
            return value.trim();
        }

        private static int integer(Map<String, String> properties, String key) {
            return Integer.parseInt(required(properties, key));
        }

        private static int integer(Map<String, String> properties, String key, int fallback) {
            String value = properties.get(key);
            return value == null ? fallback : Integer.parseInt(value.trim());
        }

        private static long longValue(Map<String, String> properties, String key, long fallback) {
            String value = properties.get(key);
            return value == null ? fallback : Long.parseLong(value.trim());
        }

        private static double finiteDouble(Map<String, String> properties, String key) {
            double value = Double.parseDouble(required(properties, key));
            if (!Double.isFinite(value)) throw new IllegalArgumentException(key + " must be finite");
            return value;
        }

        private static boolean booleanValue(Map<String, String> properties, String key, boolean fallback) {
            String value = properties.get(key);
            if (value == null) return fallback;
            if ("true".equalsIgnoreCase(value.trim())) return true;
            if ("false".equalsIgnoreCase(value.trim())) return false;
            throw new IllegalArgumentException(key + " must be true or false");
        }

        private static int unsignedInt(Map<String, String> properties, String key, int fallback) {
            String value = properties.get(key);
            return value == null ? fallback : (int) Long.decode(value.trim()).longValue();
        }

        private static double[] vector(Map<String, String> properties, String key, double[] fallback) {
            String value = properties.get(key);
            if (value == null) return fallback.clone();
            String[] components = value.split(",", -1);
            if (components.length != 3) throw new IllegalArgumentException(key + " must be x,y,z");
            double[] result = new double[3];
            for (int index = 0; index < result.length; index++) {
                result[index] = Double.parseDouble(components[index].trim());
                if (!Double.isFinite(result[index])) throw new IllegalArgumentException(key + " must be finite");
            }
            return result;
        }
    }

    private record CaseInput(
            String name,
            Path snapshot,
            long frameSequence,
            int cameraMediumId,
            boolean ambientOcclusion,
            int clearRgba8,
            String shadingMode,
            Path lightmapFile,
            String lightmapSha256,
            HeadlessVanillaSemanticRasterizer.ForwardShading shading,
            double[] cameraPosition,
            double[] cameraForward,
            double[] cameraUp
    ) {
        private CaseInput {
            cameraPosition = cameraPosition.clone();
            cameraForward = cameraForward.clone();
            cameraUp = cameraUp.clone();
        }

        @Override public double[] cameraPosition() { return cameraPosition.clone(); }
        @Override public double[] cameraForward() { return cameraForward.clone(); }
        @Override public double[] cameraUp() { return cameraUp.clone(); }
    }

    private record CaseResult(
            String name,
            SectionVoxelSnapshot snapshot,
            int quadCount,
            long frameSequence,
            String shadingMode,
            Path lightmapFile,
            String lightmapSha256,
            Path trace,
            String traceSha256,
            Path gBuffer,
            String gBufferSha256,
            Path forwardColor,
            String forwardColorSha256
    ) {
    }

    private record ShadingInput(
            Path path,
            String sha256,
            HeadlessVanillaSemanticRasterizer.ForwardShading shading
    ) {
        private static ShadingInput raw() {
            return new ShadingInput(null, null, null);
        }
    }

    @FunctionalInterface
    private interface StreamWriter {
        void write(OutputStream output) throws Exception;
    }
}
