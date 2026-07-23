package top.ceroxe.mcvulkanrt.minecraft.terrain;

import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;

import java.util.List;
import java.util.Objects;
import java.util.Set;

/** Typed result separating compile work from expected dirty-but-nonresident sections. */
public record McTerrainSourceAdmissionResult<S>(
        List<McSectionCompileRequest<S>> requests,
        Set<SectionKey> skippedNonResidentSections
) {
    public McTerrainSourceAdmissionResult {
        requests = List.copyOf(Objects.requireNonNull(requests, "requests"));
        skippedNonResidentSections = Set.copyOf(Objects.requireNonNull(
                skippedNonResidentSections,
                "skippedNonResidentSections"
        ));
    }
}
