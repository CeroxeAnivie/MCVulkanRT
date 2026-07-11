package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.Camera;
import net.minecraft.client.particle.ParticleEngine;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.state.level.ParticlesRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.bridge.VanillaParticleRenderStateAdapter;

@Mixin(value = ParticleEngine.class, remap = false)
public abstract class ParticleEngineMixin {
    @Inject(
            method = "extract(Lnet/minecraft/client/renderer/state/level/ParticlesRenderState;Lnet/minecraft/client/renderer/culling/Frustum;Lnet/minecraft/client/Camera;F)V",
            at = @At("HEAD"),
            remap = false
    )
    private void mcvulkanrt$beginParticleCapture(
            ParticlesRenderState renderState,
            Frustum frustum,
            Camera camera,
            float partialTicks,
            CallbackInfo callbackInfo
    ) {
        VanillaParticleRenderStateAdapter.begin(camera);
    }

    @Inject(
            method = "extract(Lnet/minecraft/client/renderer/state/level/ParticlesRenderState;Lnet/minecraft/client/renderer/culling/Frustum;Lnet/minecraft/client/Camera;F)V",
            at = @At("RETURN"),
            remap = false
    )
    private void mcvulkanrt$endParticleCapture(
            ParticlesRenderState renderState,
            Frustum frustum,
            Camera camera,
            float partialTicks,
            CallbackInfo callbackInfo
    ) {
        VanillaParticleRenderStateAdapter.end();
    }
}
