package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.SectionUpdateTracker;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.bridge.OffscreenTerrain;

/** Chunk/light/block changes already reach this native tracker; borrow its exact invalidation. */
@Mixin(SectionUpdateTracker.class)
abstract class OffscreenDirtyTrackerMixin {
    @Inject(method="setDirty",at=@At("RETURN"))
    private void dirty(int x,int y,int z,boolean player,CallbackInfo ci) {
        OffscreenTerrain.sourceChanged((SectionUpdateTracker)(Object)this,x,y,z);
        top.ceroxe.mcvulkanrt.bridge.WorldBounceField.invalidate(x,y,z);
    }
}
