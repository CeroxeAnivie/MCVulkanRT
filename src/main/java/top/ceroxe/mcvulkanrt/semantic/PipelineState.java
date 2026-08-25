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
            Map<String, String> values, Set<String> flags, List<BindGroup> bindGroups,
            Optional<ShaderInterface> interfaceContract) {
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
            interfaceContract = Objects.requireNonNull(interfaceContract, "interfaceContract");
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

        /** Retained source is necessary but not sufficient for a complete semantic ABI. */
        public boolean sourceAvailable() {
            return vertexSource.filter(source -> !source.isBlank()).isPresent()
                    && fragmentSource.filter(source -> !source.isBlank()).isPresent();
        }

        /** A physical draw is valid only when executable stages and linked reflection were captured. */
        public boolean executable() {
            return sourceAvailable() && interfaceContract.isPresent();
        }

        /** Missing linked reflection is an integrity failure, never permission to guess an ABI. */
        public ReflectionStatus reflectionStatus() {
            return executable() ? ReflectionStatus.COMPLETE : ReflectionStatus.UNAVAILABLE;
        }

        public Optional<ShaderInterface> interfaceContract() {
            return interfaceContract;
        }

        public enum ReflectionStatus {
            COMPLETE,
            UNAVAILABLE
        }
    }

    /** Complete backend-neutral shader ABI captured from the executable stages. */
    public record ShaderInterface(List<StageVariable> vertexInputs, List<StageVariable> vertexOutputs,
            List<StageVariable> fragmentInputs, List<StageVariable> fragmentOutputs,
            List<InterfaceBinding> bindings, List<UniformMember> uniformMembers,
            Optional<PushConstantLayout> pushConstantLayout) {
        public ShaderInterface {
            vertexInputs = List.copyOf(Objects.requireNonNull(vertexInputs, "vertexInputs"));
            vertexOutputs = List.copyOf(Objects.requireNonNull(vertexOutputs, "vertexOutputs"));
            fragmentInputs = List.copyOf(Objects.requireNonNull(fragmentInputs, "fragmentInputs"));
            fragmentOutputs = List.copyOf(Objects.requireNonNull(fragmentOutputs, "fragmentOutputs"));
            bindings = List.copyOf(Objects.requireNonNull(bindings, "bindings"));
            uniformMembers = List.copyOf(Objects.requireNonNull(uniformMembers, "uniformMembers"));
            pushConstantLayout = Objects.requireNonNull(pushConstantLayout, "pushConstantLayout");
            vertexInputs.forEach(Objects::requireNonNull);
            vertexOutputs.forEach(Objects::requireNonNull);
            fragmentInputs.forEach(Objects::requireNonNull);
            fragmentOutputs.forEach(Objects::requireNonNull);
            bindings.forEach(Objects::requireNonNull);
            uniformMembers.forEach(Objects::requireNonNull);
        }
    }

    /** Exact linked uniform-block member layout, including array and matrix strides. */
    public record UniformMember(String blockName, String name, String typeName, int arrayElements, int offset,
            int arrayStride, int matrixStride, boolean rowMajor, int byteSize) {
        public UniformMember {
            Objects.requireNonNull(blockName, "blockName");
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(typeName, "typeName");
            if (name.isBlank() || typeName.isBlank() || arrayElements <= 0 || offset < 0
                    || arrayStride < 0 || matrixStride < 0 || byteSize <= 0) {
                throw new IllegalArgumentException("invalid uniform member layout");
            }
        }

    }

    /** Explicit push-like ABI. OpenGL programs normally have none, represented by Optional.empty(). */
    public record PushConstantLayout(int byteSize, List<UniformMember> members) {
        public PushConstantLayout {
            members = List.copyOf(Objects.requireNonNull(members, "members"));
            if (byteSize <= 0) throw new IllegalArgumentException("push-like layout size must be positive");
            members.forEach(Objects::requireNonNull);
        }
    }

    /** One reflected stage variable, including array cardinality and interpolation semantics. */
    public record StageVariable(String name, int location, SemanticFormat format, int arrayElements,
            Interpolation interpolation) {
        public StageVariable {
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(format, "format");
            Objects.requireNonNull(interpolation, "interpolation");
            // -1 records a name-linked varying whose source omitted an explicit location;
            // preserving that fact is different from inventing a numeric location.
            if (name.isBlank() || location < -1 || arrayElements <= 0) {
                throw new IllegalArgumentException("invalid shader stage variable");
            }
        }
    }

    /** One reflected resource binding, independent of any backend binding-key implementation. */
    public record InterfaceBinding(String name, int set, int binding, UniformKind kind, int arrayElements,
            boolean dynamic, Set<String> stages, Optional<SemanticFormat> texelFormat, int byteSize) {
        public InterfaceBinding {
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(kind, "kind");
            Objects.requireNonNull(stages, "stages");
            Objects.requireNonNull(texelFormat, "texelFormat");
            stages = Set.copyOf(stages);
            if (name.isBlank() || set < 0 || binding < 0 || arrayElements <= 0 || stages.isEmpty()
                    || byteSize < 0 || (kind == UniformKind.UNIFORM_BUFFER && byteSize <= 0)
                    || (kind != UniformKind.UNIFORM_BUFFER && byteSize != 0)
                    || (kind == UniformKind.TEXEL_BUFFER) != texelFormat.isPresent()) {
                throw new IllegalArgumentException("invalid shader interface binding");
            }
        }

    }

    public enum Interpolation {
        SMOOTH,
        FLAT,
        NOPERSPECTIVE,
        CENTROID,
        SAMPLE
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
        TEXEL_BUFFER,
        SAMPLER
    }

    public record VertexBinding(int slot, VertexLayout layout) {
        public VertexBinding {
            Objects.requireNonNull(layout, "layout");
            if (slot < 0 || slot >= 16) throw new IllegalArgumentException("Vertex binding slot is out of range");
        }
    }

    public record RasterState(PolygonMode polygonMode, boolean cullBackFaces, FrontFace frontFace,
            Optional<StencilState> stencil, MultisampleState multisample) {
        public RasterState {
            Objects.requireNonNull(polygonMode, "polygonMode");
            Objects.requireNonNull(frontFace, "frontFace");
            stencil = Objects.requireNonNull(stencil, "stencil");
            multisample = Objects.requireNonNull(multisample, "multisample");
        }
    }

    /** Complete winding state captured independently of backend raster defaults. */
    public enum FrontFace {
        CLOCKWISE,
        COUNTER_CLOCKWISE
    }

    /** Explicit stencil compare/write operations; absent means stencil testing is disabled. */
    public record StencilState(CompareOperation comparison, int reference, int compareMask, int writeMask,
            StencilOperation failOperation, StencilOperation passOperation,
            StencilOperation depthFailOperation) {
        public StencilState {
            Objects.requireNonNull(comparison, "comparison");
            Objects.requireNonNull(failOperation, "failOperation");
            Objects.requireNonNull(passOperation, "passOperation");
            Objects.requireNonNull(depthFailOperation, "depthFailOperation");
            if (reference < 0 || reference > 0xFF || compareMask < 0 || compareMask > 0xFF
                    || writeMask < 0 || writeMask > 0xFF) {
                throw new IllegalArgumentException("Stencil values must be unsigned bytes");
            }
        }
    }

    public enum StencilOperation {
        KEEP,
        ZERO,
        REPLACE,
        INCREMENT_CLAMP,
        DECREMENT_CLAMP,
        INVERT,
        INCREMENT_WRAP,
        DECREMENT_WRAP
    }

    /** Multisample state is part of the executable raster contract, even when sample count is one. */
    public record MultisampleState(int sampleCount, boolean alphaToCoverage, boolean sampleShading) {
        public MultisampleState {
            if (sampleCount <= 0 || sampleCount > 64 || (sampleShading && sampleCount == 1)) {
                throw new IllegalArgumentException("Invalid multisample state");
            }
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
