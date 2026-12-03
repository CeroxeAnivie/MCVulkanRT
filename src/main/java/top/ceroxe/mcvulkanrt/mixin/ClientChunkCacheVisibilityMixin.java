package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.multiplayer.ClientChunkCache;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientChunkCache.class)
abstract class ClientChunkCacheVisibilityMixin {
    @Inject(method = "updateViewRadius", at = @At(value = "FIELD", opcode = Opcodes.PUTFIELD,
            target = "Lnet/minecraft/client/multiplayer/ClientChunkCache;storage:Lnet/minecraft/client/multiplayer/ClientChunkCache$Storage;",
            shift = At.Shift.AFTER))
    private void mcvulkanrt$publishRetainedNonEmptySections(int radius, CallbackInfo ci) {
        var cache = (ClientChunkCache) (Object) this;
        // Resizing republishes loaded columns and their empty sections, but drops pending
        // empty-to-occupied deltas from the old storage. The live occlusion graph retains
        // its previous empty set, so it needs both halves of the new snapshot.
        var occupied = cache.removedEmptySections();
        for (var columns = cache.addedLoadedChunks().iterator(); columns.hasNext(); ) {
            long column = columns.nextLong();
            int x = ChunkPos.getX(column), z = ChunkPos.getZ(column);
            var chunk = cache.getChunk(x, z, ChunkStatus.FULL, false);
            if (chunk == null) continue;
            var sections = chunk.getSections();
            for (int i = 0; i < sections.length; i++) {
                if (!sections[i].hasOnlyAir()) {
                    occupied.add(SectionPos.asLong(x, chunk.getSectionYFromSectionIndex(i), z));
                }
            }
        }
    }
}
