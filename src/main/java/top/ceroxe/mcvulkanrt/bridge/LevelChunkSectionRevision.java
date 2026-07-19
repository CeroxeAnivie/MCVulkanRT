package top.ceroxe.mcvulkanrt.bridge;

/**
 * Renderer-visible content generation attached to Minecraft's mutable section.
 *
 * <p>The generation is metadata only. A {@code LevelChunkSection} must never
 * cross the asynchronous renderer boundary; workers consume immutable source
 * pages captured while the paletted container is acquired.</p>
 */
public interface LevelChunkSectionRevision {
    long mcvulkanrt$contentRevision();
}
