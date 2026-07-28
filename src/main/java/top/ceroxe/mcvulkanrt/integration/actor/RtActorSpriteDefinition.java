package top.ceroxe.mcvulkanrt.integration.actor;

import java.util.Objects;

/** Immutable source identity for a sprite which will later compile to a standalone RT texture. */
public record RtActorSpriteDefinition(
        long resourceGeneration,
        int spriteId,
        String atlasLocation,
        String contentsLocation,
        int width,
        int height,
        int mipLevelCount,
        boolean animated,
        int transparencyFlags
) {
    public RtActorSpriteDefinition {
        if (resourceGeneration <= 0L || spriteId < 0 || width <= 0 || height <= 0
                || mipLevelCount <= 0 || transparencyFlags < 0 || transparencyFlags > 3) {
            throw new IllegalArgumentException("invalid actor sprite definition");
        }
        atlasLocation = Objects.requireNonNull(atlasLocation, "atlasLocation");
        contentsLocation = Objects.requireNonNull(contentsLocation, "contentsLocation");
    }

    long primitiveAndStringBytes() {
        return Long.BYTES + 5L * Integer.BYTES + Byte.BYTES
                + (long) (atlasLocation.length() + contentsLocation.length()) * Character.BYTES;
    }
}
