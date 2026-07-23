package top.ceroxe.mcvulkanrt.bridge;

import top.ceroxe.mcvulkanrt.renderer.scene.ChunkKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;

import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Immutable visibility facts shared by the raster observer and terrain source
 * admission. This owner deliberately has no Minecraft render objects, queues,
 * or renderer port: it only publishes the last authoritative frustum snapshot.
 */
final class MinecraftVisibilityState {
    private final AtomicReference<ExtractionTarget> target =
            new AtomicReference<>(ExtractionTarget.empty());
    private final AtomicReference<Set<ChunkKey>> chunkColumns = new AtomicReference<>(Set.of());

    ExtractionTarget target() {
        return target.get();
    }

    Set<SectionKey> replaceTarget(ExtractionTarget next) {
        return target.getAndSet(Objects.requireNonNull(next, "next")).keys();
    }

    void publishChunkColumns(Set<ChunkKey> next) {
        chunkColumns.set(Set.copyOf(Objects.requireNonNull(next, "next")));
    }

    Set<ChunkKey> chunkColumns() {
        return chunkColumns.get();
    }

    void reset() {
        target.set(ExtractionTarget.empty());
        chunkColumns.set(Set.of());
    }
}
