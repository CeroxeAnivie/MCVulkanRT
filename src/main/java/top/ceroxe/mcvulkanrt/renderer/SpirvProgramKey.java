package top.ceroxe.mcvulkanrt.renderer;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import top.ceroxe.mcvulkanrt.semantic.PipelineState;
import top.ceroxe.mcvulkanrt.semantic.SemanticFormat;
import top.ceroxe.mcvulkanrt.semantic.VertexLayout;

/**
 * Content-derived identity for a Vulkan shader-program compilation.
 *
 * <p>The key deliberately excludes host object identity and draw-local values. It includes every
 * captured input that can affect GLSL preprocessing, vertex-stage interface validation, or binding
 * reflection. A cache keyed by this value can compile once for an unchanged program while safely
 * invalidating when source, definitions, bindings, or vertex interfaces actually change.</p>
 */
public final class SpirvProgramKey {
    private static final byte[] DOMAIN = "MCVulkanRT/SPIRV-program/v1".getBytes(StandardCharsets.UTF_8);

    private final String sha256;

    private SpirvProgramKey(String sha256) {
        this.sha256 = sha256;
    }

    /**
     * Rehydrates a key recorded by an external shader-pack manifest.
     *
     * <p>The manifest stores the already canonical SHA-256 value produced from the captured
     * raster program.  Reconstructing the key is deliberately limited to a strict lowercase
     * hexadecimal digest; callers cannot smuggle source text or object identity into the lookup
     * table.</p>
     */
    public static SpirvProgramKey fromSha256(String sha256) {
        Objects.requireNonNull(sha256, "sha256");
        if (sha256.length() != 64 || !sha256.chars().allMatch(SpirvProgramKey::isLowerHex)) {
            throw new IllegalArgumentException("shader-pack key must be a lowercase SHA-256 digest");
        }
        return new SpirvProgramKey(sha256);
    }

    /**
     * Derives an immutable identity from a fully captured executable program.
     */
    public static SpirvProgramKey from(PipelineState pipeline) {
        Objects.requireNonNull(pipeline, "pipeline");
        PipelineState.ShaderProgram shaders = pipeline.shaders();
        if (!shaders.sourceAvailable()) {
            throw new IllegalStateException("Cannot compile a pipeline without both captured GLSL stages");
        }
        CanonicalDigest digest = new CanonicalDigest();
        digest.bytes(DOMAIN);
        digest.text(shaders.vertexModule());
        digest.text(shaders.fragmentModule());
        digest.text(shaders.vertexEntryPoint());
        digest.text(shaders.fragmentEntryPoint());
        digest.text(shaders.vertexSource().orElseThrow());
        digest.text(shaders.fragmentSource().orElseThrow());

        List<Map.Entry<String, String>> definitions = new ArrayList<>(shaders.values().entrySet());
        definitions.sort(Map.Entry.comparingByKey());
        digest.number(definitions.size());
        for (Map.Entry<String, String> definition : definitions) {
            digest.text(definition.getKey());
            digest.text(definition.getValue());
        }

        List<String> flags = new ArrayList<>(shaders.flags());
        flags.sort(String::compareTo);
        digest.number(flags.size());
        flags.forEach(digest::text);

        digest.number(shaders.bindGroups().size());
        for (PipelineState.BindGroup group : shaders.bindGroups()) {
            digest.number(group.samplers().size());
            group.samplers().forEach(digest::text);
            digest.number(group.uniforms().size());
            for (PipelineState.UniformBinding uniform : group.uniforms()) {
                digest.text(uniform.name());
                digest.text(uniform.kind().name());
                digest.text(uniform.texelFormat().map(Enum::name).orElse(""));
            }
        }
        // An absent linked ABI is deliberately distinguishable from a reflected program. The
        // shader-pack admission gate still rejects the former; keeping the bit in the key avoids
        // accidentally resolving an incomplete source-only capture to a reflected pack entry.
        digest.number(shaders.interfaceContract().isPresent() ? 1 : 0);

        List<PipelineState.VertexBinding> bindings = new ArrayList<>(pipeline.vertexBindings());
        bindings.sort(Comparator.comparingInt(PipelineState.VertexBinding::slot));
        digest.number(bindings.size());
        for (PipelineState.VertexBinding binding : bindings) {
            digest.number(binding.slot());
            appendLayout(digest, binding.layout());
        }
        // The same executable shader can be used with different fixed-function contracts. Those
        // contracts affect culling, depth, blending, topology, and therefore RT hit semantics;
        // leaving them out would select one shader-pack entry for visibly different draws.
        digest.text(pipeline.topology().name());
        digest.text(pipeline.raster().polygonMode().name());
        digest.number(pipeline.raster().cullBackFaces() ? 1 : 0);
        digest.text(pipeline.raster().frontFace().name());
        digest.number(pipeline.raster().stencil().isPresent() ? 1 : 0);
        pipeline.raster().stencil().ifPresent(stencil -> {
            digest.text(stencil.comparison().name());
            digest.number(stencil.reference());
            digest.number(stencil.compareMask());
            digest.number(stencil.writeMask());
            digest.text(stencil.failOperation().name());
            digest.text(stencil.passOperation().name());
            digest.text(stencil.depthFailOperation().name());
        });
        digest.number(pipeline.raster().multisample().sampleCount());
        digest.number(pipeline.raster().multisample().alphaToCoverage() ? 1 : 0);
        digest.number(pipeline.raster().multisample().sampleShading() ? 1 : 0);
        digest.number(pipeline.colorTargets().size());
        for (PipelineState.ColorTarget target : pipeline.colorTargets()) {
            target.format().ifPresentOrElse(value -> appendFormat(digest, value), () -> digest.text("NONE"));
            digest.number(target.writeMask());
            target.blend().ifPresentOrElse(value -> {
                digest.text("BLEND");
                appendBlendEquation(digest, value.color());
                appendBlendEquation(digest, value.alpha());
            }, () -> digest.text("NO_BLEND"));
        }
        digest.number(pipeline.depthState().isPresent() ? 1 : 0);
        pipeline.depthState().ifPresent(value -> {
            digest.text(value.comparison().name());
            digest.number(value.writeEnabled() ? 1 : 0);
            digest.number(Float.floatToIntBits(value.biasScale()));
            digest.number(Float.floatToIntBits(value.biasConstant()));
        });
        return new SpirvProgramKey(digest.finish());
    }

    /** Returns the stable lower-case SHA-256 identity; source text is never exposed by this key. */
    public String sha256() {
        return sha256;
    }

    @Override
    public boolean equals(Object other) {
        return this == other || other instanceof SpirvProgramKey key && sha256.equals(key.sha256);
    }

    @Override
    public int hashCode() {
        return sha256.hashCode();
    }

    @Override
    public String toString() {
        return "SpirvProgramKey[sha256=" + sha256 + ']';
    }

    private static void appendLayout(CanonicalDigest digest, VertexLayout layout) {
        digest.number(layout.stride());
        digest.number(layout.stepRate());
        List<VertexLayout.Attribute> attributes = new ArrayList<>(layout.attributes());
        attributes.sort(Comparator.comparing(VertexLayout.Attribute::name)
                .thenComparingInt(VertexLayout.Attribute::column)
                .thenComparingInt(VertexLayout.Attribute::offset)
                .thenComparing(attribute -> attribute.format().name()));
        digest.number(attributes.size());
        for (VertexLayout.Attribute attribute : attributes) {
            digest.text(attribute.name());
            digest.number(attribute.column());
            digest.number(attribute.offset());
            appendFormat(digest, attribute.format());
        }
    }

    private static void appendFormat(CanonicalDigest digest, SemanticFormat format) {
        digest.text(format.name());
        digest.text(format.encoding().name());
        digest.number(format.componentBits());
        digest.number(format.componentCount());
        digest.text(format.aspect().name());
    }

    private static void appendBlendEquation(CanonicalDigest digest, PipelineState.BlendEquation equation) {
        digest.text(equation.source().name());
        digest.text(equation.destination().name());
        digest.text(equation.operation().name());
    }

    private static boolean isLowerHex(int value) {
        return value >= '0' && value <= '9' || value >= 'a' && value <= 'f';
    }

    private static final class CanonicalDigest {
        private final MessageDigest digest;

        private CanonicalDigest() {
            try {
                digest = MessageDigest.getInstance("SHA-256");
            } catch (NoSuchAlgorithmException exception) {
                throw new AssertionError("Java runtime has no SHA-256 implementation", exception);
            }
        }

        private void text(String value) {
            byte[] bytes = Objects.requireNonNull(value, "value").getBytes(StandardCharsets.UTF_8);
            number(bytes.length);
            bytes(bytes);
        }

        private void number(int value) {
            digest.update((byte)(value >>> 24));
            digest.update((byte)(value >>> 16));
            digest.update((byte)(value >>> 8));
            digest.update((byte)value);
        }

        private void bytes(byte[] value) {
            digest.update(value);
        }

        private String finish() {
            return HexFormat.of().formatHex(digest.digest());
        }
    }
}
