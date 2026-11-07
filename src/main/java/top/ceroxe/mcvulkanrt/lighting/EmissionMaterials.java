package top.ceroxe.mcvulkanrt.lighting;

import java.util.IdentityHashMap;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.item.*;
import net.minecraft.world.item.component.BlockItemStateProperties;
import net.minecraft.world.level.block.state.BlockState;
import top.ceroxe.mcvulkanrt.mixin.*;

/** Source intensity is authored state/model data; color is a cached texture-derived approximation. */
public final class EmissionMaterials {
    public record Emission(int level, int rgb) {}
    public static final Emission NONE = new Emission(0, 0xffffff);
    private static final Map<BlockState, Emission> BLOCKS = new IdentityHashMap<>();
    private static final java.util.ArrayList<net.minecraft.client.renderer.block.dispatch.BlockStateModelPart> PARTS=new java.util.ArrayList<>();
    private static final net.minecraft.util.RandomSource RANDOM=net.minecraft.util.RandomSource.create(42);
    private static final ItemStackRenderState ITEM_MODEL = new ItemStackRenderState();
    private static Object atlas;
    private EmissionMaterials() {}
    public static boolean pollReload() {
        var texture = Minecraft.getInstance().getTextureManager().getTexture(TextureAtlas.LOCATION_BLOCKS).getTexture();
        if (texture == atlas) return false;
        atlas = texture; BLOCKS.clear(); EmissionColors.clear(); return true;
    }
    public static Emission block(BlockState state) { return BLOCKS.computeIfAbsent(state, EmissionMaterials::resolve); }
    private static Emission resolve(BlockState state) {
        if (state.isAir()) return NONE;
        int level = state.getLightEmission(), color = 0xffffff;
        var model=Minecraft.getInstance().getModelManager().getBlockStateModelSet().get(state);
        PARTS.clear(); RANDOM.setSeed(42); model.collectParts(RANDOM,PARTS);
        var parts = PARTS;
        int best = -1;
        net.minecraft.client.renderer.texture.TextureAtlasSprite selected=null;
        if (parts != null) for (var part : parts) for (int face = -1; face < 6; face++) {
            for (var quad : part.getQuads(face < 0 ? null : Direction.values()[face])) {
                var material = quad.materialInfo();
                level = Math.max(level, material.lightEmission());
                int candidate = material.lightEmission();
                if (candidate > best) { best = candidate; selected=material.sprite(); }
            }
        }
        if(level>0 && selected!=null) color=EmissionColors.sprite(selected);
        if(level>0 && selected==null) color=EmissionColors.sprite(model.particleMaterial().sprite());
        if (!state.getFluidState().isEmpty() && level > 0) {
            var fluid = state.getFluidState();
            var fluidModel = Minecraft.getInstance().getModelManager().getFluidStateModelSet().get(fluid);
            color = EmissionColors.sprite(fluidModel.stillMaterial().sprite());
        }
        if(level>0 && Boolean.getBoolean("mcvulkanrt.coloredLightTest"))
            top.ceroxe.mcvulkanrt.MCVulkanRTClient.LOG.info("EMISSION_MODEL: state={}, parts={}, sprite={}, rgb={}",state,parts.size(),selected==null?"particle":selected.contents().name(),Integer.toHexString(color));
        return level == 0 ? NONE : new Emission(level, color);
    }
    public static Emission item(ItemStack stack, net.minecraft.world.entity.Entity owner) {
        if (stack.isEmpty()) return NONE;
        // A placeable source keeps its authored world emission in every state.
        // Item-quad self illumination controls how the item looks; it must not
        // turn, for example, a level-14 placed emitter into a level-15 hand light.
        if (stack.getItem() instanceof BlockItem block) return block(stack.getOrDefault(DataComponents.BLOCK_STATE,
                BlockItemStateProperties.EMPTY).apply(block.getBlock().defaultBlockState()));
        if (stack.getItem() instanceof BucketItem bucket) return block(bucket.getContent().defaultFluidState().createLegacyBlock());
        var client = Minecraft.getInstance();
        client.getItemModelResolver().updateForNonLiving(ITEM_MODEL, stack, ItemDisplayContext.GROUND, owner);
        var access = (ItemEmissionAccess)ITEM_MODEL;
        int level = 0, color = 0xffffff;
        for (int i=0; i<access.mcvulkanrt$layerCount(); i++) for (var quad : access.mcvulkanrt$layers()[i].prepareQuadList()) {
            if (quad.materialInfo().lightEmission() > level) {
                level = quad.materialInfo().lightEmission(); color = EmissionColors.sprite(quad.materialInfo().sprite());
            }
        }
        return level == 0 ? NONE : new Emission(level, color);
    }
}
