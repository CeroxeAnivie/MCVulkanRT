package top.ceroxe.mcvulkanrt.renderer;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.Set;
import java.util.stream.Collectors;
import top.ceroxe.mcvulkanrt.semantic.PipelineState;
import top.ceroxe.rt.renderer.api.BindingKey;
import top.ceroxe.rt.renderer.api.BindingLayout;
import top.ceroxe.rt.renderer.api.BindingLayoutEntry;
import top.ceroxe.rt.renderer.api.BindingType;
import top.ceroxe.rt.renderer.api.RayTracingPipelineState;
import top.ceroxe.rt.renderer.api.RayTracingShaderGroup;
import top.ceroxe.rt.renderer.api.RenderResourceId;
import top.ceroxe.rt.renderer.api.ResourceVersion;
import top.ceroxe.rt.renderer.api.ShaderModule;
import top.ceroxe.rt.renderer.api.ShaderProgram;
import top.ceroxe.rt.renderer.api.ShaderReflection;
import top.ceroxe.rt.renderer.api.ShaderStage;

/**
 * Loads an explicit, content-addressed RT shader pack from a bounded UTF-8 manifest.
 *
 * <p>This loader is intentionally a resource boundary, not a shader translator.  The manifest
 * names complete SPIR-V ray stages and their reflected ABI.  Captured raster source is used only
 * to calculate the lookup key; a missing or malformed entry is rejected before a provider can
 * assemble a frame.  Entries are merged into one dispatch pipeline with one hit group per
 * captured-program key; raygen/miss modules must therefore be identical across entries.  The
 * compact properties format keeps this module dependency-free while still making every field
 * explicit and reviewable.</p>
 *
 * <p>Manifest shape (all fields are required unless marked optional):</p>
 * <pre>
 * version=1
 * identity=vanilla-pack
 * entries=&lt;sha256&gt;,...
 * entry.&lt;sha256&gt;.raygen=raygen.spv
 * entry.&lt;sha256&gt;.miss=miss.spv
 * entry.&lt;sha256&gt;.closestHit=closest-hit.spv
 * entry.&lt;sha256&gt;.anyHit=any-hit.spv                 # optional
 * entry.&lt;sha256&gt;.bindings=0:0|READ_WRITE_STORAGE_TEXTURE|1|RAY_GENERATION|false;...
 * entry.&lt;sha256&gt;.outputBinding=0:0
 * entry.&lt;sha256&gt;.accelerationStructureBinding=0:1
 * entry.&lt;sha256&gt;.position=0|Position|0
 * entry.&lt;sha256&gt;.geometry=0:5|0:6|0:7        # vertex|index|metadata storage buffers
 * entry.&lt;sha256&gt;.buffers=Camera=0:2;Materials=0:3     # optional
 * entry.&lt;sha256&gt;.textures=Atlas=0:4/0:5                # optional
 * entry.&lt;sha256&gt;.recursionDepth=1
 * entry.&lt;sha256&gt;.pushConstantBytes=0
 * </pre>
 */
public final class RendererApiRtShaderPackLoader {
    public static final int MANIFEST_VERSION = 1;
    public static final long DEFAULT_MAXIMUM_MANIFEST_BYTES = 1L << 20;
    public static final int DEFAULT_MAXIMUM_ENTRIES = 4096;

    private RendererApiRtShaderPackLoader() {
    }

    public static RendererApiRtShaderPack load(Path manifest) throws IOException {
        return load(manifest, DEFAULT_MAXIMUM_MANIFEST_BYTES, RendererApiSpirvModuleLoader.DEFAULT_MAXIMUM_BYTES,
                DEFAULT_MAXIMUM_ENTRIES);
    }

    public static RendererApiRtShaderPack load(Path manifest, long maximumManifestBytes,
            int maximumModuleBytes, int maximumEntries) throws IOException {
        Objects.requireNonNull(manifest, "manifest");
        if (maximumManifestBytes < 64L || maximumModuleBytes < 20 || maximumEntries <= 0) {
            throw new IllegalArgumentException("invalid shader-pack loader limits");
        }
        Path normalizedManifest = manifest.toAbsolutePath().normalize();
        long size = Files.size(normalizedManifest);
        if (size <= 0L || size > maximumManifestBytes) {
            throw new IllegalArgumentException("shader-pack manifest exceeds its bounded size");
        }
        Path root = Objects.requireNonNull(normalizedManifest.getParent(), "manifest parent");
        Properties properties = new Properties();
        try (Reader reader = Files.newBufferedReader(normalizedManifest, StandardCharsets.UTF_8)) {
            properties.load(reader);
        }
        require(properties, "version");
        if (parseInt(properties.getProperty("version"), "version") != MANIFEST_VERSION) {
            throw new IllegalArgumentException("unsupported shader-pack manifest version");
        }
        String identity = require(properties, "identity");
        List<String> keys = splitList(require(properties, "entries"), "entries");
        if (keys.isEmpty() || keys.size() > maximumEntries) {
            throw new IllegalArgumentException("shader-pack entry count is outside its bound");
        }
        Set<String> uniqueKeys = new HashSet<>();
        RendererApiRtShaderPack.Builder builder = new RendererApiRtShaderPack.Builder(identity);
        for (String keyText : keys) {
            if (!uniqueKeys.add(keyText)) throw new IllegalArgumentException("duplicate shader-pack entry: " + keyText);
            SpirvProgramKey.fromSha256(keyText);
            Entry entry = parseEntry(properties, root, keyText, maximumModuleBytes);
            builder.addKey(keyText, entry.resolved());
        }
        return builder.build();
    }

    private static Entry parseEntry(Properties p, Path root, String key, int maximumModuleBytes) throws IOException {
        String prefix = "entry." + key + ".";
        List<BindingLayoutEntry> declarations = parseBindings(require(p, prefix + "bindings"), prefix + "bindings");
        BindingLayout layout = new BindingLayout(declarations);
        int pushConstants = parseNonNegativeInt(require(p, prefix + "pushConstantBytes"), prefix + "pushConstantBytes");
        ShaderModule raygen = module(root, key, "raygen", ShaderStage.RAY_GENERATION,
                require(p, prefix + "raygen"), layout, pushConstants, maximumModuleBytes, declarations);
        ShaderModule miss = module(root, key, "miss", ShaderStage.RAY_MISS,
                require(p, prefix + "miss"), layout, pushConstants, maximumModuleBytes, declarations);
        ShaderModule closestHit = module(root, key, "closestHit", ShaderStage.RAY_CLOSEST_HIT,
                require(p, prefix + "closestHit"), layout, pushConstants, maximumModuleBytes, declarations);
        String anyHitPath = optional(p, prefix + "anyHit");
        ShaderModule anyHit = anyHitPath == null ? null : module(root, key, "anyHit", ShaderStage.RAY_ANY_HIT,
                anyHitPath, layout, pushConstants, maximumModuleBytes, declarations);
        List<RayTracingShaderGroup> groups = new ArrayList<>();
        groups.add(RayTracingShaderGroup.general(raygen));
        groups.add(RayTracingShaderGroup.general(miss));
        groups.add(RayTracingShaderGroup.triangles(closestHit, anyHit));
        ArrayList<ShaderModule> modules = new ArrayList<>(4);
        modules.add(raygen);
        modules.add(miss);
        modules.add(closestHit);
        if (anyHit != null) modules.add(anyHit);
        ShaderProgram program = new ShaderProgram(id(key, "program"), ResourceVersion.initial(),
                ShaderProgram.Kind.RAY_TRACING, modules, layout, pushConstants);
        int recursionDepth = parsePositiveInt(require(p, prefix + "recursionDepth"), prefix + "recursionDepth");
        RayTracingPipelineState pipeline = new RayTracingPipelineState(program, groups, recursionDepth);
        RendererApiRtReflectionGate.require(pipeline, layout);
        BindingKey output = parseBindingKey(require(p, prefix + "outputBinding"), prefix + "outputBinding");
        BindingKey acceleration = parseBindingKey(require(p, prefix + "accelerationStructureBinding"),
                prefix + "accelerationStructureBinding");
        RayTracingGeometryMapper.PositionBinding position = parsePosition(require(p, prefix + "position"),
                prefix + "position");
        Map<String, BindingKey> buffers = parseNamedBindings(optional(p, prefix + "buffers"), prefix + "buffers");
        Map<String, RendererApiRtShaderProvider.ResolvedPipeline.TextureBinding> textures = parseTextures(
                optional(p, prefix + "textures"), prefix + "textures");
        Set<BindingKey> perDraw = parseBindingKeys(optional(p, prefix + "perDrawBindings"),
                prefix + "perDrawBindings");
        RendererApiRtShaderProvider.ResolvedPipeline.GeometryBinding geometry = parseGeometry(
                require(p, prefix + "geometry"), prefix + "geometry");
        return new Entry(new RendererApiRtShaderProvider.ResolvedPipeline(pipeline, layout, output, acceleration,
                position, buffers, textures, perDraw, geometry));
    }

    private static ShaderModule module(Path root, String key, String role, ShaderStage stage, String relativePath,
            BindingLayout layout, int pushConstants, int maximumModuleBytes, List<BindingLayoutEntry> declarations)
            throws IOException {
        Path path = confined(root, relativePath);
        var bytes = RendererApiSpirvModuleLoader.load(path, maximumModuleBytes);
        List<BindingLayoutEntry> reflected = declarations.stream()
                .filter(entry -> entry.visibleStages().contains(stage)).toList();
        return new ShaderModule(id(key, role), ResourceVersion.initial(), stage, "main", bytes,
                new ShaderReflection(reflected, pushConstants));
    }

    private static List<BindingLayoutEntry> parseBindings(String value, String field) {
        List<BindingLayoutEntry> result = new ArrayList<>();
        Set<BindingKey> seen = new HashSet<>();
        for (String token : value.split(";", -1)) {
            String[] parts = token.trim().split("\\|", -1);
            if (parts.length != 5) throw new IllegalArgumentException(field + " has malformed binding: " + token);
            BindingKey key = parseBindingKey(parts[0], field);
            BindingType type = enumValue(BindingType.class, parts[1], field);
            int arrayCount = parsePositiveInt(parts[2], field);
            Set<ShaderStage> stages = parseStages(parts[3], field);
            boolean dynamic = parseBoolean(parts[4], field);
            if (!seen.add(key)) throw new IllegalArgumentException(field + " contains duplicate binding: " + key);
            result.add(new BindingLayoutEntry(key, type, arrayCount, stages, dynamic));
        }
        result.sort(Comparator.comparing(BindingLayoutEntry::key));
        return List.copyOf(result);
    }

    private static Set<ShaderStage> parseStages(String value, String field) {
        EnumSet<ShaderStage> result = EnumSet.noneOf(ShaderStage.class);
        for (String token : value.split(",", -1)) result.add(enumValue(ShaderStage.class, token.trim(), field));
        if (result.isEmpty()) throw new IllegalArgumentException(field + " has no visible stages");
        return Set.copyOf(result);
    }

    private static RayTracingGeometryMapper.PositionBinding parsePosition(String value, String field) {
        String[] parts = value.split("\\|", -1);
        if (parts.length != 3) throw new IllegalArgumentException(field + " must be slot|name|column");
        return new RayTracingGeometryMapper.PositionBinding(parseNonNegativeInt(parts[0], field), parts[1],
                parseNonNegativeInt(parts[2], field));
    }

    private static Map<String, BindingKey> parseNamedBindings(String value, String field) {
        if (value == null) return Map.of();
        Map<String, BindingKey> result = new HashMap<>();
        for (String token : value.split(";", -1)) {
            String[] parts = token.split("=", -1);
            if (parts.length != 2 || parts[0].isBlank()) throw new IllegalArgumentException(field + " has malformed mapping");
            if (result.put(parts[0], parseBindingKey(parts[1], field)) != null) {
                throw new IllegalArgumentException(field + " contains duplicate name: " + parts[0]);
            }
        }
        return Map.copyOf(result);
    }

    private static Map<String, RendererApiRtShaderProvider.ResolvedPipeline.TextureBinding> parseTextures(String value,
            String field) {
        if (value == null) return Map.of();
        Map<String, RendererApiRtShaderProvider.ResolvedPipeline.TextureBinding> result = new HashMap<>();
        for (String token : value.split(";", -1)) {
            String[] parts = token.split("=", -1);
            if (parts.length != 2 || parts[0].isBlank()) throw new IllegalArgumentException(field + " has malformed mapping");
            String[] bindings = parts[1].split("/", -1);
            if (bindings.length < 1 || bindings.length > 2) throw new IllegalArgumentException(field + " has malformed texture binding");
            var sampler = bindings.length == 2 ? java.util.Optional.of(parseBindingKey(bindings[1], field))
                    : java.util.Optional.<BindingKey>empty();
            var texture = new RendererApiRtShaderProvider.ResolvedPipeline.TextureBinding(
                    parseBindingKey(bindings[0], field), sampler);
            if (result.put(parts[0], texture) != null) throw new IllegalArgumentException(field + " contains duplicate name");
        }
        return Map.copyOf(result);
    }

    /**
     * Parses bindings whose descriptor arrays are indexed by the explicit RT instance custom
     * index.  This remains opt-in: a generic descriptor array used for another purpose must be
     * supplied as a complete fixed binding instead of being silently populated from draw order.
     */
    private static Set<BindingKey> parseBindingKeys(String value, String field) {
        if (value == null) return Set.of();
        Set<BindingKey> result = new HashSet<>();
        for (String token : value.split(",", -1)) {
            BindingKey key = parseBindingKey(token, field);
            if (!result.add(key)) throw new IllegalArgumentException(field + " contains duplicate binding: " + key);
        }
        return Set.copyOf(result);
    }

    private static RendererApiRtShaderProvider.ResolvedPipeline.GeometryBinding parseGeometry(
            String value, String field) {
        String[] parts = value.split("\\|", -1);
        if (parts.length != 3) throw new IllegalArgumentException(field + " must be vertex|index|metadata bindings");
        return new RendererApiRtShaderProvider.ResolvedPipeline.GeometryBinding(
                parseBindingKey(parts[0], field), parseBindingKey(parts[1], field), parseBindingKey(parts[2], field));
    }

    private static BindingKey parseBindingKey(String value, String field) {
        String[] parts = value.trim().split(":", -1);
        if (parts.length != 2) throw new IllegalArgumentException(field + " binding must be group:binding");
        return new BindingKey(parseNonNegativeInt(parts[0], field), parseNonNegativeInt(parts[1], field));
    }

    private static Path confined(Path root, String relativePath) {
        if (relativePath == null || relativePath.isBlank()) throw new IllegalArgumentException("shader module path is blank");
        Path candidate = root.resolve(relativePath).normalize();
        if (!candidate.startsWith(root)) throw new IllegalArgumentException("shader module escapes pack root: " + relativePath);
        return candidate;
    }

    private static RenderResourceId id(String key, String role) {
        long value = 0xcbf29ce484222325L;
        String text = key + '\0' + role;
        for (int i = 0; i < text.length(); ++i) value = (value ^ text.charAt(i)) * 0x100000001b3L;
        return new RenderResourceId(value & Long.MAX_VALUE);
    }

    private static String require(Properties p, String key) {
        String value = optional(p, key);
        if (value == null) throw new IllegalArgumentException("shader-pack manifest lacks " + key);
        return value;
    }

    private static String optional(Properties p, String key) {
        String value = p.getProperty(key);
        if (value == null) return null;
        value = value.trim();
        return value.isEmpty() ? null : value;
    }

    private static List<String> splitList(String value, String field) {
        return List.of(value.split(",", -1)).stream().map(String::trim).filter(v -> !v.isEmpty())
                .peek(v -> SpirvProgramKey.fromSha256(v)).collect(Collectors.toUnmodifiableList());
    }

    private static int parsePositiveInt(String value, String field) {
        int result = parseInt(value, field);
        if (result <= 0) throw new IllegalArgumentException(field + " must be positive");
        return result;
    }

    private static int parseNonNegativeInt(String value, String field) {
        int result = parseInt(value, field);
        if (result < 0) throw new IllegalArgumentException(field + " must not be negative");
        return result;
    }

    private static int parseInt(String value, String field) {
        try {
            return Integer.parseInt(value.trim());
        } catch (RuntimeException failure) {
            throw new IllegalArgumentException(field + " is not an integer", failure);
        }
    }

    private static boolean parseBoolean(String value, String field) {
        if (!"true".equalsIgnoreCase(value) && !"false".equalsIgnoreCase(value)) {
            throw new IllegalArgumentException(field + " is not boolean");
        }
        return Boolean.parseBoolean(value);
    }

    private static <E extends Enum<E>> E enumValue(Class<E> type, String value, String field) {
        try {
            return Enum.valueOf(type, value.trim());
        } catch (RuntimeException failure) {
            throw new IllegalArgumentException(field + " contains an invalid enum: " + value, failure);
        }
    }

    private record Entry(RendererApiRtShaderProvider.ResolvedPipeline resolved) {
    }
}
