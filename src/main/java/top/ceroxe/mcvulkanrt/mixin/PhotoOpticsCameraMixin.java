package top.ceroxe.mcvulkanrt.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import net.minecraft.client.Camera;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import top.ceroxe.mcvulkanrt.ViewZoom;
import top.ceroxe.mcvulkanrt.bridge.PhotoOpticsCamera;

@Mixin(Camera.class)
abstract class PhotoOpticsCameraMixin {
    // Camera.update uses this result for both culling and projection, but calculates the hand/HUD FOV separately.
    @ModifyReturnValue(method = "calculateFov(F)F", at = @At("RETURN"))
    private float mcvulkanrt$worldLensFov(float vanilla) {
        var camera = (Camera)(Object)this;
        return ViewZoom.fieldOfView(camera, PhotoOpticsCamera.capture(camera, vanilla));
    }

    @ModifyReturnValue(method = "calculateHudFov(F)F", at = @At("RETURN"))
    private float mcvulkanrt$zoomHand(float vanilla) {
        return ViewZoom.fieldOfView((Camera)(Object)this, vanilla);
    }
}
