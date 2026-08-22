package top.ceroxe.mcvulkanrt.bridge;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL43C;
import top.ceroxe.mcvulkanrt.semantic.PipelineState;
import top.ceroxe.mcvulkanrt.semantic.SemanticFormat;

/**
 * Captures the linked program interface at the G1/G2 boundary.
 *
 * <p>The source text is retained as an independent fact, but it is never treated as reflection by
 * itself.  This helper combines a deliberately bounded declaration parser with the linked GL
 * program interface query.  Any declaration form or resource that cannot be checked against the
 * linked program returns an empty result; the semantic package then rejects the complete frame.
 * That distinction is important because a plausible source guess is not an ABI proof.</p>
 */
final class ShaderInterfaceCapture {
    private static final Pattern PREPROCESSOR = Pattern.compile("(?m)^\\s*#.*(?:\\R|$)");
    private static final Pattern INTERFACE_BLOCK = Pattern.compile(
            "\\b(?:in|out)\\s+[A-Za-z_]\\w*\\s*\\{");
    private static final Pattern MULTI_DECLARATION = Pattern.compile(
            "\\b(?:in|out|attribute|varying)\\s+(?:flat\\s+|smooth\\s+|centroid\\s+|"
                    + "noperspective\\s+|sample\\s+)*[A-Za-z_]\\w*\\s+[A-Za-z_]\\w*\\s*,");
    private static final Pattern DECLARATION = Pattern.compile(
            "(?:layout\\s*\\(([^)]*)\\)\\s*)?"
                    + "((?:(?:flat|smooth|centroid|noperspective|sample)\\s+)*)"
                    + "(in|out|attribute|varying)\\s+"
                    + "(?:(?:lowp|mediump|highp)\\s+)?"
                    + "([A-Za-z_]\\w*)\\s+([A-Za-z_]\\w*)"
                    + "(?:\\s*\\[\\s*(\\d+)\\s*\\])?\\s*;");

    private ShaderInterfaceCapture() {
    }

    static Optional<PipelineState.ShaderInterface> capture(int programId, String vertexSource,
            String fragmentSource, PipelineState pipeline) {
        Objects.requireNonNull(vertexSource, "vertexSource");
        Objects.requireNonNull(fragmentSource, "fragmentSource");
        Objects.requireNonNull(pipeline, "pipeline");
        if (programId <= 0 || vertexSource.isBlank() || fragmentSource.isBlank()) return Optional.empty();
        try {
            StageFacts vertex = parseStage(vertexSource, true);
            StageFacts fragment = parseStage(fragmentSource, false);
            if (vertex == null || fragment == null) return Optional.empty();
            validateStageResources(programId, GL43C.GL_PROGRAM_INPUT, vertex.inputs());
            validateStageResources(programId, GL43C.GL_PROGRAM_OUTPUT, fragment.outputs());
            List<PipelineState.StageVariable> vertexInputs = resolveLocations(
                    programId, GL43C.GL_PROGRAM_INPUT, vertex.inputs());
            List<PipelineState.StageVariable> fragmentOutputs = resolveLocations(
                    programId, GL43C.GL_PROGRAM_OUTPUT, fragment.outputs());
            List<PipelineState.StageVariable> vertexOutputs = variables(vertex.outputs());
            List<PipelineState.StageVariable> fragmentInputs = variables(fragment.inputs());
            List<PipelineState.InterfaceBinding> bindings = bindings(programId, pipeline.shaders().bindGroups());
            return Optional.of(new PipelineState.ShaderInterface(vertexInputs, vertexOutputs,
                    fragmentInputs, fragmentOutputs, bindings, 0));
        } catch (RuntimeException | LinkageError unsupported) {
            // Reflection is an admission gate, never a reason to crash the render thread.
            return Optional.empty();
        }
    }

    private static StageFacts parseStage(String source, boolean vertexStage) {
        String clean = PREPROCESSOR.matcher(stripComments(source)).replaceAll("");
        if (INTERFACE_BLOCK.matcher(clean).find() || MULTI_DECLARATION.matcher(clean).find()) return null;
        ArrayList<Variable> inputs = new ArrayList<>();
        ArrayList<Variable> outputs = new ArrayList<>();
        Matcher matcher = DECLARATION.matcher(clean);
        while (matcher.find()) {
            String direction = matcher.group(3);
            String keyword = matcher.group(4);
            String name = matcher.group(5);
            int arrayElements = matcher.group(6) == null ? 1 : Integer.parseInt(matcher.group(6));
            if (arrayElements <= 0 || name.startsWith("gl_")) continue;
            SemanticFormat format = format(keyword);
            if (format == null) return null;
            int location = location(matcher.group(1));
            PipelineState.Interpolation interpolation = interpolation(matcher.group(2));
            Variable value = new Variable(name, location, format, arrayElements, interpolation);
            boolean input = direction.equals("in") || (direction.equals("attribute") && vertexStage)
                    || (direction.equals("varying") && !vertexStage);
            boolean output = direction.equals("out") || (direction.equals("varying") && vertexStage);
            if (input == output) return null;
            (input ? inputs : outputs).add(value);
        }
        return new StageFacts(List.copyOf(inputs), List.copyOf(outputs));
    }

    private static List<PipelineState.StageVariable> resolveLocations(int programId, int interfaceKind,
            List<Variable> sourceVariables) {
        List<PipelineState.StageVariable> result = new ArrayList<>(sourceVariables.size());
        Map<String, ResourceFacts> linked = linkedResources(programId, interfaceKind);
        for (Variable variable : sourceVariables) {
            ResourceFacts resource = linked.get(variable.name());
            if (resource != null) {
                if (resource.type() != variable.format() || resource.arrayElements() != variable.arrayElements()) {
                    throw new IllegalStateException("linked shader stage variable differs from retained source: "
                            + variable.name());
                }
                if (variable.location() >= 0 && variable.location() != resource.location()) {
                    throw new IllegalStateException("linked shader location differs from retained source: "
                            + variable.name());
                }
                result.add(variable.withLocation(resource.location()).toSemantic());
            } else {
                // An optimized-out declaration has no executable location. Preserve its exact
                // name-linked source fact without manufacturing a location.
                result.add(variable.toSemantic());
            }
        }
        return List.copyOf(result);
    }

    private static List<PipelineState.StageVariable> variables(List<Variable> sourceVariables) {
        ArrayList<PipelineState.StageVariable> result = new ArrayList<>(sourceVariables.size());
        for (Variable variable : sourceVariables) result.add(variable.toSemantic());
        return List.copyOf(result);
    }

    private static void validateStageResources(int programId, int interfaceKind, List<Variable> sourceVariables) {
        Map<String, ResourceFacts> linked = linkedResources(programId, interfaceKind);
        Set<String> names = new HashSet<>();
        for (Variable variable : sourceVariables) names.add(variable.name());
        for (String name : linked.keySet()) {
            if (!names.contains(name) && !name.startsWith("gl_")) {
                throw new IllegalStateException("linked shader stage variable was not retained in source: " + name);
            }
        }
    }

    private static Map<String, ResourceFacts> linkedResources(int programId, int interfaceKind) {
        int count = GL43C.glGetProgramInterfacei(programId, interfaceKind, GL43C.GL_ACTIVE_RESOURCES);
        if (count < 0 || count > 4096) throw new IllegalStateException("invalid linked resource count");
        int[] properties = {GL43C.GL_TYPE, GL43C.GL_ARRAY_SIZE, GL43C.GL_LOCATION};
        HashMap<String, ResourceFacts> result = new HashMap<>();
        for (int index = 0; index < count; index++) {
            String name = GL43C.glGetProgramResourceName(programId, interfaceKind, index);
            int[] values = resourceValues(programId, interfaceKind, index, properties);
            SemanticFormat format = format(values[0]);
            if (format == null) throw new IllegalStateException("unsupported linked stage variable type: " + name);
            result.put(stripArraySuffix(name), new ResourceFacts(format, values[1], values[2]));
        }
        return Map.copyOf(result);
    }

    private static List<PipelineState.InterfaceBinding> bindings(int programId,
            List<PipelineState.BindGroup> groups) {
        Map<String, BindingDescription> descriptions = new HashMap<>();
        for (int set = 0; set < groups.size(); set++) {
            PipelineState.BindGroup group = groups.get(set);
            int binding = 0;
            for (String sampler : group.samplers()) {
                putDescription(descriptions, sampler, new BindingDescription(set, binding++,
                        PipelineState.UniformKind.SAMPLER, Optional.empty()));
            }
            for (PipelineState.UniformBinding uniform : group.uniforms()) {
                putDescription(descriptions, uniform.name(), new BindingDescription(set, binding++,
                        uniform.kind(), uniform.texelFormat()));
            }
        }

        ArrayList<PipelineState.InterfaceBinding> result = new ArrayList<>();
        int blockCount = GL43C.glGetProgramInterfacei(programId, GL43C.GL_UNIFORM_BLOCK,
                GL43C.GL_ACTIVE_RESOURCES);
        if (blockCount < 0 || blockCount > 4096) throw new IllegalStateException("invalid uniform block count");
        for (int index = 0; index < blockCount; index++) {
            String name = stripArraySuffix(GL43C.glGetProgramResourceName(programId, GL43C.GL_UNIFORM_BLOCK, index));
            BindingDescription description = descriptions.get(name);
            if (description == null || description.kind() != PipelineState.UniformKind.UNIFORM_BUFFER) {
                throw new IllegalStateException("linked uniform block is absent from the retained bind groups: " + name);
            }
            int[] values = resourceValues(programId, GL43C.GL_UNIFORM_BLOCK, index,
                    new int[]{GL43C.GL_REFERENCED_BY_VERTEX_SHADER, GL43C.GL_REFERENCED_BY_FRAGMENT_SHADER});
            result.add(description.toInterface(name, stages(values[0], values[1]), 1));
        }

        int uniformCount = GL43C.glGetProgramInterfacei(programId, GL43C.GL_UNIFORM, GL43C.GL_ACTIVE_RESOURCES);
        if (uniformCount < 0 || uniformCount > 16384) throw new IllegalStateException("invalid uniform count");
        for (int index = 0; index < uniformCount; index++) {
            String rawName = GL43C.glGetProgramResourceName(programId, GL43C.GL_UNIFORM, index);
            int[] values = resourceValues(programId, GL43C.GL_UNIFORM, index,
                    new int[]{GL43C.GL_TYPE, GL43C.GL_ARRAY_SIZE, GL43C.GL_BLOCK_INDEX,
                            GL43C.GL_REFERENCED_BY_VERTEX_SHADER, GL43C.GL_REFERENCED_BY_FRAGMENT_SHADER});
            if (values[2] >= 0 || rawName.startsWith("gl_")) continue;
            String name = stripArraySuffix(rawName);
            BindingDescription description = descriptions.get(name);
            if (description == null || description.kind() == PipelineState.UniformKind.UNIFORM_BUFFER) {
                throw new IllegalStateException("linked standalone uniform is absent from retained bind groups: " + name);
            }
            if (description.kind() == PipelineState.UniformKind.SAMPLER && !isSampler(values[0])) {
                throw new IllegalStateException("retained sampler has a non-sampler linked type: " + name);
            }
            if (description.kind() == PipelineState.UniformKind.TEXEL_BUFFER && !isSampler(values[0])) {
                throw new IllegalStateException("retained texel buffer has a non-sampler linked type: " + name);
            }
            result.add(description.toInterface(name, stages(values[3], values[4]), values[1]));
        }
        return List.copyOf(result);
    }

    private static void putDescription(Map<String, BindingDescription> descriptions, String name,
            BindingDescription description) {
        if (descriptions.putIfAbsent(name, description) != null) {
            throw new IllegalStateException("duplicate retained shader binding: " + name);
        }
    }

    private static Set<String> stages(int vertex, int fragment) {
        HashSet<String> result = new HashSet<>();
        if (vertex != 0) result.add("VERTEX");
        if (fragment != 0) result.add("FRAGMENT");
        if (result.isEmpty()) throw new IllegalStateException("linked binding has no stage visibility");
        return Set.copyOf(result);
    }

    private static int[] resourceValues(int programId, int interfaceKind, int index, int[] properties) {
        var propertyBuffer = BufferUtils.createIntBuffer(properties.length).put(properties).flip();
        var valueBuffer = BufferUtils.createIntBuffer(properties.length);
        var lengthBuffer = BufferUtils.createIntBuffer(1);
        GL43C.glGetProgramResourceiv(programId, interfaceKind, index, propertyBuffer, valueBuffer, lengthBuffer);
        if (lengthBuffer.get(0) != properties.length) throw new IllegalStateException("incomplete linked resource reflection");
        int[] result = new int[properties.length];
        valueBuffer.get(result);
        return result;
    }

    private static SemanticFormat format(String type) {
        return switch (type) {
            case "float" -> SemanticFormat.R32_FLOAT;
            case "vec2" -> SemanticFormat.RG32_FLOAT;
            case "vec3" -> SemanticFormat.RGB32_FLOAT;
            case "vec4" -> SemanticFormat.RGBA32_FLOAT;
            case "int" -> SemanticFormat.R32_SINT;
            case "ivec2" -> SemanticFormat.RG32_SINT;
            case "ivec3" -> SemanticFormat.RGB32_SINT;
            case "ivec4" -> SemanticFormat.RGBA32_SINT;
            case "uint" -> SemanticFormat.R32_UINT;
            case "uvec2" -> SemanticFormat.RG32_UINT;
            case "uvec3" -> SemanticFormat.RGB32_UINT;
            case "uvec4" -> SemanticFormat.RGBA32_UINT;
            default -> null;
        };
    }

    private static SemanticFormat format(int type) {
        return switch (type) {
            case GL43C.GL_FLOAT -> SemanticFormat.R32_FLOAT;
            case GL43C.GL_FLOAT_VEC2 -> SemanticFormat.RG32_FLOAT;
            case GL43C.GL_FLOAT_VEC3 -> SemanticFormat.RGB32_FLOAT;
            case GL43C.GL_FLOAT_VEC4 -> SemanticFormat.RGBA32_FLOAT;
            case GL43C.GL_INT -> SemanticFormat.R32_SINT;
            case GL43C.GL_INT_VEC2 -> SemanticFormat.RG32_SINT;
            case GL43C.GL_INT_VEC3 -> SemanticFormat.RGB32_SINT;
            case GL43C.GL_INT_VEC4 -> SemanticFormat.RGBA32_SINT;
            case GL43C.GL_UNSIGNED_INT -> SemanticFormat.R32_UINT;
            case GL43C.GL_UNSIGNED_INT_VEC2 -> SemanticFormat.RG32_UINT;
            case GL43C.GL_UNSIGNED_INT_VEC3 -> SemanticFormat.RGB32_UINT;
            case GL43C.GL_UNSIGNED_INT_VEC4 -> SemanticFormat.RGBA32_UINT;
            default -> null;
        };
    }

    private static boolean isSampler(int type) {
        return type == GL43C.GL_SAMPLER_1D || type == GL43C.GL_SAMPLER_2D
                || type == GL43C.GL_SAMPLER_3D || type == GL43C.GL_SAMPLER_CUBE
                || type == GL43C.GL_SAMPLER_1D_ARRAY || type == GL43C.GL_SAMPLER_2D_ARRAY
                || type == GL43C.GL_SAMPLER_BUFFER || type == GL43C.GL_INT_SAMPLER_1D
                || type == GL43C.GL_INT_SAMPLER_2D || type == GL43C.GL_INT_SAMPLER_3D
                || type == GL43C.GL_INT_SAMPLER_CUBE || type == GL43C.GL_INT_SAMPLER_1D_ARRAY
                || type == GL43C.GL_INT_SAMPLER_2D_ARRAY || type == GL43C.GL_INT_SAMPLER_BUFFER
                || type == GL43C.GL_UNSIGNED_INT_SAMPLER_1D || type == GL43C.GL_UNSIGNED_INT_SAMPLER_2D
                || type == GL43C.GL_UNSIGNED_INT_SAMPLER_3D || type == GL43C.GL_UNSIGNED_INT_SAMPLER_CUBE
                || type == GL43C.GL_UNSIGNED_INT_SAMPLER_1D_ARRAY
                || type == GL43C.GL_UNSIGNED_INT_SAMPLER_2D_ARRAY
                || type == GL43C.GL_UNSIGNED_INT_SAMPLER_BUFFER;
    }

    private static int location(String layout) {
        if (layout == null) return -1;
        Matcher matcher = Pattern.compile("(?:^|,)\\s*location\\s*=\\s*(\\d+)").matcher(layout);
        return matcher.find() ? Integer.parseInt(matcher.group(1)) : -1;
    }

    private static PipelineState.Interpolation interpolation(String qualifiers) {
        if (qualifiers == null) return PipelineState.Interpolation.SMOOTH;
        if (qualifiers.contains("flat")) return PipelineState.Interpolation.FLAT;
        if (qualifiers.contains("noperspective")) return PipelineState.Interpolation.NOPERSPECTIVE;
        if (qualifiers.contains("centroid")) return PipelineState.Interpolation.CENTROID;
        if (qualifiers.contains("sample")) return PipelineState.Interpolation.SAMPLE;
        return PipelineState.Interpolation.SMOOTH;
    }

    private static String stripComments(String source) {
        return source.replaceAll("(?s)/\\*.*?\\*/", "").replaceAll("(?m)//.*$", "");
    }

    private static String stripArraySuffix(String name) {
        int index = name.indexOf("[0]");
        return index < 0 ? name : name.substring(0, index);
    }

    private record StageFacts(List<Variable> inputs, List<Variable> outputs) {
    }

    private record Variable(String name, int location, SemanticFormat format, int arrayElements,
            PipelineState.Interpolation interpolation) {
        private PipelineState.StageVariable toSemantic() {
            return new PipelineState.StageVariable(name, location, format, arrayElements, interpolation);
        }

        private Variable withLocation(int value) {
            return new Variable(name, value, format, arrayElements, interpolation);
        }
    }

    private record ResourceFacts(SemanticFormat type, int arrayElements, int location) {
    }

    private record BindingDescription(int set, int binding, PipelineState.UniformKind kind,
            Optional<SemanticFormat> texelFormat) {
        private PipelineState.InterfaceBinding toInterface(String name, Set<String> stages, int arrayElements) {
            return new PipelineState.InterfaceBinding(name, set, binding, kind, arrayElements, false, stages,
                    texelFormat);
        }
    }
}
