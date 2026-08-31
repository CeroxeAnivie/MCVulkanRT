package top.ceroxe.mcvulkanrt.mixin.opengl;

import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.Hud;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.renderer.G3PackageRuntime;

/** Displays bounded G3 takeover and presented-frame counters in the existing Minecraft HUD. */
@Mixin(Hud.class)
public abstract class MCVulkanRTHudMixin {
    @Inject(method = "extractRenderState", at = @At("RETURN"), remap = true)
    private void mcvulkanrt$g3Status(GuiGraphicsExtractor graphics, DeltaTracker deltaTracker,
            CallbackInfo callbackInfo) {
        G3PackageRuntime runtime = G3PackageRuntime.current();
        String state = runtime.visibleFrames() > 0L ? "G3 RT ACTIVE" : runtime.active() ? "G3 RT READY" : "G3 RT OFF";
        String text = state + " | frames=" + runtime.visibleFrames();
        graphics.text(Minecraft.getInstance().font, text, 4, 4,
                runtime.visibleFrames() > 0L ? 0xff55ff55 : 0xffffcc55, false);
    }
}
