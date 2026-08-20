package top.ceroxe.mcvulkanrt.mixin.opengl;

import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.Hud;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.renderer.RendererApiRuntime;

/** Adds host-presented RT state after vanilla HUD extraction, without replacing any vanilla GUI. */
@Mixin(Hud.class)
public abstract class MCVulkanRTHudMixin {
    @Inject(method = "extractRenderState", at = @At("RETURN"), remap = true)
    private void mcvulkanrt$appendRtStatus(GuiGraphicsExtractor graphics, DeltaTracker deltaTracker,
            CallbackInfo callbackInfo) {
        RendererApiRuntime.PresentedFrameStats stats = RendererApiRuntime.current().presentedFrameStats();
        String fps = stats.hasPresentedFrame() && Double.isFinite(stats.presentedFps())
                ? String.format(java.util.Locale.ROOT, "%.1f", stats.presentedFps()) : "--";
        String state = stats.hasPresentedFrame() ? "RT TAKEOVER ACTIVE"
                : stats.runtimeActive() ? "RT READY" : "RT OFF";
        graphics.text(Minecraft.getInstance().font, state + " | Presented FPS: " + fps,
                4, 4, stats.hasPresentedFrame() ? 0xff55ff55 : 0xffffcc55, false);
    }
}
