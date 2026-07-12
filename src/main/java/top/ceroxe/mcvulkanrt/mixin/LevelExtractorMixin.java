package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.extract.LevelExtractor;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.bridge.RenderObservationHooks;
import top.ceroxe.mcvulkanrt.bridge.VanillaSkyRenderStateExtractor;

@Mixin(value = LevelExtractor.class, remap = false)
public abstract class LevelExtractorMixin {
    @Shadow
    private ClientLevel level;

    @Shadow
    @Final
    private LevelRenderState levelRenderState;

    @Shadow
    @Final
    private LevelRenderer levelRenderer;

    @Inject(
            method = "extract(Lnet/minecraft/client/DeltaTracker;Lnet/minecraft/client/Camera;F)V",
            at = @At("HEAD"),
            remap = false
    )
    private void mcvulkanrt$beginDynamicFrameCollection(
            DeltaTracker deltaTracker,
            Camera camera,
            float deltaPartialTick,
            CallbackInfo callbackInfo
    ) {
        /*
         * Entity and particle render states are produced during extraction, not
         * during LevelRenderer submission. Opening the frame here matches
         * vanilla ownership and prevents the later renderer hook from clearing
         * already-captured dynamic facts.
         */
        RenderObservationHooks.dynamicFrameCollectionStart();
    }

    @Inject(
            method = "extract(Lnet/minecraft/client/DeltaTracker;Lnet/minecraft/client/Camera;F)V",
            at = @At("RETURN"),
            remap = false
    )
    private void mcvulkanrt$fillSkyRenderStateForRtReplacement(
            DeltaTracker deltaTracker,
            Camera camera,
            float deltaPartialTick,
            CallbackInfo callbackInfo
    ) {
        /*
         * RT replacement can cancel LevelRenderer before the vanilla SkyRenderer
         * is ever constructed. LevelExtractor then skips sky extraction forever,
         * even though all facts needed by RT are CPU environment attributes.
         */
        VanillaSkyRenderStateExtractor.fillMissingSkyState(
                level,
                deltaPartialTick,
                camera,
                levelRenderState.skyRenderState
        );
    }

    @Inject(
            method = "applyFrustum(Lnet/minecraft/client/renderer/culling/Frustum;)V",
            at = @At("RETURN"),
            remap = false
    )
    private void mcvulkanrt$publishCompletedVisibleSectionView(Frustum frustum, CallbackInfo callbackInfo) {
        RenderObservationHooks.frustumVisibleSectionsPublished(levelRenderer.visibleSections());
    }
}
