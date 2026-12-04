package top.ceroxe.mcvulkanrt.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.particle.SingleQuadParticle;
import net.minecraft.client.renderer.StagedVertexBuffer;
import net.minecraft.client.renderer.feature.QuadParticleFeatureRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import top.ceroxe.mcvulkanrt.bridge.FeatureDraw;

@Mixin(QuadParticleFeatureRenderer.class)
abstract class QuadParticleAtlasMixin {
    @WrapOperation(method = "prepareGroup", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/client/renderer/StagedVertexBuffer;getVertexBuilder(Lnet/minecraft/client/renderer/StagedVertexBuffer$Draw;)Lcom/mojang/blaze3d/vertex/VertexConsumer;"))
    private VertexConsumer identifyParticleDraw(StagedVertexBuffer buffer, StagedVertexBuffer.Draw draw,
            Operation<VertexConsumer> original, @Local SingleQuadParticle.Layer layer) {
        ((FeatureDraw) draw).mcvulkanrt$particleLayer(layer);
        return original.call(buffer, draw);
    }
}
