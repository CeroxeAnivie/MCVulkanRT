package top.ceroxe.mcvulkanrt.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.model.geom.ModelPart;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.integration.actor.MinecraftActorModelCapture;

/** Captures the exact final pose used by vanilla without another tree traversal or setupAnim. */
@Mixin(ModelPart.Cube.class)
abstract class ModelPartCubeMixin {
    @Inject(method = "compile", at = @At("HEAD"))
    private void mcvulkanrt$beforeCubeCompile(
            PoseStack.Pose pose,
            VertexConsumer builder,
            int lightCoords,
            int overlayCoords,
            int color,
            CallbackInfo callback
    ) {
        MinecraftActorModelCapture.captureCube((ModelPart.Cube) (Object) this, pose);
    }
}
