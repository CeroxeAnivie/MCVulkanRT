package top.ceroxe.mcvulkanrt.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import top.ceroxe.mcvulkanrt.bridge.RenderObservationHooks;

@Mixin(value = ClientLevel.class, remap = false)
public abstract class ClientLevelMixin {
    @WrapMethod(
            method = "setServerVerifiedBlockState(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;I)V"
    )
    private void mcvulkanrt$observeServerVerifiedBlockState(
            BlockPos pos,
            BlockState state,
            int updateFlags,
            Operation<Void> original
    ) {
        ClientLevel level = (ClientLevel) (Object) this;
        BlockState previous = level.getBlockState(pos);
        original.call(pos, state, updateFlags);
        /*
         * ClientLevel deliberately invokes super.setBlock here, bypassing its
         * own setBlock override. This is the authority for server-driven
         * placement, neighbor/scheduled/random ticks, leaf decay, fluid flow,
         * redstone, pistons, and falling-block takeoff/landing. Prediction
         * acknowledgements that do not change client state remain no-ops.
         */
        if (level.getBlockState(pos) != previous) {
            RenderObservationHooks.blockStateChanged(level, pos, true);
        }
    }

    @Inject(
            method = "setBlock(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;II)Z",
            at = @At("RETURN"),
            remap = false
    )
    private void mcvulkanrt$afterSetBlock(
            BlockPos pos,
            BlockState state,
            int updateFlags,
            int updateLimit,
            CallbackInfoReturnable<Boolean> callbackInfo
    ) {
        /*
         * ClientLevel.setBlock is the authoritative boundary shared by local
         * break prediction, server verification/rollback, and section block
         * update packets. Full chunk packet materialization bypasses this
         * method, so a successful return is a precise interactive/dynamic
         * mutation signal rather than a streaming heuristic.
         *
         * Keep this hook above LevelChunk: observing LevelChunk.setBlockState
         * required a mutable packet-replacement guard and allowed packet
         * lifecycle state to suppress later player edits. The ClientLevel
         * return value already expresses the final vanilla mutation outcome.
         */
        RenderObservationHooks.blockStateChanged(
                (ClientLevel) (Object) this,
                pos,
                callbackInfo.getReturnValueZ()
        );
    }

    @Inject(method = "setSectionDirtyWithNeighbors(III)V", at = @At("HEAD"), remap = false)
    private void mcvulkanrt$onSectionDirtyWithNeighbors(int sectionX, int sectionY, int sectionZ, CallbackInfo callbackInfo) {
        RenderObservationHooks.sectionDirtyWithNeighbors((ClientLevel) (Object) this, sectionX, sectionY, sectionZ);
    }

    @Inject(method = "setSectionRangeDirty(IIIIII)V", at = @At("HEAD"), remap = false)
    private void mcvulkanrt$onSectionRangeDirty(
            int sectionMinX,
            int sectionMinY,
            int sectionMinZ,
            int sectionMaxX,
            int sectionMaxY,
            int sectionMaxZ,
            CallbackInfo callbackInfo
    ) {
        RenderObservationHooks.sectionRangeDirty(
                (ClientLevel) (Object) this,
                sectionMinX,
                sectionMinY,
                sectionMinZ,
                sectionMaxX,
                sectionMaxY,
                sectionMaxZ
        );
    }
}
