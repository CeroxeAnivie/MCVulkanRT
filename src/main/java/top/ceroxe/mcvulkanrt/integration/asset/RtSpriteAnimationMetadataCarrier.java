package top.ceroxe.mcvulkanrt.integration.asset;

/**
 * Reload-thread bridge for Minecraft's private validated sprite animation object.
 *
 * <p>The value is deliberately typed as {@link Object}: the concrete nested class is private to
 * {@code SpriteContents}. Unlike an {@code @Accessor} declared with an {@code Object} return type,
 * this method exposes a field added by MCVulkanRT itself, so its bytecode descriptor is exact and
 * remains remappable. Consumers must immediately cast it to the corresponding Mixin accessor and
 * freeze its values; the object must never cross into a worker task.</p>
 */
public interface RtSpriteAnimationMetadataCarrier {
    Object mcvulkanrt$animationMetadata();
}
