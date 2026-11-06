package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.extract.LevelExtractor;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.lighting.EntityLightStates;

@Mixin(LevelExtractor.class)
abstract class EntityLightExtractionMixin {
    @Shadow private ClientLevel level;

    @Inject(method = "extract", at = @At("HEAD"))
    private void begin(CallbackInfo ci) { EntityLightStates.beginExtraction(level); }

    @Inject(method = "extract", at = @At("RETURN"))
    private void end(CallbackInfo ci) { EntityLightStates.endExtraction(); }
}
