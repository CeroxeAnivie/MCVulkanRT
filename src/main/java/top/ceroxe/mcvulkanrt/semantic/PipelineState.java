package top.ceroxe.mcvulkanrt.semantic;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/** Immutable fixed-function and shader state associated with physical draws. */
public record PipelineState(String label, ShaderProgram shaders, List<VertexBinding> vertexBindings,
        PrimitiveTopology topology, RasterState raster, List<ColorTarget> colorTargets,
        Optional<DepthState> depthState) {
    public PipelineState {
        Objects.requireNonNull(label, "label");
        Objects.requireNonNull(shaders, "shaders");
        Objects.requireNonNull(topology, "topology");
        Objects.requireNonNull(raster, "raster");
        vertexBindings = List.copyOf(Objects.requireNonNull(vertexBindings, "vertexBindings"));
        colorTargets = List.copyOf(Objects.requireNonNull(colorTargets, "colorTargets"));
        depthState = Objects.requireNonNull(depthState, "depthState");
        if (label.isBlank() || vertexBindings.size() > 16 || colorTargets.size() > 8) {
            throw new IllegalArgumentException("Invalid pipeline cardinality");
        }
        Set<Integer> slots = new HashSet<>();
        int attributeCount = 0;
        for (VertexBinding binding : vertexBindings) {
            Objects.requireNonNull(binding, "binding");
            if (!slots.add(binding.slot())) throw new IllegalArgumentException("Duplicate vertex binding slot");
            attributeCount = Math.addExact(attributeCount, binding.layout().attributes().size());
        }
        if (attributeCount > 16) throw new IllegalArgumentException("Pipeline exceeds sixteen vertex attributes");
        colorTargets.forEach(target -> Objects.requireNonNull(target, "colorTarget"));
    }

    public record ShaderProgram(String vertexModule, String fragmentModule, String vertexEntryPoint,
            String fragmentEntryPoint, Optional<String> vertexSource, Optional<String> fragmentSource,
            Map<String, String> values, Set<String> flags, List<BindGroup> bindGroups) {
        public ShaderProgram {
            Objects.requireNonNull(vertexModule, "vertexModule");
            Objects.requireNonNull(fragmentModule, "fragmentModule");
            Objects.requireNonNull(vertexEntryPoint, "vertexEntryPoint");
            Objects.requireNonNull(fragmentEntryPoint, "fragmentEntryPoint");
            vertexSource = Objects.requireNonNull(vertexSource, "vertexSource");
            fragmentSource = Objects.requireNonNull(fragmentSource, "fragmentSource");
            values = Map.copyOf(Objects.requireNonNull(values, "values"));
            flags = Set.copyOf(Objects.requireNonNull(flags, "flags"));
            bindGroups = List.copyOf(Objects.requireNonNull(bindGroups, "bindGroups"));
            if (vertexModule.isBlank() || fragmentModule.isBlank()
                    || vertexEntryPoint.isBlank() || fragmentEntryPoint.isBlank()) {
                throw new IllegalArgumentException("Shader modules and entry points must be named");
            }
            for (Map.Entry<String, String> entry : values.entrySet()) {
                if (entry.getKey().isBlank()) throw new IllegalArgumentException("Shader define name is blank");
                Objects.requireNonNull(entry.getValue(), "shader define value");
            }
            for (String flag : flags) {
                if (Objects.requireNonNull(flag, "shader flag").isBlank()) {
                    throw new IllegalArgumentException("Shader flag name is blank");
                }
            }
            bindGroups.forEach(group -> Objects.requireNonNull(group, "bindGroup"));
        }

        /** Compatibility constructor for GLSL's required standard entry point. */
        public ShaderProgram(String vertexModule, String fragmentModule, Optional<String> vertexSource,
                Optional<String> fragmentSource, Map<String, String> values, Set<String> flags,
                List<BindGroup> bindGroups) {
            this(vertexModule, fragmentModule, "main", "main", vertexSource, fragmentSource, values, flags,
                    bindGroups);
        }

        /** A physical draw is valid only when both executable stages were captured. */
        public boolean executable() {
            return vertexSource.filter(source -> !source.isBlank()).isPresent()
                    && fragmentSource.filter(source -> !source.isBlank()).isPresent();
        }

        /**
         * This semantic carrier preserves the exact source, defines, entry
         * points, vertex layout, and resource names but deliberately does not
         * reinterpret them as a material. A generic backend must reflect this
         * retained input before execution; missing source is an integrity
         * failure, never permission to guess locations or layouts.
         */
        public ReflectionStatus reflectionStatus() {
            return executable() ? ReflectionStatus.DEFERRED_FROM_RETAINED_SOURCE : ReflectionStatus.UNAVAILABLE;
        }

        public enum ReflectionStatus {
            DEFERRED_FROM_RETAINED_SOURCE,
            UNAVAILABLE
        }
    }

    public record BindGroup(List<String> samplers, List<UniformBinding> uniforms) {
        public BindGroup {
            samplers = List.copyOf(Objects.requireNonNull(samplers, "samplers"));
            uniforms = List.copyOf(Objects.requireNonNull(uniforms, "uniforms"));
            Set<String> names = new HashSet<>();
            for (String sampler : samplers) {
                if (!names.add(Objects.requireNonNull(sampler, "sampler")) || sampler.isBlank()) {
                    throw new IllegalArgumentException("Invalid or duplicate sampler binding");
                }
            }
            for (UniformBinding uniform : uniforms) {
                Objects.requireNonNull(uniform, "uniform");
                if (!names.add(uniform.name())) throw new IllegalArgumentException("Duplicate bind-group name");
            }
        }
    }

    public record UniformBinding(String name, UniformKind kind, Optional<SemanticFormat> texelFormat) {
        public UniformBinding {
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(kind, "kind");
            texelFormat = Objects.requireNonNull(texelFormat, "texelFormat");
            if (name.isBlank() || (kind == UniformKind.TEXEL_BUFFER) != texelFormat.isPresent()) {
                throw new IllegalArgumentException("Invalid uniform binding description");
            }
        }
    }

    public enum UniformKind {
        UNIFORM_BUFFER,
        TEXEL_BUFFER
    }

    public record VertexBinding(int slot, VertexLayout layout) {
        public VertexBinding {
            Objects.requireNonNull(layout, "layout");
            if (slot < 0 || slot >= 16) throw new IllegalArgumentException("Vertex binding slot is out of range");
        }
    }

    public record RasterState(PolygonMode polygonMode, boolean cullBackFaces) {
        public RasterState {
            Objects.requireNonNull(polygonMode, "polygonMode");
        }
    }

    public record ColorTarget(Optional<SemanticFormat> format, int writeMask, Optional<BlendState> blend) {
        public ColorTarget {
            format = Objects.requireNonNull(format, "format");
            blend = Objects.requireNonNull(blend, "blend");
            if (writeMask < 0 || writeMask > 0xF) throw new IllegalArgumentException("Invalid color write mask");
            if (format.isEmpty() && (writeMask != 0 || blend.isPresent())) {
                throw new IllegalArgumentException("Unused color target cannot write or blend");
            }
            if (format.isPresent() && format.get().aspect() != SemanticFormat.Aspect.COLOR) {
                throw new IllegalArgumentException("Color target uses a depth or stencil format");
            }
        }

        public static ColorTarget unused() {
            return new ColorTarget(Optional.empty(), 0, Optional.empty());
        }
    }

    public record BlendState(BlendEquation color, BlendEquation alpha) {
        public BlendState {
            Objects.requireNonNull(color, "color");
            Objects.requireNonNull(alpha, "alpha");
        }
    }

    public record BlendEquation(BlendFactor source, BlendFactor destination, BlendOperation operation) {
        public BlendEquation {
            Objects.requireNonNull(source, "source");
            Objects.requireNonNull(destination, "destination");
            Objects.requireNonNull(operation, "operation");
        }
    }

    public record DepthState(CompareOperation comparison, boolean writeEnabled, float biasScale,
            float biasConstant) {
        public DepthState {
            Objects.requireNonNull(comparison, "comparison");
            if (!Float.isFinite(biasScale) || !Float.isFinite(biasConstant)) {
                throw new IllegalArgumentException("Depth bias must be finite");
            }
        }
    }

    public enum PrimitiveTopology {
        LINES,
        DEBUG_LINES,
        DEBUG_LINE_STRIP,
        POINTS,
        TRIANGLES,
        TRIANGLE_STRIP,
        TRIANGLE_FAN,
        QUADS
    }

    public enum PolygonMode {
        FILL,
        WIREFRAME
    }

    public enum CompareOperation {
        ALWAYS,
        LESS,
        LESS_OR_EQUAL,
        EQUAL,
        NOT_EQUAL,
        GREATER_OR_EQUAL,
        GREATER,
        NEVER
    }

    public enum BlendFactor {
        CONSTANT_ALPHA,
        CONSTANT_COLOR,
        DESTINATION_ALPHA,
        DESTINATION_COLOR,
        ONE,
        ONE_MINUS_CONSTANT_ALPHA,
        ONE_MINUS_CONSTANT_COLOR,
        ONE_MINUS_DESTINATION_ALPHA,
        ONE_MINUS_DESTINATION_COLOR,
        ONE_MINUS_SOURCE_ALPHA,
        ONE_MINUS_SOURCE_COLOR,
        SOURCE_ALPHA,
        SOURCE_ALPHA_SATURATE,
        SOURCE_COLOR,
        ZERO
    }

    public enum BlendOperation {
        ADD,
        SUBTRACT,
        REVERSE_SUBTRACT,
        MINIMUM,
        MAXIMUM
    }
}
