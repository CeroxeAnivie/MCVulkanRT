package top.ceroxe.mcvulkanrt.manualprofile.mixin;

import com.mojang.blaze3d.platform.MonitorManager;
import com.mojang.blaze3d.platform.TextInputManager;
import com.mojang.blaze3d.platform.Window;
import com.mojang.blaze3d.systems.RenderSystem;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.manualprofile.ManualPumpTiming;
import static top.ceroxe.mcvulkanrt.manualprofile.ManualPumpTiming.Family.WINDOW;

@Mixin(RenderSystem.class)
abstract class ManualGlfwPollMixin {
    @WrapOperation(method="pollEvents", at=@At(value="INVOKE", target="Lorg/lwjgl/glfw/GLFW;glfwPollEvents()V"))
    private static void poll(Operation<Void> original) {
        var gap = ManualPumpTiming.gap();
        if (gap == null) {
            original.call();
            return;
        }
        ManualPumpTiming.beginPoll(gap);
        try {
            original.call();
        } finally {
            ManualPumpTiming.endPoll(gap);
        }
    }
}

@Mixin(TextInputManager.class)
abstract class ManualImeMixin {
    @WrapOperation(method="setIMEInputMode", at=@At(value="INVOKE", target="Lorg/lwjgl/glfw/GLFW;glfwSetInputMode(JII)V"))
    private void writeMode(long window, int mode, int value, Operation<Void> original) {
        var gap = ManualPumpTiming.gap();
        if (gap == null) {
            original.call(window, mode, value);
            return;
        }
        long start = System.nanoTime();
        try {
            original.call(window, mode, value);
        } finally {
            if (ManualPumpTiming.gap() == gap) {
                ++gap.imeWrites;
                gap.imeWriteNs += System.nanoTime() - start;
            }
        }
    }
}

@Mixin(Window.class)
abstract class ManualWindowCallbackMixin {
    @Inject(method={"onMove", "onResize", "onFramebufferResize", "onFocus", "onEnter", "onIconify", "defaultErrorCallback"}, at=@At("HEAD"))
    private void enter(CallbackInfo ci) { ManualPumpTiming.enterCallback(WINDOW, ci.getId()); }

    @Inject(method={"onMove", "onResize", "onFramebufferResize", "onFocus", "onEnter", "onIconify", "defaultErrorCallback"}, at=@At("RETURN"))
    private void leave(CallbackInfo ci) { ManualPumpTiming.leaveCallback(); }

    @Inject(method="lambda$setWindowCloseCallback$0", at=@At("HEAD"))
    private static void closeEntered(CallbackInfo ci) { ManualPumpTiming.enterCallback(WINDOW, "windowClose"); }

    @Inject(method="lambda$setWindowCloseCallback$0", at=@At("RETURN"))
    private static void closeReturned(CallbackInfo ci) { ManualPumpTiming.leaveCallback(); }
}

@Mixin(MonitorManager.class)
abstract class ManualMonitorCallbackMixin {
    @Inject(method="onMonitorChange", at=@At("HEAD"))
    private void enter(CallbackInfo ci) { ManualPumpTiming.enterCallback(WINDOW, "monitorChange"); }

    @Inject(method="onMonitorChange", at=@At("RETURN"))
    private void leave(CallbackInfo ci) { ManualPumpTiming.leaveCallback(); }
}
