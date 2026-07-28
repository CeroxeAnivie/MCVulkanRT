package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.integration.authority.McAuthorityEventType;
import top.ceroxe.mcvulkanrt.integration.authority.McAuthorityObservers;
import top.ceroxe.mcvulkanrt.integration.actor.MinecraftActorRenderStateAdapter;

/** Commit-boundary and successful transient world-event observations. */
@Mixin(ClientLevel.class)
abstract class ClientLevelMixin {
    private static final int FLAG_GLOBAL_EVENT = 1;

    @Inject(method = "update", at = @At("RETURN"))
    private void mcvulkanrt$afterLightCommitBoundary(CallbackInfo callback) {
        emit(McAuthorityEventType.LIGHT_COMMIT_BOUNDARY, 0, 0L, 0L, 0L);
    }

    @Inject(method = "tickNonPassenger", at = @At("RETURN"))
    private void mcvulkanrt$afterEntityTick(Entity entity, CallbackInfo callback) {
        MinecraftActorRenderStateAdapter.captureTick(entity);
    }

    @Inject(method = "tickPassenger", at = @At("RETURN"))
    private void mcvulkanrt$afterPassengerTick(Entity vehicle, Entity entity, CallbackInfo callback) {
        MinecraftActorRenderStateAdapter.captureTick(entity);
    }

    @Inject(method = "destroyBlockProgress", at = @At("RETURN"))
    private void mcvulkanrt$afterBlockBreaking(int id, BlockPos pos, int progress, CallbackInfo callback) {
        // The call itself is authoritative; an out-of-range removal may intentionally be a no-op.
        // G11 must reconcile this command against the breaking overlay owner.
        emit(McAuthorityEventType.BLOCK_BREAKING_COMMAND, 0, id, pos.asLong(), progress);
    }

    @Inject(method = "globalLevelEvent", at = @At("RETURN"))
    private void mcvulkanrt$afterGlobalLevelEvent(int type, BlockPos pos, int data, CallbackInfo callback) {
        emit(McAuthorityEventType.LEVEL_EVENT, FLAG_GLOBAL_EVENT, pos.asLong(), type, data);
    }

    @Inject(method = "levelEvent", at = @At("RETURN"))
    private void mcvulkanrt$afterLevelEvent(
            Entity source,
            int type,
            BlockPos pos,
            int data,
            CallbackInfo callback
    ) {
        emit(McAuthorityEventType.LEVEL_EVENT, 0, pos.asLong(), type, data,
                source == null ? -1L : source.getId());
    }

    private static void emit(McAuthorityEventType type, int flags, long subject, long secondary, long payload0) {
        emit(type, flags, subject, secondary, payload0, McAuthorityObservers.UNUSED);
    }

    private static void emit(
            McAuthorityEventType type,
            int flags,
            long subject,
            long secondary,
            long payload0,
            long payload1
    ) {
        McAuthorityObservers.emit(
                type, flags, subject, secondary, payload0, payload1,
                McAuthorityObservers.UNUSED, McAuthorityObservers.UNUSED,
                McAuthorityObservers.UNUSED, McAuthorityObservers.UNUSED
        );
    }
}
