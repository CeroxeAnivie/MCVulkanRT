package top.ceroxe.mcvulkanrt.mixin;
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.bridge.LiquidMedia;
@Mixin(FeatureRenderDispatcher.PreparedFrame.class)
abstract class LiquidPassMixin {
    @Inject(method="executeTranslucent",at=@At("HEAD"))
    private void liquidDepth(CallbackInfo ci){LiquidMedia.beforeTranslucent();}

    @Inject(method="executeTranslucent",at=@At("RETURN"))
    private void liquidFeatureDepth(CallbackInfo ci){LiquidMedia.captureFeatureDepth();}

    @Inject(method="executeTranslucentAfterTerrain",at=@At("HEAD"))
    private void liquidBeforeParticles(CallbackInfo ci){LiquidMedia.compositeBeforeParticles();}

    @Inject(method="executeTranslucentAfterTerrain",at=@At("RETURN"))
    private void liquidSeparateParticleDepth(CallbackInfo ci){LiquidMedia.captureSeparateParticleDepth();}
}
