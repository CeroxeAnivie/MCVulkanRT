package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.renderer.state.gui.GuiRenderState;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.renderer.RtDebugOverlay;

/**
 * Appends renderer diagnostics to Minecraft's already extracted GUI state.
 *
 * <p>The hook deliberately owns no timing or takeover state. Minecraft 26.2
 * creates one {@link GuiGraphicsExtractor} per GUI extraction and applies its
 * cursor last; inserting immediately before that stable CFR boundary keeps the
 * overlay above Vanilla HUD/screens while all displayed facts still come from
 * the renderer's immutable diagnostic snapshot.</p>
 */
@Mixin(value = Gui.class, remap = false)
public abstract class GuiDiagnosticsMixin {
    @Shadow
    @Final
    private Minecraft minecraft;

    @Shadow
    @Final
    private GuiRenderState guiRenderState;

    @Inject(
            method = "extractRenderState(Lnet/minecraft/client/DeltaTracker;ZZ)V",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/gui/GuiGraphicsExtractor;applyCursor(Lcom/mojang/blaze3d/platform/Window;)V"
            ),
            remap = false
    )
    private void mcvulkanrt$appendRendererDiagnostics(
            DeltaTracker deltaTracker,
            boolean shouldRenderLevel,
            boolean resourcesLoaded,
            CallbackInfo callbackInfo
    ) {
        if (!shouldRenderLevel) {
            return;
        }
        // Mouse coordinates are irrelevant to non-interactive text. Avoiding
        // local capture makes this hook resilient to unrelated GUI locals.
        RtDebugOverlay.extract(new GuiGraphicsExtractor(minecraft, guiRenderState, 0, 0));
    }
}
