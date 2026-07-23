package top.ceroxe.mcvulkanrt.minecraft.terrain;

import top.ceroxe.mcvulkanrt.minecraft.world.McWorldChangeSet;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
import top.ceroxe.mcvulkanrt.renderer.scene.TerrainResidencySnapshot;

import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;

/** Pure conversion from one authoritative ledger lease to Renderer Core's host-neutral contract. */
public final class McTerrainResidencyProjection {
    private McTerrainResidencyProjection() {
    }

    public static TerrainResidencySnapshot project(McWorldChangeSet changes) {
        McWorldChangeSet checked = Objects.requireNonNull(changes, "changes");
        Set<SectionKey> enteredSections = new LinkedHashSet<>();
        Set<SectionKey> retiredSections = new LinkedHashSet<>();
        for (McWorldChangeSet.SectionDelta delta : checked.sectionDeltas()) {
            if (delta.entered()) {
                enteredSections.add(delta.sectionKey());
            } else if (delta.retired()) {
                retiredSections.add(delta.sectionKey());
            }
        }
        return new TerrainResidencySnapshot(
                checked.lastEventSequence(),
                checked.residentChunks(),
                checked.residentSections(),
                checked.enteredChunks(),
                checked.retiredChunks(),
                enteredSections,
                retiredSections
        );
    }
}
