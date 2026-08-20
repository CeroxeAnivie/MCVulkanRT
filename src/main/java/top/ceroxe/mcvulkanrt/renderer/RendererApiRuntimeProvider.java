package top.ceroxe.mcvulkanrt.renderer;

import java.util.Objects;
import top.ceroxe.rt.renderer.api.RendererPreset;

/**
 * Service-provider contract for the executable RT backend integration.
 *
 * <p>RendererAPI intentionally accepts SPIR-V and typed RT state, not Minecraft GLSL.  The
 * provider is therefore the only place allowed to compile/validate the captured shader evidence
 * and assemble its exact RT pipeline, shader groups, bindings and composition request.</p>
 */
public interface RendererApiRuntimeProvider {
    RuntimePlan create();

    record RuntimePlan(RendererPreset preset, RendererApiFrameProvider frames,
            RendererApiFrameConsumer consumer) {
        public RuntimePlan {
            preset = Objects.requireNonNull(preset, "preset");
            frames = Objects.requireNonNull(frames, "frame provider");
            consumer = Objects.requireNonNull(consumer, "frame consumer");
        }
    }
}
