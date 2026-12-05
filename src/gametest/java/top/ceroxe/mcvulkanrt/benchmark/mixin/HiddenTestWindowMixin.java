package top.ceroxe.mcvulkanrt.benchmark.mixin;

import net.minecraft.client.Minecraft;
import org.lwjgl.glfw.GLFW;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;
import top.ceroxe.mcvulkanrt.MCVulkanRTClient;

/** Keep automatic acceptance invisible from creation, including the first startup frame. */
@Mixin(Minecraft.class)
abstract class HiddenTestWindowMixin {
    @Redirect(method = "<init>", at = @At(value = "INVOKE",
            target = "Lorg/lwjgl/glfw/GLFW;glfwShowWindow(J)V"))
    private void keepAutomaticTestHidden(long window) {
        if (!Boolean.getBoolean("mcvulkanrt.manualAcceptanceOnly")
                && (Boolean.getBoolean("mcvulkanrt.visibleMotionDemo")
                || Boolean.getBoolean("mcvulkanrt.visibleAcceptance")
                || "realtime".equalsIgnoreCase(System.getProperty("mcvulkanrt.trailerMode")))) {
            GLFW.glfwShowWindow(window);
            return;
        }
        if (GLFW.glfwGetWindowAttrib(window, GLFW.GLFW_VISIBLE) != GLFW.GLFW_FALSE)
            throw new AssertionError("Automatic test window was visible before startup");
        MCVulkanRTClient.LOG.info("MC_AUTOMATIC_WINDOW_HIDDEN: startupShowSuppressed=true, visible=false");
    }
}
