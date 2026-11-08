package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.RotatingSectionStorage;
import net.minecraft.client.renderer.ViewArea;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher.RenderSection;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.bridge.OffscreenTerrain;

@Mixin(ViewArea.class)
abstract class ViewAreaCaptureMixin {
    @Shadow @Final private RotatingSectionStorage<RenderSection> sections;
    @Inject(method="<init>",at=@At("RETURN"))
    private void own(CallbackInfo ci){OffscreenTerrain.own(sections);}
    @Inject(method="releaseAllBuffers",at=@At("HEAD"))
    private void release(CallbackInfo ci){OffscreenTerrain.release(sections);}
}
