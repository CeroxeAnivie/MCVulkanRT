package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.bridge.ShadowOnlyExtraction;
import top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming;

@Mixin(EntityRenderer.class)
abstract class ShadowOnlyExtractionMixin {
    @Inject(method="extractShadow",at=@At("HEAD"),cancellable=true,require=1)
    private void mcvulkanrt$skipUnconsumedGroundShadow(EntityRenderState state,Minecraft client,Level level,CallbackInfo ci){
        if(!ShadowOnlyExtraction.clearGroundShadowIfActive(this,state))return;
        ComponentTiming.count("entity.shadowOnly.skippedGroundShadow",1);
        ci.cancel();
    }
}
