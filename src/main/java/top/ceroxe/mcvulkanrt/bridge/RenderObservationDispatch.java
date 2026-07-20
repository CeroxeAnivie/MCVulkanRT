package top.ceroxe.mcvulkanrt.bridge;

import top.ceroxe.mcvulkanrt.MCVulkanRT;
import top.ceroxe.mcvulkanrt.renderer.RendererFrameObservationPort;
import top.ceroxe.mcvulkanrt.renderer.RendererSceneObservationPort;

import java.util.Objects;
import java.util.function.Consumer;

/** Centralizes the fail-open observation boundary and fail-visible scene boundary. */
final class RenderObservationDispatch {
    private final RenderObservationFailures failures;

    RenderObservationDispatch(RenderObservationFailures failures) {
        this.failures = Objects.requireNonNull(failures, "failures");
    }

    void observeFrame(String hookName, Consumer<RendererFrameObservationPort> call) {
        Objects.requireNonNull(call, "call");
        try {
            call.accept(MCVulkanRT.frameObservations());
        } catch (RuntimeException | LinkageError failure) {
            failures.warn(hookName, failure);
        }
    }

    void observeScene(String hookName, Consumer<RendererSceneObservationPort> call) {
        Objects.requireNonNull(call, "call");
        try {
            call.accept(MCVulkanRT.sceneObservations());
        } catch (RuntimeException | LinkageError failure) {
            failures.warn(hookName, failure);
        }
    }

    /** Required renderer-owned mutations intentionally remain fail-visible. */
    void mutateScene(Consumer<RendererSceneObservationPort> call) {
        Objects.requireNonNull(call, "call").accept(MCVulkanRT.sceneObservations());
    }
}
