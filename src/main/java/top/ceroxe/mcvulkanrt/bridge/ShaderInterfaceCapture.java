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
import java.nio.IntBuffer;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL43C;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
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
    private static final Logger LOGGER = LoggerFactory.getLogger("MCVulkanRT/ShaderReflection");
    private static final ProgramResourceQuery PROGRAM_RESOURCE_QUERY = GL43C::glGetProgramResourceiv;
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
    /** GL_UNIFORM_BLOCK does not expose GL_ARRAY_SIZE; keep its valid query set explicit. */
    private static final int[] UNIFORM_BLOCK_PROPERTIES = {
            GL43C.GL_BUFFER_DATA_SIZE,
            GL43C.GL_REFERENCED_BY_VERTEX_SHADER,
            GL43C.GL_REFERENCED_BY_FRAGMENT_SHADER
    };
    private static final Pattern BLOCK_ARRAY_ELEMENT = Pattern.compile("^\\[(\\d+)](?:\\.|$)");

    private ShaderInterfaceCapture() {
    }

    static Optional<PipelineState.ShaderInterface> capture(int programId, String vertexSource,
            String fragmentSource, PipelineState pipeline) {
        Objects.requireNonNull(vertexSource, "vertexSource");
        Objects.requireNonNull(fragmentSource, "fragmentSource");
        Objects.requireNonNull(pipeline, "pipeline");
        if (programId <= 0 || vertexSource.isBlank() || fragmentSource.isBlank()) return Optional.empty();
        try {
            if (GL43C.glGetProgrami(programId, GL43C.GL_LINK_STATUS) != GL43C.GL_TRUE) {
                throw new IllegalStateException("linked shader program is not linked");
            }
            StageFacts vertex = parseStage(vertexSource, true);
            StageFacts fragment = parseStage(fragmentSource, false);
            if (vertex == null || fragment == null) return Optional.empty();
            validateStageLink(vertex.outputs(), fragment.inputs());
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
                    fragmentInputs, fragmentOutputs, bindings, uniformMembers(programId), Optional.empty()));
        } catch (RuntimeException | LinkageError unsupported) {
            // Reflection is an admission gate, never a reason to crash the render thread.
            if (Boolean.getBoolean("mcvulkanrt.semantic.audit")) {
                String reason = unsupported.getMessage();
                LOGGER.info("G2 shader reflection rejected program={} pipeline={} type={} reason={}",
                        programId, pipeline.label(), unsupported.getClass().getSimpleName(),
                        reason == null || reason.isBlank() ? "unspecified" : reason);
            }
            return Optional.empty();
        }
    }

    private static StageFacts parseStage(String source, boolean vertexStage) {
        String clean = PREPROCESSOR.matcher(stripComments(source)).replaceAll("");
        // These forms carry members and locations that the bounded declaration parser cannot
        // represent.  Reject the stage explicitly so an omitted declaration can never look like
        // a complete ABI.  A future parser may add a lossless block representation.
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

    /** Reads std140/std430-relevant member layout directly from the linked program. */
    private static List<PipelineState.UniformMember> uniformMembers(int programId) {
        int count = GL43C.glGetProgramInterfacei(programId, GL43C.GL_UNIFORM, GL43C.GL_ACTIVE_RESOURCES);
        if (count < 0 || count > 16384) throw new IllegalStateException("invalid uniform member count");
        int[] properties = {GL43C.GL_TYPE, GL43C.GL_ARRAY_SIZE, GL43C.GL_BLOCK_INDEX, GL43C.GL_OFFSET,
                GL43C.GL_ARRAY_STRIDE, GL43C.GL_MATRIX_STRIDE, GL43C.GL_IS_ROW_MAJOR};
        ArrayList<PipelineState.UniformMember> result = new ArrayList<>();
        for (int index = 0; index < count; index++) {
            String rawName = GL43C.glGetProgramResourceName(programId, GL43C.GL_UNIFORM, index);
            int[] values = resourceValues(programId, GL43C.GL_UNIFORM, index, properties);
            if (values[2] < 0 || rawName.startsWith("gl_")) continue;
            int arrayElements = Math.max(1, values[1]);
            int arrayStride = Math.max(0, values[4]);
            int matrixStride = Math.max(0, values[5]);
            int scalarBytes = typeByteSize(values[0]);
            boolean rowMajor = values[6] != 0;
            int matrixVectors = matrixVectorCount(values[0], rowMajor);
            int elementBytes = matrixStride > 0 && matrixVectors > 0
                    ? Math.multiplyExact(matrixStride, matrixVectors)
                    : Math.max(scalarBytes, matrixStride > 0 ? matrixStride : scalarBytes);
            int byteSize = arrayStride > 0
                    ? Math.multiplyExact(arrayStride, arrayElements) : elementBytes;
            String blockName = uniformBlockName(programId, values[2]);
            result.add(new PipelineState.UniformMember(blockName, rawName, typeName(values[0]), arrayElements,
                    values[3], arrayStride, matrixStride, rowMajor, byteSize));
        }
        return List.copyOf(result);
    }

    private static int typeByteSize(int type) {
        return switch (type) {
            case GL43C.GL_FLOAT, GL43C.GL_INT, GL43C.GL_UNSIGNED_INT, GL43C.GL_BOOL -> 4;
            case GL43C.GL_FLOAT_VEC2, GL43C.GL_INT_VEC2, GL43C.GL_UNSIGNED_INT_VEC2, GL43C.GL_BOOL_VEC2 -> 8;
            case GL43C.GL_FLOAT_VEC3, GL43C.GL_INT_VEC3, GL43C.GL_UNSIGNED_INT_VEC3, GL43C.GL_BOOL_VEC3 -> 12;
            case GL43C.GL_FLOAT_VEC4, GL43C.GL_INT_VEC4, GL43C.GL_UNSIGNED_INT_VEC4, GL43C.GL_BOOL_VEC4 -> 16;
            case GL43C.GL_FLOAT_MAT2 -> 16;
            case GL43C.GL_FLOAT_MAT3 -> 36;
            case GL43C.GL_FLOAT_MAT4 -> 64;
            case GL43C.GL_FLOAT_MAT2x3, GL43C.GL_FLOAT_MAT2x4, GL43C.GL_FLOAT_MAT3x2,
                    GL43C.GL_FLOAT_MAT3x4, GL43C.GL_FLOAT_MAT4x2, GL43C.GL_FLOAT_MAT4x3 -> 64;
            default -> throw new IllegalStateException("unsupported uniform member type: " + type);
        };
    }

    /** Number of column/row vectors physically occupied by a linked matrix member. */
    private static int matrixVectorCount(int type, boolean rowMajor) {
        int columns = switch (type) {
            case GL43C.GL_FLOAT_MAT2 -> 2;
            case GL43C.GL_FLOAT_MAT3 -> 3;
            case GL43C.GL_FLOAT_MAT4 -> 4;
            case GL43C.GL_FLOAT_MAT2x3 -> 2;
            case GL43C.GL_FLOAT_MAT2x4 -> 2;
            case GL43C.GL_FLOAT_MAT3x2 -> 3;
            case GL43C.GL_FLOAT_MAT3x4 -> 3;
            case GL43C.GL_FLOAT_MAT4x2 -> 4;
            case GL43C.GL_FLOAT_MAT4x3 -> 4;
            default -> 0;
        };
        if (columns == 0) return 0;
        int rows = switch (type) {
            case GL43C.GL_FLOAT_MAT2 -> 2;
            case GL43C.GL_FLOAT_MAT3 -> 3;
            case GL43C.GL_FLOAT_MAT4 -> 4;
            case GL43C.GL_FLOAT_MAT2x3 -> 3;
            case GL43C.GL_FLOAT_MAT2x4 -> 4;
            case GL43C.GL_FLOAT_MAT3x2, GL43C.GL_FLOAT_MAT4x2 -> 2;
            case GL43C.GL_FLOAT_MAT3x4 -> 4;
            case GL43C.GL_FLOAT_MAT4x3 -> 3;
            default -> 0;
        };
        return rowMajor ? rows : columns;
    }

    private static String typeName(int type) {
        return switch (type) {
            case GL43C.GL_FLOAT -> "float";
            case GL43C.GL_FLOAT_VEC2 -> "vec2";
            case GL43C.GL_FLOAT_VEC3 -> "vec3";
            case GL43C.GL_FLOAT_VEC4 -> "vec4";
            case GL43C.GL_INT -> "int";
            case GL43C.GL_INT_VEC2 -> "ivec2";
            case GL43C.GL_INT_VEC3 -> "ivec3";
            case GL43C.GL_INT_VEC4 -> "ivec4";
            case GL43C.GL_UNSIGNED_INT -> "uint";
            case GL43C.GL_UNSIGNED_INT_VEC2 -> "uvec2";
            case GL43C.GL_UNSIGNED_INT_VEC3 -> "uvec3";
            case GL43C.GL_UNSIGNED_INT_VEC4 -> "uvec4";
            case GL43C.GL_BOOL -> "bool";
            case GL43C.GL_BOOL_VEC2 -> "bvec2";
            case GL43C.GL_BOOL_VEC3 -> "bvec3";
            case GL43C.GL_BOOL_VEC4 -> "bvec4";
            case GL43C.GL_FLOAT_MAT2 -> "mat2";
            case GL43C.GL_FLOAT_MAT3 -> "mat3";
            case GL43C.GL_FLOAT_MAT4 -> "mat4";
            case GL43C.GL_FLOAT_MAT2x3 -> "mat2x3";
            case GL43C.GL_FLOAT_MAT2x4 -> "mat2x4";
            case GL43C.GL_FLOAT_MAT3x2 -> "mat3x2";
            case GL43C.GL_FLOAT_MAT3x4 -> "mat3x4";
            case GL43C.GL_FLOAT_MAT4x2 -> "mat4x2";
            case GL43C.GL_FLOAT_MAT4x3 -> "mat4x3";
            default -> "glType#" + type;
        };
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

    /**
     * The GL program interface exposes the first-stage inputs and final-stage outputs, but not
     * every intermediate varying as a portable resource list. The linker has already accepted
     * the executable; retain the exact source-side varying contract and fail closed when the two
     * stages disagree on name, type, array cardinality, explicit location, or interpolation.
     */
    private static void validateStageLink(List<Variable> vertexOutputs, List<Variable> fragmentInputs) {
        Map<String, Variable> outputs = new HashMap<>();
        for (Variable output : vertexOutputs) {
            if (outputs.put(output.name(), output) != null) {
                throw new IllegalStateException("duplicate vertex output: " + output.name());
            }
        }
        for (Variable input : fragmentInputs) {
            Variable output = outputs.get(input.name());
            if (output == null) {
                throw new IllegalStateException("fragment input has no linked vertex output: " + input.name());
            }
            if (output.format() != input.format() || output.arrayElements() != input.arrayElements()
                    || output.interpolation() != input.interpolation()
                    || output.location() >= 0 && input.location() >= 0 && output.location() != input.location()) {
                throw new IllegalStateException("linked stage varying ABI differs: " + input.name());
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
            String rawName = GL43C.glGetProgramResourceName(programId, GL43C.GL_UNIFORM_BLOCK, index);
            String name = stripArraySuffix(rawName);
            BindingDescription description = descriptions.get(name);
            if (description == null || description.kind() != PipelineState.UniformKind.UNIFORM_BUFFER) {
                throw new IllegalStateException("linked uniform block is absent from the retained bind groups: " + name);
            }
            int[] values = resourceValues(programId, GL43C.GL_UNIFORM_BLOCK, index,
                    UNIFORM_BLOCK_PROPERTIES);
            int arrayElements = uniformBlockArrayElements(programId, index, rawName);
            if (values[0] <= 0) {
                throw new IllegalStateException("linked uniform block has no complete array/layout size: " + name);
            }
            result.add(description.toInterface(name, stages(values[1], values[2]), arrayElements, values[0]));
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
            result.add(description.toInterface(name, stages(values[3], values[4]), values[1], 0));
        }
        return List.copyOf(result);
    }

    /**
     * Derives active uniform-block array cardinality from linked member names.
     * GL_UNIFORM_BLOCK has no GL_ARRAY_SIZE property; asking for it generates
     * GL_INVALID_OPERATION on the driver. Array blocks must expose indexed
     * active members, otherwise the ABI is rejected instead of narrowed to one.
     */
    private static int uniformBlockArrayElements(int programId, int blockIndex, String blockName) {
        int count = GL43C.glGetProgramInterfacei(programId, GL43C.GL_UNIFORM,
                GL43C.GL_ACTIVE_RESOURCES);
        if (count < 0 || count > 16384) throw new IllegalStateException("invalid uniform member count");
        String baseName = stripArraySuffix(blockName);
        boolean arrayBlock = !baseName.equals(blockName);
        int maximumElement = -1;
        for (int index = 0; index < count; index++) {
            int memberBlock = resourceValues(programId, GL43C.GL_UNIFORM, index,
                    new int[]{GL43C.GL_BLOCK_INDEX})[0];
            if (memberBlock != blockIndex) continue;
            String memberName = GL43C.glGetProgramResourceName(programId, GL43C.GL_UNIFORM, index);
            int element = blockArrayElement(memberName, baseName);
            if (element >= 0) maximumElement = Math.max(maximumElement, element);
        }
        if (!arrayBlock) return 1;
        if (maximumElement < 0) {
            throw new IllegalStateException("linked uniform block array has no indexed active members: " + blockName);
        }
        return Math.addExact(maximumElement, 1);
    }

    private static int blockArrayElement(String memberName, String blockName) {
        if (memberName == null || !memberName.startsWith(blockName)) return -1;
        Matcher matcher = BLOCK_ARRAY_ELEMENT.matcher(memberName.substring(blockName.length()));
        return matcher.find() ? Integer.parseInt(matcher.group(1)) : -1;
    }

    static int[] uniformBlockResourceProperties() {
        return UNIFORM_BLOCK_PROPERTIES.clone();
    }

    private static String uniformBlockName(int programId, int blockIndex) {
        if (blockIndex < 0) throw new IllegalStateException("uniform member has no block index");
        int blockCount = GL43C.glGetProgramInterfacei(programId, GL43C.GL_UNIFORM_BLOCK,
                GL43C.GL_ACTIVE_RESOURCES);
        if (blockIndex >= blockCount) throw new IllegalStateException("uniform member block index is out of range");
        String name = GL43C.glGetProgramResourceName(programId, GL43C.GL_UNIFORM_BLOCK, blockIndex);
        if (name == null || name.isBlank()) throw new IllegalStateException("linked uniform block has no name");
        return stripArraySuffix(name);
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
        return resourceValues(programId, interfaceKind, index, properties, PROGRAM_RESOURCE_QUERY);
    }

    /**
     * Executes one linked-resource query while keeping LWJGL's two output buffers unambiguous.
     * The native signature places the optional result-count buffer before the parameter buffer;
     * reversing them silently limits the native query to one value and makes that value look like
     * the returned count. Keeping this adapter independently testable protects the ABI boundary
     * without requiring a live OpenGL context in the host-side semantic suite.
     */
    static int[] resourceValues(int programId, int interfaceKind, int index, int[] properties,
            ProgramResourceQuery query) {
        Objects.requireNonNull(properties, "properties");
        Objects.requireNonNull(query, "query");
        if (programId <= 0 || properties.length == 0 || properties.length > 64) {
            throw new IllegalArgumentException("invalid linked resource query");
        }
        var propertyBuffer = BufferUtils.createIntBuffer(properties.length).put(properties).flip();
        var valueBuffer = BufferUtils.createIntBuffer(properties.length);
        var lengthBuffer = BufferUtils.createIntBuffer(1);
        query.query(programId, interfaceKind, index, propertyBuffer, lengthBuffer, valueBuffer);
        if (lengthBuffer.get(0) != properties.length) {
            throw new IllegalStateException("incomplete linked resource reflection");
        }
        int[] result = new int[properties.length];
        valueBuffer.get(result);
        return result;
    }

    @FunctionalInterface
    interface ProgramResourceQuery {
        void query(int programId, int interfaceKind, int index, IntBuffer properties,
                IntBuffer resultLength, IntBuffer values);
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
        private PipelineState.InterfaceBinding toInterface(String name, Set<String> stages, int arrayElements,
                int byteSize) {
            return new PipelineState.InterfaceBinding(name, set, binding, kind, arrayElements, false, stages,
                    texelFormat, byteSize);
        }
    }
}
