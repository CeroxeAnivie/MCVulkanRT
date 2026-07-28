package top.ceroxe.mcvulkanrt.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.model.Model;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;
import top.ceroxe.mcvulkanrt.integration.actor.MinecraftActorModelCapture;

/** Mirrors vanilla's one prepared model render with an exception-safe G11 capture scope. */
@Mixin(ModelFeatureRenderer.class)
abstract class ModelFeatureRendererMixin {
    @Redirect(
            method = "prepareModel",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/model/Model;renderToBuffer(Lcom/mojang/blaze3d/vertex/PoseStack;Lcom/mojang/blaze3d/vertex/VertexConsumer;III)V"
            )
    )
    @SuppressWarnings({"rawtypes", "unchecked"})
    private void mcvulkanrt$withinPreparedModelRender(
            Model model,
            PoseStack poseStack,
            VertexConsumer buffer,
            int lightCoords,
            int overlayCoords,
            int color,
            ModelFeatureRenderer.Submit<?> submit
    ) {
        boolean opened = MinecraftActorModelCapture.beginModel(submit);
        try {
            model.renderToBuffer(poseStack, buffer, lightCoords, overlayCoords, color);
        } finally {
            if (opened) MinecraftActorModelCapture.endModel();
        }
    }
}
