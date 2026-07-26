package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.core.SectionPos;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.integration.authority.McAuthorityEventType;
import top.ceroxe.mcvulkanrt.integration.authority.McAuthorityObservers;

/** Raw Storage add hints and accepted emptiness boundaries; G3 must reconcile final state. */
@Mixin(targets = "net.minecraft.client.multiplayer.ClientChunkCache$Storage")
abstract class ClientChunkCacheStorageMixin {
    @Inject(method = "onChunkAdded", at = @At("RETURN"))
    private void mcvulkanrt$afterChunkAdded(LevelChunk chunk, CallbackInfo callback) {
        // updateViewRadius replays this callback while populating a replacement Storage. Naming
        // it a hint is deliberate: only G3 may reconcile it against the published final Storage.
        emit(McAuthorityEventType.CHUNK_ADD_HINT, chunk.getPos().pack(), 0L, 0L);
    }

    @Inject(
            method = "onSectionEmptinessChanged",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/core/SectionPos;asLong(III)J")
    )
    private void mcvulkanrt$onAcceptedSectionEmptiness(
            int sectionX,
            int sectionY,
            int sectionZ,
            boolean empty,
            CallbackInfo callback
    ) {
        emit(
                McAuthorityEventType.SECTION_EMPTINESS_HINT,
                SectionPos.asLong(sectionX, sectionY, sectionZ),
                empty ? 1L : 0L,
                0L
        );
    }

    private static void emit(McAuthorityEventType type, long subject, long secondary, long payload0) {
        McAuthorityObservers.emit(
                type, 0, subject, secondary, payload0,
                McAuthorityObservers.UNUSED, McAuthorityObservers.UNUSED,
                McAuthorityObservers.UNUSED, McAuthorityObservers.UNUSED,
                McAuthorityObservers.UNUSED
        );
    }
}
