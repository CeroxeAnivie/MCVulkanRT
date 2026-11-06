package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.RotatingSectionStorage;
import net.minecraft.client.renderer.ViewArea;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher.RenderSection;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.bridge.CompiledTerrainStream;

@Mixin(ViewArea.class)
abstract class ViewAreaCaptureMixin {
    @Shadow @Final private RotatingSectionStorage<RenderSection> sections;
    @Inject(method="<init>",at=@At("RETURN"))
    private void ownCapture(CallbackInfo ci) { sections.forEach(CompiledTerrainStream::own); }
    @Inject(method="releaseAllBuffers",at=@At("HEAD"))
    private void releaseCapture(CallbackInfo ci) {
        // 26.2's iterator omits the last slot; its forEach implementation covers the full storage.
        sections.forEach(CompiledTerrainStream::retire);
    }
}
