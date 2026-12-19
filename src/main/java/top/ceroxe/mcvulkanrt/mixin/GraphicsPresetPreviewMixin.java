package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.GraphicsPreset;
import net.minecraft.client.OptionInstance;
import net.minecraft.client.gui.screens.options.OptionsSubScreen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.PresetPreview;

@Mixin(GraphicsPreset.class)
abstract class GraphicsPresetPreviewMixin {
    @Inject(method = "set", at = @At("HEAD"), cancellable = true)
    private static void mcvulkanrt$preview(OptionsSubScreen screen, OptionInstance<?> option, Object value, CallbackInfo ci) {
        if (PresetPreview.capture(option, value)) ci.cancel();
    }
}
