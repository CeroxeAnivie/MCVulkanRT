package top.ceroxe.mcvulkanrt.mixin;

import java.util.function.Supplier;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.options.OptionsScreen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.Slice;
import top.ceroxe.mcvulkanrt.RenderOptionsScreen;

@Mixin(OptionsScreen.class)
abstract class VideoSettingsScreenMixin {
    // Limit the injection to the video button itself, not the shared button factory.
    @ModifyArg(method = "init", index = 1, require = 1, allow = 1,
            slice = @Slice(from = @At(value = "FIELD", target = "Lnet/minecraft/client/gui/screens/options/OptionsScreen;VIDEO:Lnet/minecraft/network/chat/Component;"),
                    to = @At(value = "FIELD", target = "Lnet/minecraft/client/gui/screens/options/OptionsScreen;CONTROLS:Lnet/minecraft/network/chat/Component;")),
            at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/screens/options/OptionsScreen;openScreenButton(Lnet/minecraft/network/chat/Component;Ljava/util/function/Supplier;)Lnet/minecraft/client/gui/components/Button;"))
    private Supplier<Screen> mcvulkanrt$graphics(Supplier<Screen> original) {
        return () -> RenderOptionsScreen.open((Screen)(Object)this, original);
    }
}
