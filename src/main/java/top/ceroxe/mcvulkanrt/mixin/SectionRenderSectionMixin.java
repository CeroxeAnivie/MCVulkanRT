package top.ceroxe.mcvulkanrt.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.bridge.MinecraftRtBridge;

/** Mirrors ViewArea section-slot reuse into explicit RT instance retirement. */
@Mixin(targets = "net.minecraft.client.renderer.chunk.SectionRenderDispatcher$RenderSection")
abstract class SectionRenderSectionMixin {
    @Shadow
    private volatile long sectionNode;

    @Inject(method = "reset", at = @At("HEAD"))
    private void mcvulkanrt$invalidateSection(CallbackInfo callback) {
        MinecraftRtBridge.invalidateSection(sectionNode);
    }
}
