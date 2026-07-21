/**
 * Stable, host-facing contracts for the standalone Java Vulkan RT renderer.
 *
 * <p>This package contains facts and ownership protocols only. It deliberately
 * excludes scene caches, scheduling policy, acceleration structures, descriptor
 * state, shader tables, and source-engine concepts. A host translates its world
 * into immutable transactions; the renderer exclusively decides how those facts
 * become persistent GPU scene state.</p>
 */
package top.ceroxe.mcvulkanrt.renderer.api;
