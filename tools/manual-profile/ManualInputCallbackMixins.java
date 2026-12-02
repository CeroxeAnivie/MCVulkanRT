package top.ceroxe.mcvulkanrt.manualprofile.mixin;

import net.minecraft.client.KeyboardHandler;
import net.minecraft.client.MouseHandler;
import org.lwjgl.glfw.*;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArgs;
import org.spongepowered.asm.mixin.injection.invoke.arg.Args;
import top.ceroxe.mcvulkanrt.manualprofile.ManualRecording;
import top.ceroxe.mcvulkanrt.manualprofile.ManualPumpTiming;
import static top.ceroxe.mcvulkanrt.manualprofile.ManualPumpTiming.Family.KEYBOARD;
import static top.ceroxe.mcvulkanrt.manualprofile.ManualPumpTiming.Family.MOUSE;

// Wrap the registered delegates once. This includes decoding and synchronous
// execute() work but leaves queued work to runAllTasks in the tick timeline.
@Mixin(MouseHandler.class)
abstract class ManualMouseCallbackMixin {
    @ModifyArgs(method="setup", at=@At(value="INVOKE", target="Lcom/mojang/blaze3d/platform/InputConstants;setupMouseCallbacks(Lcom/mojang/blaze3d/platform/Window;Lorg/lwjgl/glfw/GLFWCursorPosCallbackI;Lorg/lwjgl/glfw/GLFWMouseButtonCallbackI;Lorg/lwjgl/glfw/GLFWScrollCallbackI;Lorg/lwjgl/glfw/GLFWDropCallbackI;)V"))
    private void traceCallbacks(Args args) {
        if (!ManualRecording.active) return;
        GLFWCursorPosCallbackI cursor = args.get(1);
        GLFWMouseButtonCallbackI button = args.get(2);
        GLFWScrollCallbackI scroll = args.get(3);
        GLFWDropCallbackI drop = args.get(4);
        args.set(1, (GLFWCursorPosCallbackI)(w, x, y) -> {
            ManualPumpTiming.enterCallback(MOUSE, "cursorPos");
            try { cursor.invoke(w, x, y); } finally { ManualPumpTiming.leaveCallback(); }
        });
        args.set(2, (GLFWMouseButtonCallbackI)(w, b, a, m) -> {
            ManualPumpTiming.enterCallback(MOUSE, "mouseButton");
            try { button.invoke(w, b, a, m); } finally { ManualPumpTiming.leaveCallback(); }
        });
        args.set(3, (GLFWScrollCallbackI)(w, x, y) -> {
            ManualPumpTiming.enterCallback(MOUSE, "scroll");
            try { scroll.invoke(w, x, y); } finally { ManualPumpTiming.leaveCallback(); }
        });
        args.set(4, (GLFWDropCallbackI)(w, count, names) -> {
            ManualPumpTiming.enterCallback(MOUSE, "fileDrop");
            try { drop.invoke(w, count, names); } finally { ManualPumpTiming.leaveCallback(); }
        });
    }
}

@Mixin(KeyboardHandler.class)
abstract class ManualKeyboardCallbackMixin {
    @ModifyArgs(method="setup", at=@At(value="INVOKE", target="Lcom/mojang/blaze3d/platform/InputConstants;setupKeyboardCallbacks(Lcom/mojang/blaze3d/platform/Window;Lorg/lwjgl/glfw/GLFWKeyCallbackI;Lorg/lwjgl/glfw/GLFWCharCallbackI;Lorg/lwjgl/glfw/GLFWPreeditCallbackI;Lorg/lwjgl/glfw/GLFWIMEStatusCallbackI;)V"))
    private void traceCallbacks(Args args) {
        if (!ManualRecording.active) return;
        GLFWKeyCallbackI key = args.get(1);
        GLFWCharCallbackI text = args.get(2);
        GLFWPreeditCallbackI preedit = args.get(3);
        GLFWIMEStatusCallbackI ime = args.get(4);
        args.set(1, (GLFWKeyCallbackI)(w, k, scan, a, m) -> {
            ManualPumpTiming.enterCallback(KEYBOARD, "key");
            try { key.invoke(w, k, scan, a, m); } finally { ManualPumpTiming.leaveCallback(); }
        });
        args.set(2, (GLFWCharCallbackI)(w, c) -> {
            ManualPumpTiming.enterCallback(KEYBOARD, "char");
            try { text.invoke(w, c); } finally { ManualPumpTiming.leaveCallback(); }
        });
        args.set(3, (GLFWPreeditCallbackI)(w, size, textPtr, blocks, sizes, focus, caret) -> {
            ManualPumpTiming.enterCallback(KEYBOARD, "imePreedit");
            try { preedit.invoke(w, size, textPtr, blocks, sizes, focus, caret); } finally { ManualPumpTiming.leaveCallback(); }
        });
        args.set(4, (GLFWIMEStatusCallbackI)w -> {
            ManualPumpTiming.enterCallback(KEYBOARD, "imeStatus");
            try { ime.invoke(w); } finally { ManualPumpTiming.leaveCallback(); }
        });
    }
}
