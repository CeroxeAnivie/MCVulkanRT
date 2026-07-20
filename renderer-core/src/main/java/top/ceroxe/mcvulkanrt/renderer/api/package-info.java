/**
 * Stable host-facing API for the standalone Java Vulkan ray tracing renderer.
 *
 * <p>Types below this package implement renderer internals and observability contracts. Embedding
 * applications should compose through {@link top.ceroxe.mcvulkanrt.renderer.api.JavaRtRenderer}
 * and translate their world format into renderer-owned immutable scene transactions.</p>
 */
package top.ceroxe.mcvulkanrt.renderer.api;
