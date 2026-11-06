package top.ceroxe.mcvulkanrt.benchmark.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.mojang.blaze3d.platform.Window;
import org.lwjgl.glfw.GLFW;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import top.ceroxe.mcvulkanrt.benchmark.ManualInputControl;

@Mixin(Window.class)
abstract class ManualWindowFocusMixin {
    @Shadow public abstract long handle();

    @WrapMethod(method = "isFocused")
    private boolean realWindowFocus(Operation<Boolean> original) {
        return ManualInputControl.active() ? GLFW.glfwGetWindowAttrib(handle(), GLFW.GLFW_FOCUSED) == GLFW.GLFW_TRUE
                : original.call();
    }
}
