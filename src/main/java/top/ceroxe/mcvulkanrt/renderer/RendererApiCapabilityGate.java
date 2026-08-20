package top.ceroxe.mcvulkanrt.renderer;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import top.ceroxe.rt.renderer.api.RenderingSemanticCapabilities;

/**
 * Validates the executable RendererAPI features required before any captured transaction is sent
 * to the generic Vulkan command lane.
 *
 * <p>An API artifact on the class path is not execution evidence. The provider must independently
 * advertise every listed feature as executable; otherwise the integration remains unavailable and
 * the precise missing capability is retained for diagnostics.</p>
 */
public final class RendererApiCapabilityGate {
    private static final List<RenderingSemanticCapabilities.Feature> REQUIRED_FEATURES = List.of(
            RenderingSemanticCapabilities.Feature.VERSIONED_BUFFERS,
            RenderingSemanticCapabilities.Feature.VERSIONED_TEXTURES,
            RenderingSemanticCapabilities.Feature.TEXTURE_VIEWS,
            RenderingSemanticCapabilities.Feature.SAMPLERS,
            RenderingSemanticCapabilities.Feature.SPIRV_SHADER_MODULES,
            RenderingSemanticCapabilities.Feature.GRAPHICS_PIPELINES,
            RenderingSemanticCapabilities.Feature.RENDER_PASSES,
            RenderingSemanticCapabilities.Feature.DIRECT_DRAW,
            RenderingSemanticCapabilities.Feature.INDEXED_DRAW,
            RenderingSemanticCapabilities.Feature.INSTANCED_DRAW,
            RenderingSemanticCapabilities.Feature.INDIRECT_DRAW,
            RenderingSemanticCapabilities.Feature.BUFFER_UPLOAD,
            RenderingSemanticCapabilities.Feature.TEXTURE_UPLOAD,
            RenderingSemanticCapabilities.Feature.BUFFER_COPY,
            RenderingSemanticCapabilities.Feature.TEXTURE_COPY,
            RenderingSemanticCapabilities.Feature.BUFFER_TO_TEXTURE_COPY,
            RenderingSemanticCapabilities.Feature.TEXTURE_TO_BUFFER_COPY,
            RenderingSemanticCapabilities.Feature.COLOR_CLEAR,
            RenderingSemanticCapabilities.Feature.DEPTH_STENCIL_CLEAR,
            RenderingSemanticCapabilities.Feature.EXPLICIT_BARRIERS
    );

    private static final List<RenderingSemanticCapabilities.Feature> REQUIRED_RT_FEATURES = List.of(
            RenderingSemanticCapabilities.Feature.RAY_TRACING_PIPELINES,
            RenderingSemanticCapabilities.Feature.ACCELERATION_STRUCTURE_BUILDS,
            RenderingSemanticCapabilities.Feature.RAY_TRACING_DISPATCH,
            RenderingSemanticCapabilities.Feature.FRAME_COMPOSITION,
            RenderingSemanticCapabilities.Feature.EXTERNAL_FRAME_CONSUMER
    );

    /**
     * Features needed by the synchronous resource projection path.  An RT provider may consume
     * the captured draw facts directly and therefore must not be forced to advertise a graphics
     * command mirror merely to publish buffers, textures, views, and transfer evidence.
     */
    private static final List<RenderingSemanticCapabilities.Feature> REQUIRED_RESOURCE_FEATURES = List.of(
            RenderingSemanticCapabilities.Feature.VERSIONED_BUFFERS,
            RenderingSemanticCapabilities.Feature.VERSIONED_TEXTURES,
            RenderingSemanticCapabilities.Feature.TEXTURE_VIEWS,
            RenderingSemanticCapabilities.Feature.SAMPLERS,
            RenderingSemanticCapabilities.Feature.BUFFER_UPLOAD,
            RenderingSemanticCapabilities.Feature.TEXTURE_UPLOAD,
            RenderingSemanticCapabilities.Feature.BUFFER_COPY,
            RenderingSemanticCapabilities.Feature.TEXTURE_COPY,
            RenderingSemanticCapabilities.Feature.BUFFER_TO_TEXTURE_COPY,
            RenderingSemanticCapabilities.Feature.TEXTURE_TO_BUFFER_COPY,
            RenderingSemanticCapabilities.Feature.COLOR_CLEAR,
            RenderingSemanticCapabilities.Feature.DEPTH_STENCIL_CLEAR,
            RenderingSemanticCapabilities.Feature.EXPLICIT_BARRIERS
    );

    private RendererApiCapabilityGate() {
    }

    /**
     * Takes one immutable provider snapshot without assuming that advertised API types execute.
     */
    public static Report assess(RenderingSemanticCapabilities capabilities) {
        return assess(capabilities, REQUIRED_FEATURES);
    }

    /** Checks only the resource/lifetime subset used by the resource-only projector. */
    public static Report assessResourceProjection(RenderingSemanticCapabilities capabilities) {
        return assess(capabilities, REQUIRED_RESOURCE_FEATURES);
    }

    /** Checks the additional evidence needed before an RT output can reach the host target. */
    public static Report assessRtTakeover(RenderingSemanticCapabilities capabilities) {
        List<RenderingSemanticCapabilities.Feature> required = new ArrayList<>(REQUIRED_RESOURCE_FEATURES);
        required.addAll(REQUIRED_RT_FEATURES);
        return assess(capabilities, List.copyOf(required));
    }

    private static Report assess(RenderingSemanticCapabilities capabilities,
            List<RenderingSemanticCapabilities.Feature> requiredFeatures) {
        Objects.requireNonNull(capabilities, "capabilities");
        Objects.requireNonNull(requiredFeatures, "requiredFeatures");
        EnumMap<RenderingSemanticCapabilities.Feature, String> missing =
                new EnumMap<>(RenderingSemanticCapabilities.Feature.class);
        for (RenderingSemanticCapabilities.Feature feature : requiredFeatures) {
            RenderingSemanticCapabilities.Entry entry = capabilities.feature(feature);
            if (!entry.executable()) {
                missing.put(feature, entry.detail());
            }
        }
        return new Report(Map.copyOf(missing), requiredFeatures);
    }

    /**
     * Requires the provider to expose the complete generic execution subset.
     */
    public static void requireExecutable(RenderingSemanticCapabilities capabilities) {
        assess(capabilities).requireExecutable();
    }

    public static void requireResourceProjection(RenderingSemanticCapabilities capabilities) {
        assessResourceProjection(capabilities).requireExecutable();
    }

    public static void requireRtTakeover(RenderingSemanticCapabilities capabilities) {
        assessRtTakeover(capabilities).requireExecutable();
    }

    /** Requires only executable RT dispatch; presentation is a separate negotiated contract. */
    public static void requireRayTracingExecution(RenderingSemanticCapabilities capabilities) {
        List<RenderingSemanticCapabilities.Feature> required = new ArrayList<>(REQUIRED_RESOURCE_FEATURES);
        required.addAll(REQUIRED_RT_FEATURES.subList(0, 3));
        assess(capabilities, List.copyOf(required)).requireExecutable();
    }

    /** Immutable, bounded capability failure report suitable for readiness diagnostics. */
    public record Report(Map<RenderingSemanticCapabilities.Feature, String> missing,
            List<RenderingSemanticCapabilities.Feature> requiredFeatures) {
        public Report {
            missing = Map.copyOf(Objects.requireNonNull(missing, "missing"));
            requiredFeatures = List.copyOf(Objects.requireNonNull(requiredFeatures, "requiredFeatures"));
            for (Map.Entry<RenderingSemanticCapabilities.Feature, String> entry : missing.entrySet()) {
                Objects.requireNonNull(entry.getKey(), "missing feature");
                if (Objects.requireNonNull(entry.getValue(), "missing detail").isBlank()) {
                    throw new IllegalArgumentException("Missing capability detail is blank");
                }
            }
        }

        /** Returns true only when every required feature has executable provider evidence. */
        public boolean executable() {
            return missing.isEmpty();
        }

        /** Fails closed with a deterministic list of exactly the unavailable provider features. */
        public void requireExecutable() {
            if (executable()) return;
            List<String> details = new ArrayList<>(missing.size());
            requiredFeatures.stream().filter(missing::containsKey).forEach(feature ->
                    details.add(feature + "=" + missing.get(feature)));
            throw new IllegalStateException("RendererAPI provider lacks executable semantic features: "
                    + String.join(", ", details));
        }
    }
}
