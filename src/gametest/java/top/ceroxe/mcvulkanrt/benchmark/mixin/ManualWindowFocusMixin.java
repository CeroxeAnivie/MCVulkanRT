package top.ceroxe.mcvulkanrt.benchmark.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.mojang.blaze3d.platform.Window;
import com.mojang.blaze3d.platform.WindowEventHandler;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.system.MemoryStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Final;
import top.ceroxe.mcvulkanrt.benchmark.ManualInputControl;
import top.ceroxe.mcvulkanrt.benchmark.ManualWindowGeometry;

/** Fabric freezes test dimensions. Manual control must restore real window/framebuffer callbacks too. */
@Mixin(Window.class)
abstract class ManualWindowFocusMixin implements ManualWindowGeometry {
    @Shadow public abstract long handle();
    @Shadow private boolean isSoftScreen(){throw new AssertionError("Mixin shadow");}
    @Shadow private int x,y,width,height,framebufferWidth,framebufferHeight;
    @Shadow private boolean minimized;
    @Shadow @Final private WindowEventHandler eventHandler;

    @WrapMethod(method = "isFocused")
    private boolean realWindowFocus(Operation<Boolean> original) {
        // A hidden callback fixture has no OS focus; emulate only this one test's focus gate.
        if (ManualInputControl.active() && Boolean.getBoolean("mcvulkanrt.manualGeometryCheck")) return true;
        return ManualInputControl.active() ? GLFW.glfwGetWindowAttrib(handle(), GLFW.GLFW_FOCUSED) == GLFW.GLFW_TRUE
                : original.call();
    }

    @WrapMethod(method="onMove")
    private void realMove(long window,int newX,int newY,Operation<Void> original){
        original.call(window,newX,newY);
        if(ManualInputControl.active()&&window==handle()){x=newX;y=newY;}
    }

    @WrapMethod(method="onResize")
    private void realWindowSize(long window,int newWidth,int newHeight,Operation<Void> original){
        // Keep Fabric's real-size bookkeeping current as well as vanilla's logical size.
        original.call(window,newWidth,newHeight);
        if(ManualInputControl.active()&&window==handle()){width=newWidth;height=newHeight;}
    }

    @WrapMethod(method="onFramebufferResize")
    private void realFramebufferSize(long window,int newWidth,int newHeight,Operation<Void> original){
        original.call(window,newWidth,newHeight);
        if(ManualInputControl.active()&&window==handle())mcvulkanrt$framebuffer(newWidth,newHeight,false);
    }

    @WrapMethod(method="setMode")
    private void realMode(Operation<Void> original){
        original.call();
        if(ManualInputControl.active())mcvulkanrt$restoreGeometry();
    }

    @Override public void mcvulkanrt$restoreGeometry(){
        try(var stack=MemoryStack.stackPush()){
            var a=stack.mallocInt(1);var b=stack.mallocInt(1);
            GLFW.glfwGetWindowPos(handle(),a,b);x=a.get(0);y=b.get(0);
            GLFW.glfwGetWindowSize(handle(),a,b);width=a.get(0);height=b.get(0);
            // Fabric updates window fields and GUI without necessarily reconfiguring the presentation surface.
            GLFW.glfwGetFramebufferSize(handle(),a,b);mcvulkanrt$framebuffer(a.get(0),b.get(0),true);
        }
    }
    private void mcvulkanrt$framebuffer(int newWidth,int newHeight,boolean restore){
        if(newWidth==0||newHeight==0){minimized=true;return;}
        int effectiveHeight=isSoftScreen()?newHeight-1:newHeight;
        if(!restore&&framebufferWidth==newWidth&&framebufferHeight==effectiveHeight&&!minimized)return;
        framebufferWidth=newWidth;framebufferHeight=effectiveHeight;minimized=false;
        eventHandler.framebufferSizeChanged();
    }
}
