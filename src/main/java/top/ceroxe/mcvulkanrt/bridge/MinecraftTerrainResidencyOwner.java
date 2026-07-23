package top.ceroxe.mcvulkanrt.bridge;

import top.ceroxe.mcvulkanrt.renderer.RendererSceneObservationPort;
import top.ceroxe.mcvulkanrt.renderer.scene.ChunkKey;
import top.ceroxe.mcvulkanrt.renderer.scene.ChunkSnapshot;
import top.ceroxe.mcvulkanrt.renderer.scene.RendererWorldInvalidation;
import top.ceroxe.mcvulkanrt.renderer.scene.RendererWorldPublication;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionVoxelSnapshot;
import top.ceroxe.mcvulkanrt.renderer.scene.TerrainResidencySnapshot;

import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Sole bridge owner of Minecraft terrain lifetime and its renderer publication.
 *
 * <p>Packet callbacks, non-generating cache probes and camera-window changes
 * are merely evidence producers. None receives the mutable coordinator. This
 * owner enforces the critical ordering rules: a discovered chunk becomes
 * loaded before its geometry is installed; a dropped chunk retires geometry
 * before its membership publication; and a changed window is published before
 * the caller can advance source admission.</p>
 */
final class MinecraftTerrainResidencyOwner {
    private final TerrainResidencyCoordinator residency = new TerrainResidencyCoordinator();
    private final MinecraftWorldPublicationCoordinator publications = new MinecraftWorldPublicationCoordinator();
    private final Consumer<Set<ChunkKey>> sourceRetirement;
    private final Runnable sourceReset;
    private volatile TerrainResidencySnapshot preparedSnapshot = TerrainResidencySnapshot.empty();
    private volatile TerrainResidencySnapshot publishedSnapshot = TerrainResidencySnapshot.empty();

    MinecraftTerrainResidencyOwner(
            Consumer<Set<ChunkKey>> sourceRetirement,
            Runnable sourceReset
    ) {
        this.sourceRetirement = Objects.requireNonNull(sourceRetirement, "sourceRetirement");
        this.sourceReset = Objects.requireNonNull(sourceReset, "sourceReset");
    }

    void resetWorld(RendererSceneObservationPort target) {
        synchronized (this) {
            sourceReset.run();
            residency.clear();
            preparedSnapshot = TerrainResidencySnapshot.empty();
            publishedSnapshot = TerrainResidencySnapshot.empty();
            publications.resetWorld();
        }
        publishPrepared(Objects.requireNonNull(target, "target"));
    }

    TerrainResidencySnapshot snapshot() {
        return publishedSnapshot;
    }

    Set<ChunkKey> nextTruthProbeColumns(ChunkKey cameraChunk, int radius) {
        return residency.nextTruthProbeColumns(
                Objects.requireNonNull(cameraChunk, "cameraChunk"),
                radius
        );
    }

    synchronized LoadedObservation observeLoadedChunk(
            ChunkKey chunkKey,
            Set<SectionKey> geometrySections
    ) {
        Objects.requireNonNull(chunkKey, "chunkKey");
        Objects.requireNonNull(geometrySections, "geometrySections");
        boolean newlyLoaded = residency.loaded(chunkKey);
        boolean geometryChanged = residency.replaceChunkGeometry(chunkKey, geometrySections);
        return new LoadedObservation(newlyLoaded, geometryChanged);
    }

    synchronized void updateSectionGeometry(SectionKey key, boolean ownsGeometry) {
        residency.updateSectionGeometry(Objects.requireNonNull(key, "key"), ownsGeometry);
    }

    /**
     * Commits all source facts completed at one bridge frame boundary through
     * one world-publication drain. Neither lane can remain implicitly queued
     * until an unrelated future callback happens to publish it.
     */
    void publishSceneUpdate(
            List<ChunkSnapshot> foregroundChunks,
            Iterable<SectionVoxelSnapshot> blockMutationSnapshots,
            RendererSceneObservationPort target
    ) {
        synchronized (this) {
            synchronizeResidency();
            publications.queueForegroundChunks(Objects.requireNonNull(foregroundChunks, "foregroundChunks"));
            publications.queueBlockMutationSnapshots(
                    Objects.requireNonNull(blockMutationSnapshots, "blockMutationSnapshots")
            );
        }
        publishPrepared(Objects.requireNonNull(target, "target"));
    }

    void publishInvalidation(
            RendererWorldInvalidation invalidation,
            RendererSceneObservationPort target
    ) {
        synchronized (this) {
            synchronizeResidency();
            publications.queueInvalidation(Objects.requireNonNull(invalidation, "invalidation"));
        }
        publishPrepared(Objects.requireNonNull(target, "target"));
    }

    Publication refreshWindowAndPublish(
            ChunkKey cameraChunk,
            int radius,
            RendererSceneObservationPort target
    ) {
        TerrainResidencyCoordinator.Publication publication;
        synchronized (this) {
            publication = residency.refresh(
                    Objects.requireNonNull(cameraChunk, "cameraChunk"),
                    radius
            );
            /* Also retries preparation after a source-retirement failure. */
            synchronizeResidency();
        }
        publishPrepared(Objects.requireNonNull(target, "target"));
        return new Publication(publication.snapshot(), publication.changed());
    }

    Publication retireChunkAndPublish(
            ChunkKey chunkKey,
            RendererSceneObservationPort target
    ) {
        ChunkKey checked = Objects.requireNonNull(chunkKey, "chunkKey");
        TerrainResidencyCoordinator.Publication publication;
        synchronized (this) {
            residency.removeChunkGeometry(checked);
            publication = residency.unloadedAndPublish(checked);
            /* Also retries preparation after a source-retirement failure. */
            synchronizeResidency();
        }
        publishPrepared(Objects.requireNonNull(target, "target"));
        return new Publication(publication.snapshot(), publication.changed());
    }

    private void prepareResidency(TerrainResidencySnapshot snapshot) {
        TerrainResidencySnapshot checked = Objects.requireNonNull(snapshot, "snapshot");
        sourceRetirement.accept(checked.retiredChunks());
        publications.observeTerrainResidency(checked);
        preparedSnapshot = checked;
    }

    /** Joins pending geometry truth with source facts before one publication drain. */
    private void synchronizeResidency() {
        TerrainResidencySnapshot current = residency.snapshot();
        if (current.revision() == preparedSnapshot.revision()) {
            return;
        }
        prepareResidency(current);
    }

    private void publishPrepared(RendererSceneObservationPort target) {
        publications.publishPending(target, accepted -> {
            synchronized (this) {
                TerrainResidencySnapshot acceptedResidency = accepted.terrainResidency();
                if (acceptedResidency.revision() > preparedSnapshot.revision()) {
                    throw new IllegalStateException("published residency advanced beyond prepared truth");
                }
                publishedSnapshot = acceptedResidency;
            }
        });
    }

    record LoadedObservation(boolean newlyLoaded, boolean geometryChanged) {
    }

    record Publication(TerrainResidencySnapshot snapshot, boolean changed) {
        Publication {
            Objects.requireNonNull(snapshot, "snapshot");
        }
    }
}
