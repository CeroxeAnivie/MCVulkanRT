package top.ceroxe.mcvulkanrt.bridge;

/**
 * Stable Minecraft/Mixin observation surface.
 *
 * <p>The inherited entry points are a temporary migration seam while the
 * former static implementation is partitioned into explicit owners. No new
 * hook should be added to {@link RenderObservationRuntime}; the completed
 * facade will contain only explicit one-hop delegates.</p>
 */
public final class RenderObservationHooks extends RenderObservationRuntime {
    private RenderObservationHooks() {
    }
}
