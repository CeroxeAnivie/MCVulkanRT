package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.fog.FogData;
import net.minecraft.client.renderer.fog.environment.WaterFogEnvironment;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.RenderStatus;
import top.ceroxe.mcvulkanrt.bridge.WaterMediumGeometry;
import top.ceroxe.mcvulkanrt.bridge.MinecraftLighting;
import net.minecraft.core.BlockPos;
import org.spongepowered.asm.mixin.Unique;

@Mixin(WaterFogEnvironment.class)
abstract class WaterFogMixin {
    @Unique private final BlockPos.MutableBlockPos mcvulkanrt$waterCell=new BlockPos.MutableBlockPos();

    @Inject(method = "setupFog", at = @At("RETURN"))
    private void softenWaterFog(FogData fog, Camera camera, ClientLevel level, float distance,
                                DeltaTracker delta, CallbackInfo ci) {
        if (!WaterMediumGeometry.ENABLED || RenderStatus.current().mode() != RenderStatus.Mode.ACTIVE) return;

        // Eye adaptation can lift the biome's dominant blue channel to full brightness.
        // Tone just that excess towards a muted blue-green, keeping neutral and green water intact.
        var color = fog.color;
        float excessBlue = color.z - Math.max(color.x, color.y);
        if (excessBlue > 0f) color.add(.08f * excessBlue, .22f * excessBlue, -.65f * excessBlue, 0f);
        float illumination=MinecraftLighting.waterIllumination(level,camera.position(),mcvulkanrt$waterCell);
        color.mul(illumination,illumination,illumination,1f);

        // A negative start tints even surfaces touching the camera. Keep the biome's far limit.
        if (fog.environmentalEnd > 0f) fog.environmentalStart = Math.max(0f, fog.environmentalStart);
    }
}
