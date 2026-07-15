package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.gui.font.FontTexture;
import net.minecraft.client.gui.font.GlyphRenderTypes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.bridge.material.RtRuntimeTextureMirror;

import java.util.function.Supplier;

@Mixin(value = FontTexture.class, remap = false)
public abstract class FontTextureMirrorMixin {
    @Inject(method = "<init>", at = @At("RETURN"), remap = false)
    private void mcvulkanrt$trackRuntimeFontAtlas(
            Supplier<String> label,
            GlyphRenderTypes renderTypes,
            boolean colored,
            CallbackInfo callbackInfo
    ) {
        FontTexture texture = (FontTexture) (Object) this;
        RtRuntimeTextureMirror.trackFontTexture(texture.getTexture());
    }
}
