package top.ceroxe.mcvulkanrt.benchmark.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.platform.Window;
import org.lwjgl.glfw.*;
import org.spongepowered.asm.mixin.Mixin;
import top.ceroxe.mcvulkanrt.benchmark.ManualInputControl;

/** Wrap the complete methods so Fabric's unconditional test-input HEAD cancellations stay inside. */
@Mixin(InputConstants.class)
abstract class ManualInputMixin {
    @WrapMethod(method = "isKeyDown")
    private static boolean realKeyDown(Window window, int key, Operation<Boolean> original) {
        return ManualInputControl.active() ? GLFW.glfwGetKey(window.handle(), key) == GLFW.GLFW_PRESS
                : original.call(window, key);
    }

    @WrapMethod(method = "setupKeyboardCallbacks")
    private static void realKeyboardCallbacks(Window window, GLFWKeyCallbackI key, GLFWCharCallbackI character,
            GLFWPreeditCallbackI preedit, GLFWIMEStatusCallbackI ime, Operation<Void> original) {
        if (!ManualInputControl.active()) {
            original.call(window, key, character, preedit, ime);
            return;
        }
        GLFW.glfwSetKeyCallback(window.handle(), key);
        GLFW.glfwSetCharCallback(window.handle(), character);
        GLFW.glfwSetPreeditCallback(window.handle(), preedit);
        GLFW.glfwSetIMEStatusCallback(window.handle(), ime);
        ManualInputControl.keyboardAttached();
    }

    @WrapMethod(method = "setupMouseCallbacks")
    private static void realMouseCallbacks(Window window, GLFWCursorPosCallbackI move, GLFWMouseButtonCallbackI button,
            GLFWScrollCallbackI scroll, GLFWDropCallbackI drop, Operation<Void> original) {
        if (!ManualInputControl.active()) {
            original.call(window, move, button, scroll, drop);
            return;
        }
        GLFW.glfwSetCursorPosCallback(window.handle(), move);
        GLFW.glfwSetMouseButtonCallback(window.handle(), button);
        GLFW.glfwSetScrollCallback(window.handle(), scroll);
        GLFW.glfwSetDropCallback(window.handle(), drop);
        ManualInputControl.mouseAttached();
    }

    @WrapMethod(method = "grabOrReleaseMouse")
    private static void realCursorMode(Window window, int mode, double x, double y, Operation<Void> original) {
        if (!ManualInputControl.active()) {
            original.call(window, mode, x, y);
            return;
        }
        GLFW.glfwSetCursorPos(window.handle(), x, y);
        GLFW.glfwSetInputMode(window.handle(), GLFW.GLFW_CURSOR, mode);
    }
}
