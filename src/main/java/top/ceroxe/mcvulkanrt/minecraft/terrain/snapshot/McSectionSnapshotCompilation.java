package top.ceroxe.mcvulkanrt.minecraft.terrain.snapshot;

import top.ceroxe.mcvulkanrt.renderer.scene.SectionVoxelSnapshot;

import java.util.Objects;

/** Immutable worker payload; no Minecraft object crosses into completion/publication ownership. */
public record McSectionSnapshotCompilation(
        SectionVoxelSnapshot snapshot,
        McSectionSnapshotDiagnostics diagnostics
) {
    public McSectionSnapshotCompilation {
        snapshot = Objects.requireNonNull(snapshot, "snapshot");
        diagnostics = Objects.requireNonNull(diagnostics, "diagnostics");
    }
}
