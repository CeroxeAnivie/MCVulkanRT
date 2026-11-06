package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.renderer.chunk.SectionMesh;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher.RenderSection;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import top.ceroxe.mcvulkanrt.bridge.CompiledTerrainStream;

@Mixin(RenderSection.class)
abstract class TerrainSectionLifecycleMixin {
    @Inject(method = "setSectionMesh", at = @At("RETURN"))
    private void committed(SectionMesh mesh, CallbackInfoReturnable<SectionMesh> cir) {
        CompiledTerrainStream.committed((RenderSection)(Object)this, mesh);
    }
    @Inject(method = "reset", at = @At("HEAD"))
    private void released(CallbackInfo ci) {
        CompiledTerrainStream.released((RenderSection)(Object)this);
    }
}
