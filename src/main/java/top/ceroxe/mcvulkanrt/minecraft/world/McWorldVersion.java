package top.ceroxe.mcvulkanrt.minecraft.world;

/** Immutable identity of the active Minecraft world and resource generation. */
public record McWorldVersion(long worldEpoch, long resourceEpoch) {
    public McWorldVersion {
        if (worldEpoch <= 0L) {
            throw new IllegalArgumentException("world epoch must be positive");
        }
        if (resourceEpoch <= 0L) {
            throw new IllegalArgumentException("resource epoch must be positive");
        }
    }
}
