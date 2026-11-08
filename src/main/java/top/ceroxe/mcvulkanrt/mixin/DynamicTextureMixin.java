package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.renderer.texture.DynamicTexture;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.bridge.DynamicTextureRevision;

@Mixin(DynamicTexture.class)
abstract class DynamicTextureMixin implements DynamicTextureRevision {
    @Unique private long mcvulkanrt$revision;
    @Inject(method="upload",at=@At("RETURN"))
    private void uploaded(CallbackInfo ci) { mcvulkanrt$revision++; }
    @Override public long mcvulkanrt$revision() { return mcvulkanrt$revision; }
}
