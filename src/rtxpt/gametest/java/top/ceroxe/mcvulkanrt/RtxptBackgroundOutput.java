package top.ceroxe.mcvulkanrt;

import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.impl.client.gametest.util.WindowHooks;
import org.lwjgl.glfw.GLFW;

/** Test-only virtual output resizing. Never opens, focuses or enters fullscreen on the desktop. */
final class RtxptBackgroundOutput {
    private RtxptBackgroundOutput() {}

    static void resize(ClientGameTestContext context,int width,int height) {
        context.runOnClient(client -> {
            var window=client.getWindow();
            GLFW.glfwHideWindow(window.handle());
            ((WindowHooks)(Object)window).fabric_resize(width,height);
        });
        context.waitFor(client -> client.gameRenderer.mainRenderTarget().width==width
                && client.gameRenderer.mainRenderTarget().height==height,400);
        context.runOnClient(client -> {
            if(GLFW.glfwGetWindowAttrib(client.getWindow().handle(),GLFW.GLFW_VISIBLE)!=GLFW.GLFW_FALSE)
                throw new AssertionError("Background acceptance window became visible");
            MCVulkanRTClient.LOG.info("MCVULKANRT_BACKGROUND_RESIZE: output={}x{}, visible=false, actualFullscreenTest=false",width,height);
        });
    }
}
