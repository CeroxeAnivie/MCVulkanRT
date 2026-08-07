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
        int transparencyFlags,
        String logicalTextureKey
) {
    public RtActorSpriteDefinition {
        if (resourceGeneration <= 0L || spriteId < 0 || width <= 0 || height <= 0
                || mipLevelCount <= 0 || transparencyFlags < 0 || transparencyFlags > 3) {
            throw new IllegalArgumentException("invalid actor sprite definition");
        }
        atlasLocation = Objects.requireNonNull(atlasLocation, "atlasLocation");
        contentsLocation = Objects.requireNonNull(contentsLocation, "contentsLocation");
        logicalTextureKey = Objects.requireNonNull(logicalTextureKey, "logicalTextureKey");
        int separator = atlasLocation.length();
        if (logicalTextureKey.length() != separator + 1 + contentsLocation.length()
                || !logicalTextureKey.startsWith(atlasLocation)
                || logicalTextureKey.charAt(separator) != '\0'
                || !logicalTextureKey.regionMatches(
                        separator + 1, contentsLocation, 0, contentsLocation.length())) {
            throw new IllegalArgumentException("sprite logical texture key diverges from identity");
        }
    }

    public RtActorSpriteDefinition(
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
        this(resourceGeneration, spriteId, atlasLocation, contentsLocation, width, height,
                mipLevelCount, animated, transparencyFlags,
                atlasLocation + '\0' + contentsLocation);
    }

    long primitiveAndStringBytes() {
        return Long.BYTES + 5L * Integer.BYTES + Byte.BYTES
                + (long) (atlasLocation.length() + contentsLocation.length()
                + logicalTextureKey.length()) * Character.BYTES;
    }
}
