package top.ceroxe.mcvulkanrt.mixin;

import java.util.List;
import java.util.Map;
import net.minecraft.client.particle.SingleQuadParticle;
import net.minecraft.client.renderer.StagedVertexBuffer;
import net.minecraft.client.renderer.feature.QuadParticleFeatureRenderer;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.integration.capture.RtPreparedGeometryCapture;

/** Associates particle draws after vanilla has grouped them by their exact atlas and blend lane. */
@Mixin(QuadParticleFeatureRenderer.class)
abstract class QuadParticleFeatureRendererMixin {
    @Shadow @Final private List<?> groups;

    @Inject(method = "finishPrepare", at = @At("HEAD"))
    private void mcvulkanrt$associateParticleDraws(CallbackInfo callback) {
        for (Object group : groups) {
            Map<SingleQuadParticle.Layer, StagedVertexBuffer.Draw> layers =
                    ((QuadParticlePreparedGroupAccessor) group).mcvulkanrt$layers();
            for (Map.Entry<SingleQuadParticle.Layer, StagedVertexBuffer.Draw> entry : layers.entrySet()) {
                RtPreparedGeometryCapture.associateParticle(entry.getValue(), entry.getKey());
            }
        }
    }
}
