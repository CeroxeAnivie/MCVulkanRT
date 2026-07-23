package top.ceroxe.mcvulkanrt.minecraft.terrain;

import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** Immutable source generation captured by one LevelExtractor extraction. */
public record McTerrainSourceBatch<S>(long capturedNanos, List<McTerrainSourceFact<S>> sections) {
    public McTerrainSourceBatch {
        if (capturedNanos < 0L) {
            throw new IllegalArgumentException("source capture timestamp must not be negative");
        }
        sections = List.copyOf(Objects.requireNonNull(sections, "sections"));
        Set<SectionKey> distinct = new LinkedHashSet<>();
        for (McTerrainSourceFact<S> section : sections) {
            McTerrainSourceFact<S> checked = Objects.requireNonNull(section, "source section");
            if (!distinct.add(checked.sectionKey())) {
                throw new IllegalArgumentException(
                        "source batch contains duplicate section: " + checked.sectionKey()
                );
            }
        }
    }
}
