package top.ceroxe.mcvulkanrt.renderer;

import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import top.ceroxe.mcvulkanrt.semantic.PipelineState;
import top.ceroxe.rt.renderer.api.BindingKey;
import top.ceroxe.rt.renderer.api.BindingLayout;
import top.ceroxe.rt.renderer.api.GraphicsPipelineState;
import top.ceroxe.rt.renderer.api.ShaderProgram;

/**
 * Supplies a validated RendererAPI graphics pipeline for one captured executable pipeline.
 *
 * <p>The capture layer is not allowed to invent SPIR-V or infer descriptor locations from names.
 * A provider must compile/validate the captured executable and return the exact binding-name map
 * used by that binary. Returning {@link Optional#empty()} is the only correct result when that
 * evidence is unavailable.</p>
 */
@FunctionalInterface
public interface RendererApiShaderProvider {
    Optional<ResolvedPipeline> resolve(PipelineState captured);

    record ResolvedPipeline(GraphicsPipelineState pipeline, BindingLayout layout,
            Map<String, BindingKey> names) {
        public ResolvedPipeline {
            Objects.requireNonNull(pipeline, "pipeline");
            Objects.requireNonNull(layout, "layout");
            names = Map.copyOf(Objects.requireNonNull(names, "names"));
            if (pipeline.program().kind() != ShaderProgram.Kind.GRAPHICS) {
                throw new IllegalArgumentException("graphics projection received a non-graphics program");
            }
            if (!pipeline.program().bindingLayout().entries().equals(layout.entries())) {
                throw new IllegalArgumentException("pipeline and provider binding layouts differ");
            }
            java.util.HashSet<BindingKey> mappedKeys = new java.util.HashSet<>();
            for (Map.Entry<String, BindingKey> entry : names.entrySet()) {
                if (entry.getKey().isBlank()) throw new IllegalArgumentException("Binding name is blank");
                Objects.requireNonNull(entry.getValue(), "binding key");
                layout.require(entry.getValue());
                if (!mappedKeys.add(entry.getValue())) {
                    throw new IllegalArgumentException("Two captured binding names map to one API binding: "
                            + entry.getValue());
                }
            }
        }
    }
}
