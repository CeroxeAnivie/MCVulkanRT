package top.ceroxe.mcvulkanrt.benchmark;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.Minecraft;
import org.lwjgl.glfw.GLFW;
import top.ceroxe.mcvulkanrt.MCVulkanRTClient;

/** Real input is restored only after automatic sampling hands this test window to the user. */
public final class ManualInputControl {
    private static volatile boolean active;
    private static boolean keyboardAttached;
    private static boolean mouseAttached;

    private ManualInputControl() {}

    public static boolean active() { return active; }
    public static void keyboardAttached() { keyboardAttached = true; }
    public static void mouseAttached() { mouseAttached = true; }

    public static void activate(Minecraft client) {
        active = true;
        var window = client.getWindow();
        client.keyboardHandler.setup(window);
        client.mouseHandler.setup(window);
        ((ManualWindowGeometry)(Object)window).mcvulkanrt$restoreGeometry();
        if (!keyboardAttached || !mouseAttached)
            throw new AssertionError("Native keyboard/mouse callbacks were not installed");
        if(Boolean.getBoolean("mcvulkanrt.manualAcceptanceOnly")){
            MCVulkanRTClient.LOG.info("MC_NATIVE_INPUT_READY: keyboardCallbacks=true, mouseCallbacks=true, noSyntheticInput=true");
            return;
        }
        // Check the same entry point MouseHandler uses, including Fabric's test injections.
        InputConstants.grabOrReleaseMouse(window, GLFW.GLFW_CURSOR_DISABLED,
                window.getScreenWidth() / 2.0, window.getScreenHeight() / 2.0);
        boolean captured = GLFW.glfwGetInputMode(window.handle(), GLFW.GLFW_CURSOR) == GLFW.GLFW_CURSOR_DISABLED;
        InputConstants.grabOrReleaseMouse(window, GLFW.GLFW_CURSOR_NORMAL,
                window.getScreenWidth() / 2.0, window.getScreenHeight() / 2.0);
        if (!captured || GLFW.glfwGetInputMode(window.handle(), GLFW.GLFW_CURSOR) != GLFW.GLFW_CURSOR_NORMAL)
            throw new AssertionError("Native mouse capture/release is still blocked");
        MCVulkanRTClient.LOG.info("MC_NATIVE_INPUT_READY: keyboardCallbacks=true, mouseCallbacks=true, nativeCursorCaptureVerified=true, focused={}",
                window.isFocused());
    }
}
