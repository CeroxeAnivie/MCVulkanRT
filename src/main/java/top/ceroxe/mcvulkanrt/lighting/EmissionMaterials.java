package top.ceroxe.mcvulkanrt.lighting;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.BucketItem;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.BlockItemStateProperties;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.Blocks;
import top.ceroxe.mcvulkanrt.bridge.BlockAtlas;
import top.ceroxe.mcvulkanrt.mixin.ItemEmissionAccess;
import top.ceroxe.mcvulkanrt.RenderSettings;

/** Source intensity is authored state/model data; color is a cached texture-derived approximation. */
public final class EmissionMaterials {
    public record Emission(int level, int rgb) {}

    public static final Emission NONE = new Emission(0, 0xffffff);
    private static final long MODEL_VARIANT_SEED = 42;
    private static final Direction[] CULLED_FACES = Direction.values();
    private static final Map<BlockState, Emission> BLOCK_EMISSIONS = new IdentityHashMap<>();
    private static final ArrayList<BlockStateModelPart> MODEL_PARTS = new ArrayList<>();
    private static final RandomSource MODEL_RANDOM = RandomSource.create(MODEL_VARIANT_SEED);
    private static final ItemStackRenderState ITEM_MODEL = new ItemStackRenderState();
    private static Object atlas;
    private static boolean decorativeLights;
    private static final int DECORATIVE_GLOW_LEVEL=5;

    private EmissionMaterials() {}

    public static boolean pollReload() {
        var atlasTexture=BlockAtlas.get(Minecraft.getInstance());
        // Resource reload publishes the atlas before its GPU upload completes. Leave the
        // previous cache identity untouched until this atlas has a real texture.
        final Object texture;
        try { texture=atlasTexture.getTexture(); }
        catch(IllegalStateException notUploaded){ return false; }
        boolean decorative=RenderSettings.CINEMATIC_ATMOSPHERE.enabled();
        if (texture == atlas && decorative == decorativeLights) return false;
        atlas = texture;
        decorativeLights=decorative;
        BLOCK_EMISSIONS.clear();
        EmissionColors.clear();
        return true;
    }

    public static Emission block(BlockState state) {
        return BLOCK_EMISSIONS.computeIfAbsent(state, EmissionMaterials::resolveBlock);
    }

    private static Emission resolveBlock(BlockState state) {
        if (state.isAir()) return NONE;
        var models = Minecraft.getInstance().getModelManager();
        var model = models.getBlockStateModelSet().get(state);
        MODEL_PARTS.clear();
        MODEL_RANDOM.setSeed(MODEL_VARIANT_SEED);
        model.collectParts(MODEL_RANDOM, MODEL_PARTS);

        int level = state.getLightEmission();
        int brightestMaterial = -1;
        TextureAtlasSprite emissionSprite = null;
        for (var part : MODEL_PARTS) {
            // Unculled quads come first; ties keep the first material in model order.
            for (int face = -1; face < CULLED_FACES.length; face++) {
                for (var quad : part.getQuads(face < 0 ? null : CULLED_FACES[face])) {
                    var material = quad.materialInfo();
                    int materialLevel = material.lightEmission();
                    level = Math.max(level, materialLevel);
                    if (materialLevel > brightestMaterial) {
                        brightestMaterial = materialLevel;
                        emissionSprite = material.sprite();
                    }
                }
            }
        }
        if (level == 0 && decorativeLights && decorative(state))
            return new Emission(DECORATIVE_GLOW_LEVEL, EmissionColors.sprite(model.particleMaterial().sprite()));
        if (level == 0) return NONE;
        int color = EmissionColors.sprite(emissionSprite != null ? emissionSprite : model.particleMaterial().sprite());
        if(decorativeLights && state.is(Blocks.GLOW_LICHEN)){
            // The neutral fibre in the colour atlas is its body, not the spectrum of its luminous coating.
            int r=color>>16&255,g=color>>8&255,b=color&255;
            color=(r*82/255<<16)|(g<<8)|Math.min(255,b+g/6);
        }
        var fluid = state.getFluidState();
        if (!fluid.isEmpty()) {
            var fluidModel = models.getFluidStateModelSet().get(fluid);
            color = EmissionColors.sprite(fluidModel.stillMaterial().sprite());
        }
        return new Emission(level, color);
    }

    private static boolean decorative(BlockState state) {
        var block=state.getBlock();
        return block==Blocks.LAPIS_BLOCK || block==Blocks.EMERALD_BLOCK || block==Blocks.REDSTONE_BLOCK || block==Blocks.AMETHYST_BLOCK;
    }

    public static Emission item(ItemStack stack, Entity owner) {
        if (stack.isEmpty()) return NONE;
        var base = baseItemEmission(stack);
        Minecraft.getInstance().getItemModelResolver().updateForNonLiving(ITEM_MODEL, stack, ItemDisplayContext.GROUND, owner);
        return itemModel(ITEM_MODEL,base);
    }
    public static Emission itemModel(ItemStackRenderState model) { return itemModel(model,NONE); }
    private static Emission itemModel(ItemStackRenderState model,Emission base) {
        var access = (ItemEmissionAccess) model;
        int level = base.level(), color = base.rgb();
        for (int i = 0; i < access.mcvulkanrt$layerCount(); i++) {
            for (var quad : access.mcvulkanrt$layers()[i].prepareQuadList()) {
                var material = quad.materialInfo();
                if (material.lightEmission() > level) {
                    level = material.lightEmission();
                    color = EmissionColors.sprite(material.sprite());
                }
            }
        }
        return level == 0 ? NONE : new Emission(level, color);
    }

    private static Emission baseItemEmission(ItemStack stack) {
        return switch (stack.getItem()) {
            case BlockItem item -> {
                var properties = stack.getOrDefault(DataComponents.BLOCK_STATE, BlockItemStateProperties.EMPTY);
                yield block(properties.apply(item.getBlock().defaultBlockState()));
            }
            case BucketItem bucket -> block(bucket.getContent().defaultFluidState().createLegacyBlock());
            default -> NONE;
        };
    }
}
