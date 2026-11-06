package top.ceroxe.mcvulkanrt.diagnostics;

import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.minecraft.client.KeyMapping;
import org.lwjgl.glfw.GLFW;

/** Explicit player controls; switching is applied once at the next render-frame boundary. */
public final class DiagnosticKeys {
    private DiagnosticKeys() {}
    public static void register() {
        var toggle=KeyMappingHelper.registerKeyMapping(new KeyMapping("key.mcvulkanrt.diagnostics",GLFW.GLFW_KEY_F8,KeyMapping.Category.DEBUG));
        var detail=KeyMappingHelper.registerKeyMapping(new KeyMapping("key.mcvulkanrt.diagnostics_detail",GLFW.GLFW_KEY_F9,KeyMapping.Category.DEBUG));
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            while(toggle.consumeClick()) RenderCosts.enabled(!RenderCosts.enabled());
            while(detail.consumeClick()) RenderCosts.level(RenderCosts.level()==RenderCosts.Level.DEEP?RenderCosts.Level.SUMMARY:RenderCosts.Level.DEEP);
        });
    }
}
