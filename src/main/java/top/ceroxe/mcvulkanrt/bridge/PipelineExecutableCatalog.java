package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.shaders.ShaderType;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import net.minecraft.client.renderer.ShaderDefines;
import net.minecraft.resources.Identifier;

/**
 * Mirrors the relevant ownership rules of Minecraft's GL shader and pipeline
 * caches. It never treats an object wrapper as shader identity: a later equal
 * pipeline can safely resolve the executable which the GL shader cache really
 * used, while conflicting structural associations remain non-resolvable.
 */
final class PipelineExecutableCatalog {
    private final int maximumPipelines;
    private final int maximumShaders;
    private final Map<ShaderKey, String> shaderSources = new HashMap<>();
    private final Map<RenderPipeline, PipelineExecutable> byIdentity = new IdentityHashMap<>();
    private final Map<PipelineKey, PipelineExecutable> byStructure = new HashMap<>();
    private final Set<PipelineKey> ambiguousStructures = new HashSet<>();

    PipelineExecutableCatalog(int maximumPipelines) {
        if (maximumPipelines <= 0) throw new IllegalArgumentException("Pipeline capacity must be positive");
        this.maximumPipelines = maximumPipelines;
        this.maximumShaders = Math.multiplyExact(maximumPipelines, 2);
    }

    void shaderExecutablePrepared(Identifier shader, ShaderType type, ShaderDefines defines, String source) {
        ShaderKey key = new ShaderKey(shader, type, defines);
        Objects.requireNonNull(source, "source");
        if (source.isBlank()) throw new IllegalStateException("OpenGL accepted a blank shader executable");
        String existing = shaderSources.get(key);
        if (existing != null) {
            // compileShader is called only by computeIfAbsent. A changed value
            // before clearPipelineCache therefore cannot represent the source
            // of the currently resident GL shader and must not be normalized.
            if (!existing.equals(source)) {
                throw new IllegalStateException("Shader cache reused a key with different executable text");
            }
            return;
        }
        if (shaderSources.size() >= maximumShaders) {
            throw new IllegalStateException("Prepared-shader capacity exceeded: " + maximumShaders);
        }
        shaderSources.put(key, new String(source.toCharArray()));
    }

    void pipelineExecutablePrepared(RenderPipeline pipeline, int programId) {
        PipelineKey key = PipelineKey.of(pipeline);
        String vertex = requireShader(key.vertex());
        String fragment = requireShader(key.fragment());
        recordPipeline(pipeline, new PipelineExecutable(vertex, fragment, programId));
    }

    void recordPipeline(RenderPipeline pipeline, PipelineExecutable executable) {
        Objects.requireNonNull(pipeline, "pipeline");
        Objects.requireNonNull(executable, "executable");
        PipelineExecutable previous = byIdentity.get(pipeline);
        if (previous == null && byIdentity.size() >= maximumPipelines) {
            throw new IllegalStateException("Prepared-pipeline capacity exceeded: " + maximumPipelines);
        }
        byIdentity.put(pipeline, executable);

        PipelineKey key = PipelineKey.of(pipeline);
        if (ambiguousStructures.contains(key)) return;
        PipelineExecutable structural = byStructure.putIfAbsent(key, executable);
        if (structural != null && !structural.equals(executable)) {
            // Identity remains exact, but a third equal descriptor may not
            // guess which conflicting executable OpenGL will use.
            byStructure.remove(key);
            ambiguousStructures.add(key);
        }
    }

    PipelineExecutable resolve(RenderPipeline pipeline) {
        Objects.requireNonNull(pipeline, "pipeline");
        PipelineExecutable exact = byIdentity.get(pipeline);
        if (exact != null) return exact;
        PipelineKey key = PipelineKey.of(pipeline);
        return ambiguousStructures.contains(key) ? null : byStructure.get(key);
    }

    int preparedPipelineCount() {
        return byIdentity.size();
    }

    void clear() {
        shaderSources.clear();
        byIdentity.clear();
        byStructure.clear();
        ambiguousStructures.clear();
    }

    private String requireShader(ShaderKey key) {
        String source = shaderSources.get(key);
        if (source == null) {
            throw new IllegalStateException("Pipeline refers to a shader executable absent from the GL cache");
        }
        return source;
    }

    private record PipelineKey(ShaderKey vertex, ShaderKey fragment) {
        private PipelineKey {
            Objects.requireNonNull(vertex, "vertex");
            Objects.requireNonNull(fragment, "fragment");
            if (vertex.type() != ShaderType.VERTEX || fragment.type() != ShaderType.FRAGMENT) {
                throw new IllegalArgumentException("Pipeline stages must be vertex and fragment");
            }
        }

        private static PipelineKey of(RenderPipeline pipeline) {
            Objects.requireNonNull(pipeline, "pipeline");
            ShaderDefines defines = pipeline.getShaderDefines();
            return new PipelineKey(new ShaderKey(pipeline.getVertexShader(), ShaderType.VERTEX, defines),
                    new ShaderKey(pipeline.getFragmentShader(), ShaderType.FRAGMENT, defines));
        }
    }

    private record ShaderKey(Identifier module, ShaderType type, Map<String, String> values, Set<String> flags) {
        private ShaderKey(Identifier module, ShaderType type, ShaderDefines defines) {
            this(Objects.requireNonNull(module, "module"), Objects.requireNonNull(type, "type"),
                    Map.copyOf(Objects.requireNonNull(defines, "defines").values()),
                    Set.copyOf(defines.flags()));
        }

        private ShaderKey {
            Objects.requireNonNull(module, "module");
            Objects.requireNonNull(type, "type");
            values = Map.copyOf(Objects.requireNonNull(values, "values"));
            flags = Set.copyOf(Objects.requireNonNull(flags, "flags"));
        }
    }
}
