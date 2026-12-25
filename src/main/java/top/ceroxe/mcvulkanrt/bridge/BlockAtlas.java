package top.ceroxe.mcvulkanrt.bridge;

import net.fabricmc.fabric.api.client.renderer.v1.sprite.FabricTextureAtlas;
import net.fabricmc.fabric.api.client.renderer.v1.sprite.SpriteFinder;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.data.AtlasIds;
import net.minecraft.resources.Identifier;

/** The managed block atlas and its CPU lookup, published from the atlas upload. */
public final class BlockAtlas {
    /** Texture location used by geometry, distinct from the atlas registry ID. */
    public static final Identifier TEXTURE_LOCATION = Identifier.withDefaultNamespace("textures/atlas/blocks.png");
    private static volatile SpriteFinder spriteFinder;

    private BlockAtlas() {}

    public static TextureAtlas get(Minecraft client) {
        // TextureManager.getTexture would load an ordinary texture on a cache miss.
        return client.getAtlasManager().getAtlasOrThrow(AtlasIds.BLOCKS);
    }

    public static void beginUpload() {
        spriteFinder = null;
        ReceiverAtlas.close();
        DrySurfaceAtlas.close();
        LabPbrAtlas.close();
        WorldBounceField.close();
    }

    public static void finishUpload(TextureAtlas atlas) {
        spriteFinder = ((FabricTextureAtlas)atlas).spriteFinder();
        DrySurfaceAtlas.prepare(atlas);
        LabPbrAtlas.prepare(atlas);
    }

    public static SpriteFinder spriteFinder() {
        return spriteFinder;
    }

    public static boolean hasMappedMaterials() {
        return LabPbrAtlas.present() || LabPbrAtlas.modelsPresent();
    }
}
