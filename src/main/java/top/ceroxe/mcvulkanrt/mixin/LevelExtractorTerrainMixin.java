package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.extract.LevelExtractor;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.minecraft.McBridgeHooks;
import top.ceroxe.mcvulkanrt.minecraft.diagnostics.McBridgeClock;
import top.ceroxe.mcvulkanrt.minecraft.terrain.vanilla.McTerrainSourceCapture;

/** Exact CFR HEAD recovery and TAIL source capture; all ownership remains outside the Mixin. */
@Mixin(value = LevelExtractor.class, remap = false)
public abstract class LevelExtractorTerrainMixin {
    @Shadow
    @Final
    private Minecraft minecraft;

    @Shadow
    @Final
    private LevelRenderState levelRenderState;

    @Shadow
    public abstract void allChanged();

    @Shadow
    public abstract void setSectionDirty(int sectionX, int sectionY, int sectionZ);

    @Inject(
            method = "extract(Lnet/minecraft/client/DeltaTracker;Lnet/minecraft/client/Camera;F)V",
            at = @At("HEAD"),
            remap = false
    )
    private void mcvulkanrt$applyTerrainRecoveryBeforeExtraction(
            DeltaTracker deltaTracker,
            Camera camera,
            float deltaPartialTick,
            CallbackInfo callbackInfo
    ) {
        var recovery = McBridgeHooks.beginTerrainExtraction();
        if (recovery.fullResync()) {
            allChanged();
            return;
        }
        for (var section : recovery.sectionCauseMasks().keySet()) {
            setSectionDirty(section.x(), section.y(), section.z());
        }
    }

    @Inject(
            method = "extract(Lnet/minecraft/client/DeltaTracker;Lnet/minecraft/client/Camera;F)V",
            at = @At("TAIL"),
            remap = false
    )
    private void mcvulkanrt$captureTerrainSourcesAfterExtraction(
            DeltaTracker deltaTracker,
            Camera camera,
            float deltaPartialTick,
            CallbackInfo callbackInfo
    ) {
        McBridgeHooks.onTerrainSourceCapture(McTerrainSourceCapture.capture(
                levelRenderState, minecraft, McBridgeClock.nowNanos()
        ));
    }
}
