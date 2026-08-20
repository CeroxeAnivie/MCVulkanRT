package top.ceroxe.mcvulkanrt.renderer;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import top.ceroxe.mcvulkanrt.semantic.PipelineState;
import top.ceroxe.mcvulkanrt.semantic.VertexLayout;

/**
 * Bounded, render-thread-only discovery output for the captured shader interface.
 *
 * <p>A trace shader pack is keyed by the captured executable program, not by a Minecraft content
 * category.  This probe therefore records only generic facts needed to author that mapping: the
 * content-derived program key, vertex attributes, and named buffer/image bindings.  It never
 * reads payload bytes, retains a captured frame, or runs during ordinary rendering.</p>
 */
public final class RendererApiCaptureProbe {
    private static final Logger LOGGER = LoggerFactory.getLogger("MCVulkanRT/CaptureProbe");
    private static final boolean ENABLED = Boolean.getBoolean("mcvulkanrt.rt.captureProbe");
    private static final int MAXIMUM_PROGRAMS = maximumPrograms();
    private static final Set<String> EMITTED = new HashSet<>();

    private RendererApiCaptureProbe() {
    }

    private static int maximumPrograms() {
        int value = Integer.getInteger("mcvulkanrt.rt.captureProbe.maximumPrograms", 4096);
        if (value <= 0 || value > 65_536) {
            throw new IllegalArgumentException("capture-probe maximumPrograms must be in 1..65536");
        }
        return value;
    }

    /** Returns whether the optional diagnostic probe was enabled before client initialization. */
    static boolean enabled() {
        return ENABLED;
    }

    /**
     * Observes one still-live capture record.  The caller owns the record's lifetime; this method
     * must never retain it or force a frame freeze merely to print a shader-pack key.
     */
    static synchronized void observe(PipelineState pipeline, List<String> uniforms, List<String> textures,
            boolean indexed, int baseVertex, int firstElement, int elementCount, int instanceCount,
            int firstInstance) {
        Objects.requireNonNull(pipeline, "pipeline");
        Objects.requireNonNull(uniforms, "uniforms");
        Objects.requireNonNull(textures, "textures");
        if (!ENABLED || !pipeline.shaders().executable()) return;
        String key = SpirvProgramKey.from(pipeline).sha256();
        if (EMITTED.contains(key)) return;
        if (EMITTED.size() >= MAXIMUM_PROGRAMS) {
            LOGGER.warn("capture-probe capacity reached; distinctPrograms={} maximum={}",
                    EMITTED.size(), MAXIMUM_PROGRAMS);
            return;
        }
        EMITTED.add(key);
        LOGGER.info("capture-probe pipeline key={} label={} topology={} vertices={} uniforms={} textures={}",
                key, pipeline.label(), pipeline.topology(), vertexLayout(pipeline),
                sorted(uniforms), sorted(textures));
        LOGGER.info("capture-probe draw key={} indexed={} baseVertex={} firstElement={} elementCount={} "
                        + "instanceCount={} firstInstance={}",
                key, indexed, baseVertex, firstElement, elementCount, instanceCount, firstInstance);
    }

    private static List<String> sorted(List<String> values) {
        ArrayList<String> result = new ArrayList<>(values);
        result.sort(Comparator.naturalOrder());
        return List.copyOf(result);
    }

    private static List<String> vertexLayout(PipelineState pipeline) {
        ArrayList<String> attributes = new ArrayList<>();
        for (PipelineState.VertexBinding binding : pipeline.vertexBindings()) {
            VertexLayout layout = binding.layout();
            for (VertexLayout.Attribute attribute : layout.attributes()) {
                attributes.add(binding.slot() + ":" + attribute.name() + ":" + attribute.column()
                        + ":" + attribute.format() + ":offset=" + attribute.offset()
                        + ":stride=" + layout.stride() + ":stepRate=" + layout.stepRate());
            }
        }
        attributes.sort(Comparator.naturalOrder());
        return List.copyOf(attributes);
    }
}
