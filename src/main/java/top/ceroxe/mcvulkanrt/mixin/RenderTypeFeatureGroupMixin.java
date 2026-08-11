package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.renderer.StagedVertexBuffer;
import net.minecraft.client.renderer.rendertype.RenderType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import top.ceroxe.mcvulkanrt.integration.capture.RtPreparedGeometryCapture;

/** Associates the exact material state with the final draw that receives vanilla vertices. */
@Mixin(targets = "net.minecraft.client.renderer.feature.RenderTypeFeatureRenderer$Group")
abstract class RenderTypeFeatureGroupMixin {
    @Inject(method = "getOrAddDraw", at = @At("RETURN"))
    private void mcvulkanrt$associatePreparedDraw(
            RenderType renderType,
            CallbackInfoReturnable<StagedVertexBuffer.Draw> callback
    ) {
        RtPreparedGeometryCapture.associate(callback.getReturnValue(), renderType);
    }
}
