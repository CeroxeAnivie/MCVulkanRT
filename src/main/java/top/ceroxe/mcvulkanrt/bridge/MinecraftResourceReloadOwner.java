package top.ceroxe.mcvulkanrt.bridge;

import top.ceroxe.mcvulkanrt.renderer.scene.ChunkKey;

import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;

/**
 * Owns the resource-generation boundary between Minecraft assets and immutable terrain sources.
 *
 * <p>A successful reload invalidates source payloads, not world membership. Existing RT geometry
 * therefore remains visible until replacement snapshots arrive. Every currently resident chunk is
 * looked up through Minecraft's non-generating cache API and queued for exact replacement; a
 * temporarily absent chunk remains pending instead of being acknowledged as empty geometry.</p>
 */
final class MinecraftResourceReloadOwner<T> {
    private final MinecraftSourceAdmissionOwner<T> sourceAdmission;
    private final MinecraftChunkAdmissionOwner<T> chunkAdmission;
    private final LinkedHashSet<ChunkKey> pendingResidentChunks = new LinkedHashSet<>();

    MinecraftResourceReloadOwner(
            MinecraftSourceAdmissionOwner<T> sourceAdmission,
            MinecraftChunkAdmissionOwner<T> chunkAdmission
    ) {
        this.sourceAdmission = Objects.requireNonNull(sourceAdmission, "sourceAdmission");
        this.chunkAdmission = Objects.requireNonNull(chunkAdmission, "chunkAdmission");
    }

    synchronized ReloadResult apply(
            MinecraftWorldLifecycleOwner.ResourceReloadCommit commit,
            Set<ChunkKey> residentChunks,
            ResidentChunkLookup<T> lookup
    ) {
        Objects.requireNonNull(commit, "commit");
        Set<ChunkKey> resident = Set.copyOf(Objects.requireNonNull(residentChunks, "residentChunks"));
        ResidentChunkLookup<T> checkedLookup = Objects.requireNonNull(lookup, "lookup");

        MinecraftSourceAdmissionOwner.ResourceInvalidation invalidation = null;
        if (commit.applied()) {
            invalidation = sourceAdmission.invalidateResourceGeneration();
            pendingResidentChunks.clear();
            pendingResidentChunks.addAll(resident);
        } else {
            // A chunk leaving the authoritative resident window cannot retain reload work.
            pendingResidentChunks.retainAll(resident);
        }

        int queued = 0;
        int unavailable = 0;
        int lookupFailures = 0;
        for (ChunkKey key : Set.copyOf(pendingResidentChunks)) {
            T chunk;
            try {
                chunk = checkedLookup.findLoaded(key);
            } catch (RuntimeException | LinkageError failure) {
                lookupFailures++;
                continue;
            }
            if (chunk == null) {
                unavailable++;
                continue;
            }
            chunkAdmission.admit(key, chunk, true, TerrainIngressSource.RESOURCE_RELOAD);
            pendingResidentChunks.remove(key);
            queued++;
        }
        return new ReloadResult(
                commit.applied(),
                commit.resourceEpoch(),
                queued,
                unavailable,
                lookupFailures,
                pendingResidentChunks.size(),
                invalidation
        );
    }

    synchronized void reset() {
        pendingResidentChunks.clear();
    }

    synchronized int pendingResidentChunks() {
        return pendingResidentChunks.size();
    }

    @FunctionalInterface
    interface ResidentChunkLookup<T> {
        /** Returns only an already-loaded chunk; implementations must never generate or synchronously load one. */
        T findLoaded(ChunkKey key);
    }

    record ReloadResult(
            boolean committed,
            long resourceEpoch,
            int queuedChunks,
            int unavailableChunks,
            int lookupFailures,
            int pendingChunks,
            MinecraftSourceAdmissionOwner.ResourceInvalidation invalidation
    ) {
        ReloadResult {
            if (resourceEpoch <= 0L || queuedChunks < 0 || unavailableChunks < 0
                    || lookupFailures < 0 || pendingChunks < 0
                    || committed != (invalidation != null)) {
                throw new IllegalArgumentException("resource reload result is inconsistent");
            }
        }
    }
}
