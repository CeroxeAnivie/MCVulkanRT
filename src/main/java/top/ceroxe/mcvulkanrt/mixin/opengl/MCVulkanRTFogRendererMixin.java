package top.ceroxe.mcvulkanrt.mixin.opengl;

import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.fog.FogData;
import net.minecraft.client.renderer.fog.FogRenderer;
import net.minecraft.world.level.material.FogType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import top.ceroxe.mcvulkanrt.bridge.SemanticCaptureCoordinator;

/** Captures the complete FogData result after FogRenderer has selected its environment. */
@Mixin(value = FogRenderer.class, remap = false)
public abstract class MCVulkanRTFogRendererMixin {
    @Inject(method = "setupFog", at = @At("RETURN"), remap = false)
    private void mcvulkanrt$fog(Camera camera, int renderDistanceInChunks, DeltaTracker deltaTracker,
            float darkenWorldAmount, ClientLevel level, CallbackInfoReturnable<FogData> callback) {
        FogData fog = callback.getReturnValue();
        FogType type = camera.getFluidInCamera();
        String fogType = type == FogType.NONE ? "ATMOSPHERIC" : type.name();
        SemanticCaptureCoordinator.get().recordEnvironment(fogType, fog.color.x(), fog.color.y(), fog.color.z(), fog.color.w(),
                fog.environmentalStart, fog.environmentalEnd, fog.renderDistanceStart, fog.renderDistanceEnd,
                fog.skyEnd, fog.cloudEnd);
    }
}
