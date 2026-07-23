package top.ceroxe.mcvulkanrt.minecraft.terrain;

/** Result of retaining a recovery request in fixed memory. */
public enum McTerrainResyncOffer {
    TRACKED,
    COALESCED,
    FULL_RESYNC_REQUIRED
}
