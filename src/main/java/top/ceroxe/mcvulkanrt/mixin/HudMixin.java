package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.Hud;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.integration.scene.RtTakeoverHud;
import top.ceroxe.mcvulkanrt.integration.scene.RtTakeoverHudSnapshot;
import net.minecraft.network.chat.Component;

/** Adds the read-only takeover HUD after vanilla has extracted its normal HUD strata. */
@Mixin(Hud.class)
abstract class HudMixin {
    @Inject(method = "extractRenderState", at = @At("TAIL"))
    private void mcvulkanrt$extractTakeoverHud(
            GuiGraphicsExtractor graphics,
            DeltaTracker deltaTracker,
            CallbackInfo callbackInfo
    ) {
        RtTakeoverHudSnapshot snapshot = RtTakeoverHud.current();
        // The presentation owner counts submitted/presented RT images, which is useful in logs
        // but is not the player's end-to-end frame rate. Display Minecraft's own render-loop FPS
        // so the HUD cannot report a fast producer while the client is visibly stalled.
        Component clientFps = Component.literal("MC FPS: " + Minecraft.getInstance().getFps());
        int width = Math.max(
                Minecraft.getInstance().font.width(snapshot.stateLine()),
                Minecraft.getInstance().font.width(clientFps)
        );
        graphics.nextStratum();
        graphics.fill(2, 2, width + 8, 25, 0xb8000000);
        graphics.text(Minecraft.getInstance().font, snapshot.stateLine(), 5, 5,
                snapshot.stateColor(), true);
        graphics.text(Minecraft.getInstance().font, clientFps, 5, 15,
                0xffe8edf2, true);
    }
}
