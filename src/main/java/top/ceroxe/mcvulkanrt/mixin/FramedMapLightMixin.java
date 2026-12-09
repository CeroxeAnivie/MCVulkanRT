package top.ceroxe.mcvulkanrt.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.client.renderer.entity.ItemFrameRenderer;
import net.minecraft.client.renderer.entity.state.ItemFrameRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import top.ceroxe.mcvulkanrt.bridge.WorldBounceField;

@Mixin(ItemFrameRenderer.class)
abstract class FramedMapLightMixin {
    @ModifyExpressionValue(method="submit(Lnet/minecraft/client/renderer/entity/state/ItemFrameRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;Lnet/minecraft/client/renderer/state/level/CameraRenderState;)V",at=@At(value="INVOKE",target="Lnet/minecraft/client/renderer/entity/ItemFrameRenderer;getLightCoords(ZII)I",ordinal=0))
    private int lightMapPaper(int packed,@Local(argsOnly=true) ItemFrameRenderState state){return WorldBounceField.mapLight(state,packed);}
}
