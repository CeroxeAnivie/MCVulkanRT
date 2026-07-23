package top.ceroxe.mcvulkanrt.minecraft.terrain;

import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;

import java.util.Map;
import java.util.Objects;

/** One recovery batch to apply through LevelExtractor before its next extraction. */
public record McTerrainResyncBatch(
        boolean fullResync,
        int fullResyncCauseMask,
        Map<SectionKey, Integer> sectionCauseMasks
) {
    public McTerrainResyncBatch {
        sectionCauseMasks = Map.copyOf(Objects.requireNonNull(
                sectionCauseMasks,
                "sectionCauseMasks"
        ));
        if (fullResync && !sectionCauseMasks.isEmpty()) {
            throw new IllegalArgumentException("full resync must not retain redundant section requests");
        }
        if (fullResync != (fullResyncCauseMask > 0)) {
            throw new IllegalArgumentException("full resync and its cause mask must be present together");
        }
        for (Map.Entry<SectionKey, Integer> entry : sectionCauseMasks.entrySet()) {
            Objects.requireNonNull(entry.getKey(), "resync section");
            if (entry.getValue() <= 0) {
                throw new IllegalArgumentException("resync cause mask must be positive");
            }
        }
    }

    public boolean isEmpty() {
        return !fullResync && sectionCauseMasks.isEmpty();
    }
}
