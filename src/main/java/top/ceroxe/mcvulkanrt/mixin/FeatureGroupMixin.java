package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.renderer.StagedVertexBuffer;
import net.minecraft.client.renderer.rendertype.RenderType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import top.ceroxe.mcvulkanrt.bridge.FeatureDraw;

@Mixin(targets = "net.minecraft.client.renderer.feature.RenderTypeFeatureRenderer$Group")
abstract class FeatureGroupMixin {
    @Inject(method = "getOrAddDraw", at = @At("RETURN"))
    private void associate(RenderType type, CallbackInfoReturnable<StagedVertexBuffer.Draw> cir) {
        ((FeatureDraw)cir.getReturnValue()).mcvulkanrt$renderType(type);
    }
}
