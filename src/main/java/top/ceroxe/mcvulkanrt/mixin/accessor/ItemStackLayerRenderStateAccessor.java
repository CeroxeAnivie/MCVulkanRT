package top.ceroxe.mcvulkanrt.mixin.accessor;

import com.mojang.blaze3d.vertex.PoseStack;
import it.unimi.dsi.fastutil.ints.IntList;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.client.renderer.special.SpecialModelRenderer;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

import java.util.List;

@Mixin(value = ItemStackRenderState.LayerRenderState.class, remap = false)
public interface ItemStackLayerRenderStateAccessor {
    @Accessor("quads")
    List<BakedQuad> mcvulkanrt$quads();

    @Accessor("usesBlockLight")
    boolean mcvulkanrt$usesBlockLight();

    @Accessor("foilType")
    ItemStackRenderState.FoilType mcvulkanrt$foilType();

    @Accessor("tintLayers")
    IntList mcvulkanrt$tintLayers();

    @Accessor("specialRenderer")
    SpecialModelRenderer<Object> mcvulkanrt$specialRenderer();

    @Invoker("applyTransform")
    void mcvulkanrt$applyTransform(PoseStack.Pose pose);
}
