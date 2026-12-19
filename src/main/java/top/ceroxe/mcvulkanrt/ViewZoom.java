package top.ceroxe.mcvulkanrt;

import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.minecraft.client.Camera;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.Identifier;
import org.lwjgl.glfw.GLFW;

/** A zoom gesture belongs to one key press, never to the player's persistent camera settings. */
public final class ViewZoom extends KeyMapping {
    private static ViewZoom binding;
    private static final double START = 3.0;
    private double magnification = START;

    private ViewZoom() {
        super("key.mcvulkanrt.zoom", GLFW.GLFW_KEY_C,
                Category.register(Identifier.fromNamespaceAndPath("mcvulkanrt", "camera")));
    }

    static void register() {
        binding = new ViewZoom();
        KeyMappingHelper.registerKeyMapping(binding);
    }

    @Override public void setDown(boolean down) {
        if (!down) magnification = START;
        super.setDown(down);
    }

    @Override public void setKey(InputConstants.Key key) {
        release();
        super.setKey(key);
    }

    // Don't synthesize a press when returning from chat / the original-picture comparison.
    @Override protected boolean shouldSetOnIngameFocus() { return false; }

    private static boolean active() {
        if (binding == null || !binding.isDown()) return false;
        Minecraft client = Minecraft.getInstance();
        if (client.player == null || client.level == null || !client.isWindowActive()
                || client.gui.screen() != null || client.gui.overlay() != null || binding.isUnbound()) {
            binding.release();
            return false;
        }
        return !client.gameRenderer.mainCamera().isPanoramicMode();
    }

    public static float fieldOfView(Camera camera, float degrees) {
        if (!active() || camera != Minecraft.getInstance().gameRenderer.mainCamera()) return degrees;
        return (float)(degrees / binding.magnification);
    }

    public static double sensitivity(double base) {
        return active() ? base / binding.magnification : base;
    }

    static double step(double previous, double vertical) {
        if (vertical == 0) return previous;
        return Math.clamp(previous * (vertical > 0 ? 1.1 : 0.9), 1.0, 50.0);
    }

    public static boolean scroll(double vertical) {
        if (!active()) return false;
        binding.magnification = step(binding.magnification, vertical);
        return true;
    }
}
