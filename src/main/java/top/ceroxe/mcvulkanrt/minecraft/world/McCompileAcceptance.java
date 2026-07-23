package top.ceroxe.mcvulkanrt.minecraft.world;

/** Typed completion outcomes used by diagnostics and recovery policy. */
public enum McCompileAcceptance {
    ACCEPTED,
    WRONG_WORLD,
    RETIRED_SECTION,
    REPLACED_SECTION,
    STALE_SOURCE,
    STALE_MATERIAL,
    STALE_LIGHTING,
    SUPERSEDED_REQUEST,
    DUPLICATE_COMPLETION
}
