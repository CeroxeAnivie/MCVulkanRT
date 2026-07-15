package top.ceroxe.mcvulkanrt.renderer.scene;

import java.util.Objects;
import java.util.Set;

/**
 * Immutable scheduling derivative of terrain residency and source readiness.
 *
 * <p>This contract never owns lifetime. Required sections come from the current
 * residency/first-front authority. Readiness is deliberately represented by
 * counts rather than two more key sets: SceneDatabase already owns exact source
 * membership, and duplicating it here made every small residency delta allocate
 * three full-scene immutable sets on the render thread.</p>
 */
public record TerrainBuildFront(
        long generation,
        Set<SectionKey> requiredSections,
        int sourceReadySectionCount,
        int pendingSectionCount
) {
    public TerrainBuildFront {
        if (generation < 0L) {
            throw new IllegalArgumentException("terrain build generation must not be negative");
        }
        requiredSections = immutable(requiredSections, "requiredSections");
        if (sourceReadySectionCount < 0 || pendingSectionCount < 0
                || sourceReadySectionCount + pendingSectionCount != requiredSections.size()) {
            throw new IllegalArgumentException("ready and pending counts must partition the required front");
        }
    }

    public static TerrainBuildFront empty() {
        return new TerrainBuildFront(0L, Set.of(), 0, 0);
    }

    public static TerrainBuildFront derive(
            long generation,
            Set<SectionKey> requiredSections,
            Set<SectionKey> availableSourceSections
    ) {
        Objects.requireNonNull(requiredSections, "requiredSections");
        Objects.requireNonNull(availableSourceSections, "availableSourceSections");
        Set<SectionKey> frozenRequiredSections = Set.copyOf(requiredSections);
        int readyCount = 0;
        for (SectionKey key : frozenRequiredSections) {
            if (availableSourceSections.contains(Objects.requireNonNull(key, "requiredSections element"))) {
                readyCount++;
            }
        }
        return new TerrainBuildFront(
                generation,
                frozenRequiredSections,
                readyCount,
                frozenRequiredSections.size() - readyCount
        );
    }

    public boolean sameContent(TerrainBuildFront other) {
        Objects.requireNonNull(other, "other");
        return requiredSections.equals(other.requiredSections)
                && sourceReadySectionCount == other.sourceReadySectionCount
                && pendingSectionCount == other.pendingSectionCount;
    }

    private static Set<SectionKey> immutable(Set<SectionKey> sections, String name) {
        return Set.copyOf(Objects.requireNonNull(sections, name));
    }
}
