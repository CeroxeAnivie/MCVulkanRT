package top.ceroxe.mcvulkanrt.integration.actor;

import net.minecraft.client.renderer.texture.TextureAtlasSprite;

/**
 * Narrow Minecraft-facing access to the generation-scoped sprite freezer shared by actors and
 * transient primitives.
 *
 * <p>Particles must retain the same immutable sprite identity as model submissions. An atlas
 * location hash is not reversible, is collision-prone, and cannot identify the source pixels
 * after a resource reload.</p>
 */
public final class MinecraftActorSpriteCapture {
    private MinecraftActorSpriteCapture() {
    }

    public static int freeze(TextureAtlasSprite sprite) {
        return MinecraftActorMaterialCapture.spriteId(sprite);
    }

    /** Returns the immutable definition only while its exact resource generation remains active. */
    public static RtActorSpriteDefinition definition(int spriteId) {
        return MinecraftActorMaterialCapture.spriteDefinition(spriteId);
    }
}
