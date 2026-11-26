package top.ceroxe.mcvulkanrt.benchmark.mixin;

import com.mojang.blaze3d.opengl.GlTexture;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import top.ceroxe.mcvulkanrt.benchmark.ReflectionTrace;
import top.ceroxe.mcvulkanrt.bridge.ShadowPresenter;

@Mixin(value=ShadowPresenter.class, remap=false)
abstract class ReflectionCompositeMixin {
    @Inject(method="composite", at=@At("HEAD"))
    private void traceBefore(CallbackInfoReturnable<Boolean> callback) {
        if (ReflectionTrace.captured()) return;
        var target = Minecraft.getInstance().gameRenderer.mainRenderTarget();
        ReflectionTrace.before(((GlTexture)target.getColorTexture()).glId(), target.width, target.height);
    }

    @Inject(method="composite", at=@At("RETURN"))
    private void traceAfter(CallbackInfoReturnable<Boolean> callback) {
        if (ReflectionTrace.captured()) return;
        var target = Minecraft.getInstance().gameRenderer.mainRenderTarget();
        ReflectionTrace.after(((GlTexture)target.getColorTexture()).glId(), target.width, target.height);
    }
}
