package top.ceroxe.mcvulkanrt.minecraft.world;

import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;

import java.util.Objects;

/**
 * Local version vector for one live section incarnation.
 *
 * <p>Incarnation prevents a late worker result from matching a section that retired and later
 * re-entered at the same coordinate. Revisions remain local so unrelated sections and dependency
 * lanes can continue without a global epoch barrier.</p>
 */
public record McSectionRevision(
        long worldEpoch,
        SectionKey sectionKey,
        long incarnation,
        long sourceRevision,
        long materialRevision,
        long lightRevision
) {
    public McSectionRevision {
        if (worldEpoch <= 0L) {
            throw new IllegalArgumentException("world epoch must be positive");
        }
        sectionKey = Objects.requireNonNull(sectionKey, "sectionKey");
        if (incarnation <= 0L) {
            throw new IllegalArgumentException("section incarnation must be positive");
        }
        if (sourceRevision <= 0L || materialRevision <= 0L || lightRevision <= 0L) {
            throw new IllegalArgumentException("live section revisions must be positive");
        }
    }
}
