package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.DeltaTracker;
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

@Mixin(value = Gui.class, remap = false)
public abstract class GuiMixin {
    @Shadow
    @Final
    private net.minecraft.client.Minecraft minecraft;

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
    private void mcvulkanrt$extractDebugOverlay(
            DeltaTracker deltaTracker,
            boolean renderHud,
            boolean renderScreen,
            CallbackInfo callbackInfo
    ) {
        if (!renderHud) {
            return;
        }
        RtDebugOverlay.extract(new GuiGraphicsExtractor(minecraft, guiRenderState, 0, 0));
    }
}
