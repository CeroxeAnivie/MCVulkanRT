package top.ceroxe.mcvulkanrt.mixin;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.systems.RenderPass;
import net.minecraft.client.renderer.rendertype.OutputTarget;
import net.minecraft.client.renderer.rendertype.PreparedRenderType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;
import top.ceroxe.mcvulkanrt.bridge.ModelDiffuseReceiver;

@Mixin(PreparedRenderType.class)
abstract class ModelDiffuseReceiverMixin {
    @Shadow public abstract OutputTarget outputTarget();
    @Shadow public abstract java.util.List<PreparedRenderType.Texture> textures();
    @Redirect(method="drawFromBuffer(Lcom/mojang/blaze3d/buffers/GpuBuffer;Lcom/mojang/blaze3d/buffers/GpuBuffer;Lcom/mojang/blaze3d/IndexType;III)V",
            at=@At(value="INVOKE",target="Lcom/mojang/blaze3d/systems/RenderPass;setPipeline(Lcom/mojang/blaze3d/pipeline/RenderPipeline;)V"))
    private void bindWorldModel(RenderPass pass,RenderPipeline original){ModelDiffuseReceiver.bind(pass,original,outputTarget(),textures());}
}
