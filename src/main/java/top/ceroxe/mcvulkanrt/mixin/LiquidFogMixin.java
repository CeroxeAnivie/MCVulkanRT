package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.fog.FogData;
import net.minecraft.client.renderer.fog.environment.WaterFogEnvironment;
import net.minecraft.client.renderer.fog.environment.LavaFogEnvironment;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.bridge.LiquidMedia;

/** Only the selected liquid environment is replaced; blindness/darkness retain priority. */
@Mixin({WaterFogEnvironment.class,LavaFogEnvironment.class})
abstract class LiquidFogMixin {
    @Inject(method="setupFog",at=@At("RETURN"))
    private void absorption(FogData fog,Camera camera,ClientLevel level,float distance,DeltaTracker delta,CallbackInfo ci){
        LiquidMedia.replaceFog(fog,camera,level,distance);
    }
}
