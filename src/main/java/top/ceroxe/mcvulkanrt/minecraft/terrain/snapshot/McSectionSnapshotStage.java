package top.ceroxe.mcvulkanrt.minecraft.terrain.snapshot;

/** Stable extraction stages used by typed failures and diagnostics. */
public enum McSectionSnapshotStage {
    RESOURCE_RESOLUTION,
    LIGHT_CAPTURE,
    CENTER_SOURCE_READ,
    CENTER_MATERIAL,
    CENTER_LIGHT,
    CENTER_FLUID,
    BOUNDARY_SOURCE_READ,
    BOUNDARY_MATERIAL,
    BOUNDARY_LIGHT,
    BOUNDARY_FLUID,
    ASSEMBLY
}
