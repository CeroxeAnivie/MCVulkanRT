package top.ceroxe.mcvulkanrt.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming;

/**
 * API 5's allocator already versions every committed mutation, including retirement.
 * Its synchronized immutable state queries can reuse the exact version's snapshot.
 * The API artifacts stay untouched; no allocation, retirement or fence is bypassed.
 */
@Mixin(targets="top.ceroxe.rt.renderer.backend.vulkan.VulkanRangeArena",remap=false)
abstract class RendererRangeArenaMixin {
    @Shadow private long stateVersion;
    @Unique private Object mcvulkanrt$state;
    @Unique private long mcvulkanrt$stateVersion;
    @Unique private Object mcvulkanrt$releasedState;
    @Unique private long mcvulkanrt$releasedVersion;
    @Unique private long mcvulkanrt$releasedEpoch;
    // Validate real backend states during warm-up, including apply/retirement changes.
    @Unique private int mcvulkanrt$stateChecks=64,mcvulkanrt$releaseChecks=64;
    @Unique private static final boolean mcvulkanrt$disabled=Boolean.getBoolean("mcvulkanrt.disableArenaStateReuse");

    @Inject(method="state",at=@At("HEAD"),cancellable=true,remap=false)
    private void reuseState(CallbackInfoReturnable<Object> cir) {
        if(mcvulkanrt$disabled)return;
        if(mcvulkanrt$state!=null&&mcvulkanrt$stateVersion==stateVersion){
            if(mcvulkanrt$stateChecks>0)return;
            ComponentTiming.count("delivery.arenaStateHits",1);
            cir.setReturnValue(mcvulkanrt$state);
        }else ComponentTiming.count("delivery.arenaStateScans",1);
    }

    @Inject(method="state",at=@At("RETURN"),remap=false)
    private void rememberState(CallbackInfoReturnable<Object> cir) {
        if(mcvulkanrt$stateChecks>0&&mcvulkanrt$state!=null&&mcvulkanrt$stateVersion==stateVersion){
            if(!mcvulkanrt$state.equals(cir.getReturnValue()))throw new IllegalStateException("Allocator state changed without version update");
            mcvulkanrt$stateChecks--;ComponentTiming.count("delivery.arenaStateVerified",1);
        }
        mcvulkanrt$state=cir.getReturnValue();mcvulkanrt$stateVersion=stateVersion;
    }

    @Inject(method="releaseThrough",at=@At("HEAD"),cancellable=true,remap=false)
    private void reuseRetirement(long epoch,CallbackInfoReturnable<Object> cir) {
        if(mcvulkanrt$disabled)return;
        if(mcvulkanrt$releasedState!=null&&mcvulkanrt$releasedEpoch==epoch&&mcvulkanrt$releasedVersion==stateVersion){
            if(mcvulkanrt$releaseChecks>0)return;
            ComponentTiming.count("delivery.arenaRetirementHits",1);
            cir.setReturnValue(mcvulkanrt$releasedState);
        }else ComponentTiming.count("delivery.arenaRetirementScans",1);
    }

    @Inject(method="releaseThrough",at=@At("RETURN"),remap=false)
    private void rememberRetirement(long epoch,CallbackInfoReturnable<Object> cir) {
        if(mcvulkanrt$releaseChecks>0&&mcvulkanrt$releasedState!=null&&mcvulkanrt$releasedEpoch==epoch&&mcvulkanrt$releasedVersion==stateVersion){
            if(!mcvulkanrt$releasedState.equals(cir.getReturnValue()))throw new IllegalStateException("Allocator retirement changed without version/epoch update");
            mcvulkanrt$releaseChecks--;ComponentTiming.count("delivery.arenaRetirementVerified",1);
        }
        mcvulkanrt$releasedState=cir.getReturnValue();mcvulkanrt$releasedEpoch=epoch;mcvulkanrt$releasedVersion=stateVersion;
    }
}
