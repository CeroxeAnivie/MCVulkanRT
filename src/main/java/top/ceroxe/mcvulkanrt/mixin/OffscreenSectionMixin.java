package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.renderer.chunk.SectionMesh;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher.RenderSection;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import top.ceroxe.mcvulkanrt.bridge.OffscreenTerrain;

/** Reuse the native mesh lifetime, including view-area slot rotation and chunk unloads. */
@Mixin(RenderSection.class)
abstract class OffscreenSectionMixin {
    @Inject(method="setSectionMesh",at=@At("RETURN"))
    private void uploaded(SectionMesh mesh,CallbackInfoReturnable<SectionMesh> cir){OffscreenTerrain.changed((RenderSection)(Object)this);}
    @Inject(method="setSectionNode",at=@At("HEAD"))
    private void moving(long section,CallbackInfo ci){OffscreenTerrain.moving((RenderSection)(Object)this,section);}
    @Inject(method="setSectionNode",at=@At("RETURN"))
    private void moved(long section,CallbackInfo ci){OffscreenTerrain.changed((RenderSection)(Object)this);}
    @Inject(method="reset",at=@At("RETURN"))
    private void reset(CallbackInfo ci){OffscreenTerrain.changed((RenderSection)(Object)this);}
}
