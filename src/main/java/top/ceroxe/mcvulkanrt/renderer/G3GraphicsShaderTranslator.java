package top.ceroxe.mcvulkanrt.renderer;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import top.ceroxe.mcvulkanrt.semantic.PipelineState;
import top.ceroxe.mcvulkanrt.semantic.SemanticFormat;

/**
 * Converts the conservative GLSL subset captured by G2 into Vulkan GLSL source.
 *
 * <p>This is deliberately a source-level ABI adapter, not a shader rewriter with
 * guessed semantics. It only changes backend spelling and adds locations/binding
 * qualifiers already proved by the linked G2 reflection. Unsupported OpenGL
 * constructs remain rejected before a native pipeline is created.</p>
 */
final class G3GraphicsShaderTranslator {
    private static final Pattern VERSION = Pattern.compile("(?m)^\\s*#version\\s+(\\d+).*$", Pattern.MULTILINE);
    private static final Pattern INTERFACE = Pattern.compile(
            "(?m)^(\\s*)(?:(layout\\s*\\(([^)]*)\\)\\s*)?)(?:(flat|noperspective|smooth|centroid|sample)\\s+)?"
                    + "(in|out)\\s+([A-Za-z_][A-Za-z0-9_]*(?:\\s*\\[[^]]+\\])?)\\s+"
                    + "([A-Za-z_][A-Za-z0-9_]*)(\\s*\\[[^]]+\\])?\\s*;");
    private static final Pattern BLOCK = Pattern.compile(
            "(?m)(layout\\s*\\(([^)]*)\\)\\s*)?uniform\\s+([A-Za-z_][A-Za-z0-9_]*)\\s*\\{");
    private static final Pattern OPAQUE_UNIFORM = Pattern.compile(
            "(?m)^(\\s*)(uniform\\s+)((?:[iu]?sampler|image|subpassInput)[A-Za-z0-9_]*)\\s+"
                    + "([A-Za-z_][A-Za-z0-9_]*)(\\s*\\[[^]]+\\])?\\s*;");
    private static final Pattern PLAIN_UNIFORM = Pattern.compile(
            "(?m)^\\s*uniform\\s+(?!(?:[iu]?sampler|image|subpassInput))("
                    + "[A-Za-z_][A-Za-z0-9_]*(?:\\s*\\[[^]]+\\])?)\\s+"
                    + "([A-Za-z_][A-Za-z0-9_]*)(?:\\s*\\[[^]]+\\])?\\s*;");

    private G3GraphicsShaderTranslator() {
    }

    static Translation translate(PipelineState.ShaderProgram shader,
            PipelineState.ShaderInterface contract) {
        Objects.requireNonNull(shader, "shader");
        Objects.requireNonNull(contract, "contract");
        String vertex = shader.vertexSource().filter(value -> !value.isBlank()).orElseThrow(
                () -> new IllegalArgumentException("vertex shader source is unavailable"));
        String fragment = shader.fragmentSource().filter(value -> !value.isBlank()).orElseThrow(
                () -> new IllegalArgumentException("fragment shader source is unavailable"));
        if (!shader.executable()) throw new IllegalArgumentException("captured shader ABI is incomplete");
        BindingMap bindings = BindingMap.from(contract);
        return new Translation(rewrite(vertex, true, contract, bindings),
                rewrite(fragment, false, contract, bindings), bindings.entries());
    }

    private static String rewrite(String source, boolean vertex, PipelineState.ShaderInterface contract,
            BindingMap bindings) {
        if (source.indexOf("#moj_import") >= 0 || source.indexOf("#error") >= 0) {
            throw new IllegalArgumentException("shader source still contains unresolved preprocessor directives");
        }
        if (source.indexOf("gl_PerVertex") >= 0 || source.matches("(?s).*\\bsubpassInput\\b.*")) {
            throw new IllegalArgumentException("shader uses an unsupported Vulkan interface construct");
        }
        Matcher version = VERSION.matcher(source);
        if (!version.find()) throw new IllegalArgumentException("shader source has no explicit version");
        int glslVersion = Integer.parseInt(version.group(1));
        if (glslVersion > 460) throw new IllegalArgumentException("shader GLSL version is not portable: " + glslVersion);
        String result = version.replaceFirst("#version 450");
        result = result.replace("gl_VertexID", "gl_VertexIndex")
                .replace("gl_InstanceID", "gl_InstanceIndex");
        if (vertex && contract.vertexInputs().isEmpty() && result.indexOf("gl_VertexIndex") < 0) {
            throw new IllegalArgumentException("vertexless shader does not prove gl_VertexIndex generation");
        }
        result = addInterfaceLocations(result, vertex, contract);
        requireDeclaredInterfaces(result, vertex ? contract.vertexInputs() : contract.fragmentInputs(), "input");
        requireDeclaredInterfaces(result, vertex ? contract.vertexOutputs() : contract.fragmentOutputs(), "output");
        result = addBlockBindings(result, bindings);
        result = addOpaqueBindings(result, bindings);
        Matcher plain = PLAIN_UNIFORM.matcher(result);
        if (plain.find()) throw new IllegalArgumentException("plain non-block uniform cannot be represented exactly: "
                + plain.group(2));
        return result;
    }

    private static void requireDeclaredInterfaces(String source, List<PipelineState.StageVariable> variables,
        String direction) {
        for (PipelineState.StageVariable variable : variables) {
            if (variable.name().startsWith("gl_")) continue;
            if (variable.location() < 0) {
                // An inactive stage output is a linked fact, not an ABI input.
                // It may remain as a private shader variable after removing the
                // output storage qualifier; an unlocated input cannot be
                // reconstructed without inventing vertex data.
                if ("output".equals(direction)) continue;
                throw new IllegalArgumentException("reflected " + direction
                        + " has no exact location: " + variable.name());
            }
            if (!Pattern.compile("(?s)\\b" + Pattern.quote(variable.name()) + "\\b").matcher(source).find()) {
                throw new IllegalArgumentException("reflected " + direction
                        + " is absent from shader source: " + variable.name());
            }
        }
    }

    private static String addInterfaceLocations(String source, boolean vertex,
            PipelineState.ShaderInterface contract) {
        Map<String, Integer> locations = new HashMap<>();
        if (vertex) {
            for (PipelineState.StageVariable variable : contract.vertexInputs()) {
                if (variable.location() >= 0) locations.put(variable.name(), variable.location());
            }
            for (PipelineState.StageVariable variable : contract.vertexOutputs()) {
                if (variable.location() >= 0) locations.put(variable.name(), variable.location());
            }
        } else {
            for (PipelineState.StageVariable variable : contract.fragmentInputs()) {
                if (variable.location() >= 0) locations.put(variable.name(), variable.location());
            }
            for (PipelineState.StageVariable variable : contract.fragmentOutputs()) {
                if (variable.location() >= 0) locations.put(variable.name(), variable.location());
            }
        }
        Matcher matcher = INTERFACE.matcher(source);
        StringBuffer output = new StringBuffer();
        while (matcher.find()) {
            String layout = matcher.group(3);
            String name = matcher.group(7);
            if (layout != null && layout.matches("(?s).*\\blocation\\s*=.*")) {
                matcher.appendReplacement(output, Matcher.quoteReplacement(matcher.group()));
                continue;
            }
            Integer location = locations.get(name);
            if (location == null) {
                if (name.startsWith("gl_")) {
                    matcher.appendReplacement(output, Matcher.quoteReplacement(matcher.group()));
                    continue;
                }
                if ("out".equals(matcher.group(5))) {
                    // GL_PROGRAM_OUTPUT is the linked truth for fragment (and
                    // other terminal) outputs.  A source declaration absent
                    // from the active reflection is therefore unobservable at
                    // the pipeline boundary. Keep its calculations as a
                    // private global while removing the Vulkan interface ABI.
                    String replacement = matcher.group(1) + matcher.group(6) + " " + name
                            + (matcher.group(8) == null ? "" : matcher.group(8)) + ";";
                    matcher.appendReplacement(output, Matcher.quoteReplacement(replacement));
                    continue;
                }
                throw new IllegalArgumentException("linked interface has no location for " + name);
            }
            String qualifier = matcher.group(4) == null ? "" : matcher.group(4) + " ";
            String replacement = matcher.group(1) + "layout(location=" + location + ") " + qualifier
                    + matcher.group(5) + " " + matcher.group(6) + " " + name
                    + (matcher.group(8) == null ? "" : matcher.group(8)) + ";";
            matcher.appendReplacement(output, Matcher.quoteReplacement(replacement));
        }
        matcher.appendTail(output);
        return output.toString();
    }

    private static String addBlockBindings(String source, BindingMap bindings) {
        Matcher matcher = BLOCK.matcher(source);
        StringBuffer output = new StringBuffer();
        while (matcher.find()) {
            String layout = matcher.group(2) == null ? "" : matcher.group(2);
            String name = matcher.group(3);
            Binding binding = bindings.byName(name);
            if (binding == null || binding.kind() != PipelineState.UniformKind.UNIFORM_BUFFER) {
                throw new IllegalArgumentException("uniform block is absent from linked ABI: " + name);
            }
            if (layout.matches("(?s).*\\bset\\s*=.*") || layout.matches("(?s).*\\bbinding\\s*=.*")) {
                matcher.appendReplacement(output, Matcher.quoteReplacement(matcher.group()));
            } else {
                String suffix = layout.isBlank() ? "" : ", " + layout.trim();
                matcher.appendReplacement(output, Matcher.quoteReplacement(
                        "layout(set=0, binding=" + binding.binding() + suffix + ") uniform " + name + "{"));
            }
        }
        matcher.appendTail(output);
        return output.toString();
    }

    private static String addOpaqueBindings(String source, BindingMap bindings) {
        Matcher matcher = OPAQUE_UNIFORM.matcher(source);
        StringBuffer output = new StringBuffer();
        while (matcher.find()) {
            String name = matcher.group(4);
            Binding binding = bindings.byName(name);
            if (binding == null || binding.kind() != PipelineState.UniformKind.SAMPLER) {
                throw new IllegalArgumentException("opaque uniform is absent from linked ABI: " + name);
            }
            String array = matcher.group(5) == null ? "" : matcher.group(5);
            String replacement = matcher.group(1) + "layout(set=0, binding=" + binding.binding()
                    + ") uniform " + matcher.group(3) + " " + name + array + ";";
            matcher.appendReplacement(output, Matcher.quoteReplacement(replacement));
        }
        matcher.appendTail(output);
        return output.toString();
    }

    record Translation(String vertexSource, String fragmentSource, List<Binding> bindings) {
        Translation {
            Objects.requireNonNull(vertexSource, "vertexSource");
            Objects.requireNonNull(fragmentSource, "fragmentSource");
            bindings = List.copyOf(Objects.requireNonNull(bindings, "bindings"));
        }
    }

    record Binding(String name, int binding, PipelineState.UniformKind kind) {
        Binding {
            if (name == null || name.isBlank() || binding < 0 || kind == null) {
                throw new IllegalArgumentException("invalid translated shader binding");
            }
        }
    }

    private static final class BindingMap {
        private final List<Binding> values;
        private final Map<String, Binding> byName;

        private BindingMap(List<Binding> values) {
            this.values = List.copyOf(values);
            this.byName = new HashMap<>();
            for (Binding value : values) byName.put(value.name(), value);
        }

        static BindingMap from(PipelineState.ShaderInterface contract) {
            ArrayList<Binding> values = new ArrayList<>();
            int binding = 0;
            for (PipelineState.InterfaceBinding value : contract.bindings()) {
                if (value.kind() == PipelineState.UniformKind.TEXEL_BUFFER) {
                    throw new IllegalArgumentException("texel-buffer shader binding is not portable in G3 graphics");
                }
                values.add(new Binding(value.name(), binding++, value.kind()));
            }
            return new BindingMap(values);
        }

        Binding byName(String name) { return byName.get(name); }
        List<Binding> entries() { return values; }
    }
}
