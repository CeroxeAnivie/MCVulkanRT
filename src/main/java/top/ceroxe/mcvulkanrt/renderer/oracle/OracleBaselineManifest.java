package top.ceroxe.mcvulkanrt.renderer.oracle;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Strict cross-process baseline for reproducible Vanilla/RT Oracle runs. */
public record OracleBaselineManifest(
        int formatVersion,
        Path minecraftJar,
        String minecraftJarSha256,
        Path cfrDirectory,
        String cfrSectionCompilerSha256,
        List<HashedPath> resourcePacks,
        long worldSeed,
        long gameTime,
        float partialTicks,
        Weather weather,
        long randomSeed,
        int width,
        int height,
        double[] cameraPosition,
        double[] cameraForward,
        double[] cameraUp,
        double verticalFovDegrees,
        int cameraMediumId,
        int fixedAnimationFrame,
        String comparisonFields
) {
    public static final int FORMAT_VERSION = 1;
    private static final String CFR_SECTION_COMPILER = "net/minecraft/client/renderer/chunk/SectionCompiler.java";

    public OracleBaselineManifest {
        if (formatVersion != FORMAT_VERSION) throw new IllegalArgumentException("unsupported Oracle baseline version");
        minecraftJar = absoluteFile(minecraftJar, "minecraftJar");
        minecraftJarSha256 = sha256Text(minecraftJarSha256, "minecraftJarSha256");
        cfrDirectory = absoluteDirectory(cfrDirectory, "cfrDirectory");
        cfrSectionCompilerSha256 = sha256Text(cfrSectionCompilerSha256, "cfrSectionCompilerSha256");
        resourcePacks = List.copyOf(Objects.requireNonNull(resourcePacks, "resourcePacks"));
        if (gameTime < 0L || fixedAnimationFrame < 0 || cameraMediumId < 0 || cameraMediumId > 255) {
            throw new IllegalArgumentException("baseline temporal/medium values are outside their domains");
        }
        if (!Float.isFinite(partialTicks) || partialTicks < 0.0F || partialTicks > 1.0F) {
            throw new IllegalArgumentException("partialTicks must be in [0, 1]");
        }
        weather = Objects.requireNonNull(weather, "weather");
        if (width <= 0 || height <= 0) throw new IllegalArgumentException("viewport must be positive");
        cameraPosition = vector(cameraPosition, "cameraPosition", false);
        cameraForward = vector(cameraForward, "cameraForward", true);
        cameraUp = vector(cameraUp, "cameraUp", true);
        double parallel = Math.abs(dot(cameraForward, cameraUp));
        if (parallel > 0.999_999) throw new IllegalArgumentException("camera forward and up must not be parallel");
        if (!Double.isFinite(verticalFovDegrees) || verticalFovDegrees <= 0.0 || verticalFovDegrees >= 180.0) {
            throw new IllegalArgumentException("vertical FOV must be in (0, 180)");
        }
        if (!("geometry".equals(comparisonFields) || "all".equals(comparisonFields))) {
            throw new IllegalArgumentException("comparisonFields must be geometry or all");
        }
    }

    @Override public double[] cameraPosition() { return cameraPosition.clone(); }
    @Override public double[] cameraForward() { return cameraForward.clone(); }
    @Override public double[] cameraUp() { return cameraUp.clone(); }

    public static OracleBaselineManifest read(Path path) throws IOException {
        Path manifest = absoluteFile(path, "manifest");
        Map<String, String> values = new LinkedHashMap<>();
        List<HashedPath> packs = new ArrayList<>();
        for (String rawLine : Files.readAllLines(manifest, StandardCharsets.UTF_8)) {
            String line = rawLine.strip();
            if (line.isEmpty() || line.startsWith("#")) continue;
            int separator = line.indexOf('=');
            if (separator <= 0) throw new IOException("invalid Oracle baseline line: " + rawLine);
            String key = line.substring(0, separator);
            String value = line.substring(separator + 1);
            if ("resourcePack".equals(key)) {
                int hashSeparator = value.lastIndexOf('|');
                if (hashSeparator <= 0) throw new IOException("resourcePack must be absolutePath|sha256");
                packs.add(new HashedPath(Path.of(value.substring(0, hashSeparator)), value.substring(hashSeparator + 1)));
            } else if (values.putIfAbsent(key, value) != null) {
                throw new IOException("duplicate Oracle baseline key: " + key);
            }
        }
        try {
            OracleBaselineManifest result = new OracleBaselineManifest(
                    integer(values, "formatVersion"),
                    Path.of(required(values, "minecraftJar")), required(values, "minecraftJarSha256"),
                    Path.of(required(values, "cfrDirectory")), required(values, "cfrSectionCompilerSha256"),
                    packs,
                    longValue(values, "worldSeed"), longValue(values, "gameTime"),
                    Float.parseFloat(required(values, "partialTicks")),
                    Weather.valueOf(required(values, "weather")),
                    longValue(values, "randomSeed"), integer(values, "width"), integer(values, "height"),
                    parseVector(required(values, "cameraPosition")),
                    parseVector(required(values, "cameraForward")),
                    parseVector(required(values, "cameraUp")),
                    Double.parseDouble(required(values, "verticalFovDegrees")),
                    integer(values, "cameraMediumId"), integer(values, "fixedAnimationFrame"),
                    required(values, "comparisonFields"));
            result.verifyFiles();
            return result;
        } catch (IllegalArgumentException failure) {
            throw new IOException("invalid Oracle baseline manifest " + manifest, failure);
        }
    }

    public void verifyFiles() throws IOException {
        verifyHash(minecraftJar, minecraftJarSha256, "Minecraft Jar");
        verifyHash(cfrDirectory.resolve(CFR_SECTION_COMPILER.replace('/', java.io.File.separatorChar)),
                cfrSectionCompilerSha256, "CFR SectionCompiler");
        for (HashedPath pack : resourcePacks) verifyHash(pack.path(), pack.sha256(), "resource pack");
    }

    public void applyGBufferSystemProperties() {
        set("mcvulkanrt.oracleGBuffer.width", Integer.toString(width));
        set("mcvulkanrt.oracleGBuffer.height", Integer.toString(height));
        set("mcvulkanrt.oracleGBuffer.cameraPosition", formatVector(cameraPosition));
        set("mcvulkanrt.oracleGBuffer.cameraForward", formatVector(cameraForward));
        set("mcvulkanrt.oracleGBuffer.cameraUp", formatVector(cameraUp));
        set("mcvulkanrt.oracleGBuffer.verticalFovDegrees", Double.toString(verticalFovDegrees));
        set("mcvulkanrt.oracleGBuffer.cameraMediumId", Integer.toString(cameraMediumId));
        set("mcvulkanrt.oracleGBuffer.fixedAnimationFrame", Integer.toString(fixedAnimationFrame));
        set("mcvulkanrt.oracleGBuffer.fields", comparisonFields);
    }

    public void applyForwardColorSystemProperties() {
        set("mcvulkanrt.oracleForwardColor.width", Integer.toString(width));
        set("mcvulkanrt.oracleForwardColor.height", Integer.toString(height));
        set("mcvulkanrt.oracleForwardColor.cameraPosition", formatVector(cameraPosition));
        set("mcvulkanrt.oracleForwardColor.cameraForward", formatVector(cameraForward));
        set("mcvulkanrt.oracleForwardColor.cameraUp", formatVector(cameraUp));
        set("mcvulkanrt.oracleForwardColor.verticalFovDegrees", Double.toString(verticalFovDegrees));
        set("mcvulkanrt.oracleForwardColor.fixedAnimationFrame", Integer.toString(fixedAnimationFrame));
    }

    private static void set(String property, String value) {
        String existing = System.getProperty(property);
        if (existing != null && !existing.equals(value)) {
            throw new IllegalStateException(property + " conflicts with verified Oracle baseline");
        }
        System.setProperty(property, value);
    }

    private static void verifyHash(Path path, String expected, String label) throws IOException {
        String actual = sha256(path);
        if (!expected.equals(actual)) throw new IOException(label + " SHA-256 mismatch: " + path + ", expected=" + expected + ", actual=" + actual);
    }

    public static String sha256(Path path) throws IOException {
        Path file = absoluteFile(path, "hashed file");
        MessageDigest digest;
        try { digest = MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
        try (InputStream input = Files.newInputStream(file)) {
            byte[] buffer = new byte[64 * 1024];
            for (int read; (read = input.read(buffer)) >= 0; ) if (read > 0) digest.update(buffer, 0, read);
        }
        return HexFormat.of().withUpperCase().formatHex(digest.digest());
    }

    private static String required(Map<String, String> values, String key) { String value = values.get(key); if (value == null || value.isBlank()) throw new IllegalArgumentException("missing " + key); return value; }
    private static int integer(Map<String, String> values, String key) { return Integer.parseInt(required(values, key)); }
    private static long longValue(Map<String, String> values, String key) { return Long.parseLong(required(values, key)); }
    private static String sha256Text(String value, String name) { Objects.requireNonNull(value, name); String normalized = value.toUpperCase(java.util.Locale.ROOT); if (!normalized.matches("[0-9A-F]{64}")) throw new IllegalArgumentException(name + " must be SHA-256 hex"); return normalized; }
    private static Path absoluteFile(Path path, String name) { Objects.requireNonNull(path, name); Path normalized = path.toAbsolutePath().normalize(); if (!path.isAbsolute() || !Files.isRegularFile(normalized)) throw new IllegalArgumentException(name + " must be an existing absolute file"); return normalized; }
    private static Path absoluteDirectory(Path path, String name) { Objects.requireNonNull(path, name); Path normalized = path.toAbsolutePath().normalize(); if (!path.isAbsolute() || !Files.isDirectory(normalized)) throw new IllegalArgumentException(name + " must be an existing absolute directory"); return normalized; }
    private static double[] parseVector(String value) { String[] parts = value.split(",", -1); if (parts.length != 3) throw new IllegalArgumentException("vector must have three components"); return new double[]{Double.parseDouble(parts[0]), Double.parseDouble(parts[1]), Double.parseDouble(parts[2])}; }
    private static double[] vector(double[] values, String name, boolean normalize) { Objects.requireNonNull(values, name); if (values.length != 3) throw new IllegalArgumentException(name + " must have 3 components"); double[] copy = values.clone(); double lengthSquared = 0; for (double value : copy) { if (!Double.isFinite(value)) throw new IllegalArgumentException(name + " must be finite"); lengthSquared += value * value; } if (normalize) { if (!(lengthSquared > 1.0e-18)) throw new IllegalArgumentException(name + " must not be zero"); double length = Math.sqrt(lengthSquared); for (int index = 0; index < 3; index++) copy[index] /= length; } return copy; }
    private static double dot(double[] left, double[] right) { return left[0] * right[0] + left[1] * right[1] + left[2] * right[2]; }
    private static String formatVector(double[] values) { return values[0] + "," + values[1] + "," + values[2]; }

    public enum Weather { CLEAR, RAIN, THUNDER }

    public record HashedPath(Path path, String sha256) {
        public HashedPath { path = absoluteFile(path, "resourcePack"); sha256 = sha256Text(sha256, "resourcePackSha256"); }
    }
}
