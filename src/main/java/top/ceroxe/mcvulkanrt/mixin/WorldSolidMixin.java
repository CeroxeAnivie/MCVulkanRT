package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.renderer.feature.FeatureRenderDispatcher;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.bridge.FeatureGeometry;
import top.ceroxe.mcvulkanrt.bridge.TerrainBridge;
import net.minecraft.client.renderer.feature.FeatureFrameContext;
import net.minecraft.client.renderer.feature.phase.FeatureRenderPhase;

@Mixin(FeatureRenderDispatcher.PreparedFrame.class)
abstract class WorldSolidMixin {
    @Shadow private void executePhase(FeatureRenderPhase<?> phase, FeatureFrameContext context) { throw new AssertionError(); }
    @Inject(method = "executeSolid", at = @At("RETURN"))
    private void lightAirBeforeTransparentSurfaces(CallbackInfo ci) {
        if (FeatureGeometry.worldFrame()) TerrainBridge.afterOpaqueFeatures();
    }
    @Inject(method = "executeSolid", at = @At("HEAD"))
    private void compositeTerrainBeforeFeatures(CallbackInfo ci) {
        // LevelRenderer has drawn opaque terrain, and the RT gain describes those
        // receivers only. Apply it before native features write their own color and depth.
        if (FeatureGeometry.worldFrame()) TerrainBridge.afterOpaque();
    }
    // MC 26.2's first translucent phase is the entity's textured ground shadow. It would
    // cover the already traced shadow with the old round blob. Other overlays stay native.
    @Redirect(method = "executeTranslucent", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/feature/FeatureRenderDispatcher$PreparedFrame;executePhase(Lnet/minecraft/client/renderer/feature/phase/FeatureRenderPhase;Lnet/minecraft/client/renderer/feature/FeatureFrameContext;)V", ordinal = 0))
    private void tracedEntityShadow(FeatureRenderDispatcher.PreparedFrame frame, FeatureRenderPhase<?> phase, FeatureFrameContext context) {
        if (!TerrainBridge.worldPresented()) executePhase(phase, context);
    }
}
