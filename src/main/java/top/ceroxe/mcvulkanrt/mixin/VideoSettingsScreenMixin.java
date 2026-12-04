package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.gui.components.Button;
import net.minecraft.client.Options;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.options.VideoSettingsScreen;
import net.minecraft.client.gui.screens.options.OptionsSubScreen;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.RenderOptionsScreen;

@Mixin(VideoSettingsScreen.class)
abstract class VideoSettingsScreenMixin extends OptionsSubScreen {
    protected VideoSettingsScreenMixin(Screen parent, Options options, Component title) {
        super(parent, options, title);
    }

    @Inject(method = "addOptions", at = @At("HEAD"))
    private void addRenderOptionsButton(CallbackInfo ci) {
        list.addBig(Button.builder(Component.translatable("mcvulkanrt.options.title"),
                button -> minecraft.gui.setScreen(new RenderOptionsScreen(this, options))).build());
    }
}
