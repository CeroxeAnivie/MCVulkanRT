package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.particle.SingleQuadParticle;
import net.minecraft.client.renderer.state.level.QuadParticleRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.bridge.RenderObservationHooks;
import top.ceroxe.mcvulkanrt.bridge.VanillaParticleRenderStateAdapter;
import top.ceroxe.mcvulkanrt.renderer.DynamicRenderScene;

@Mixin(value = QuadParticleRenderState.class, remap = false)
public abstract class QuadParticleRenderStateMixin {
    @Inject(
            method = "add(Lnet/minecraft/client/particle/SingleQuadParticle$Layer;FFFFFFFFFFFFII)V",
            at = @At("TAIL"),
            remap = false
    )
    private void mcvulkanrt$captureParticle(
            SingleQuadParticle.Layer layer,
            float x,
            float y,
            float z,
            float xRot,
            float yRot,
            float zRot,
            float wRot,
            float scale,
            float u0,
            float u1,
            float v0,
            float v1,
            int color,
            int lightCoords,
            CallbackInfo callbackInfo
    ) {
        DynamicRenderScene.BillboardParticle particle = VanillaParticleRenderStateAdapter.particle(
                layer,
                x,
                y,
                z,
                xRot,
                yRot,
                zRot,
                wRot,
                scale,
                u0,
                u1,
                v0,
                v1,
                color,
                lightCoords
        );
        if (particle != null) {
            RenderObservationHooks.dynamicParticle(particle);
        }
    }
}
