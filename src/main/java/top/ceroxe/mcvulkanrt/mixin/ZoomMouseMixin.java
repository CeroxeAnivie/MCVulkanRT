package top.ceroxe.mcvulkanrt.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import net.minecraft.client.MouseHandler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.ViewZoom;

@Mixin(MouseHandler.class)
abstract class ZoomMouseMixin {
    // After window and screen routing, before fractional wheel input can leak into a later hotbar change.
    @Inject(method = "onScroll(JDD)V", cancellable = true, at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/ScrollWheelHandler;onMouseScroll(DD)Lorg/joml/Vector2i;"))
    private void mcvulkanrt$zoomWheel(long window, double horizontal, double vertical, CallbackInfo ci) {
        if (ViewZoom.scroll(vertical)) ci.cancel();
    }

    // Apply the factor before vanilla's cubic response, without changing the options or smooth camera.
    @ModifyExpressionValue(method = "turnPlayer(D)V", at = @At(value = "INVOKE",
            target = "Ljava/lang/Double;doubleValue()D", ordinal = 0))
    private double mcvulkanrt$zoomSensitivity(double base) {
        return ViewZoom.sensitivity(base);
    }
}
