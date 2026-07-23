package top.ceroxe.mcvulkanrt.bridge;

import top.ceroxe.mcvulkanrt.renderer.RendererSceneObservationPort;
import top.ceroxe.mcvulkanrt.renderer.scene.ChunkKey;
import top.ceroxe.mcvulkanrt.renderer.scene.ChunkSnapshot;
import top.ceroxe.mcvulkanrt.renderer.scene.RendererWorldPublication;
import top.ceroxe.mcvulkanrt.renderer.scene.RendererWorldInvalidation;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionVoxelSnapshot;
import top.ceroxe.mcvulkanrt.renderer.scene.TerrainResidencySnapshot;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * Sole bridge owner that turns independent Minecraft callbacks into ordered
 * renderer-world publications.
 *
 * <p>It owns no Minecraft object, worker, or GPU resource. Cache membership is
 * first made authoritative by {@link TerrainResidencySnapshot}; compiler and
 * mutation snapshots are then admitted only while their chunk remains a
 * member. This is intentional: an asynchronous CompileTask that finishes after
 * a chunk left the client cache is stale evidence, not a request to revive its
 * old mesh or materials.</p>
 */
final class MinecraftWorldPublicationCoordinator {
    private long worldEpoch = 1L;
    private long nextPublicationSequence;
    private TerrainResidencySnapshot residency = TerrainResidencySnapshot.empty();
    private final LinkedHashMap<ChunkKey, ChunkSnapshot> pendingForegroundChunks = new LinkedHashMap<>();
    private final LinkedHashMap<SectionKey, SectionVoxelSnapshot> pendingBlockMutations = new LinkedHashMap<>();
    private final List<RendererWorldInvalidation> pendingInvalidations = new ArrayList<>();
    private boolean residencyPending = true;
    private RendererWorldPublication inFlightPublication;
    private boolean republishRequested;

    synchronized void resetWorld() {
        boolean publicationWasInFlight = inFlightPublication != null;
        worldEpoch = Math.incrementExact(worldEpoch);
        nextPublicationSequence = 0L;
        residency = TerrainResidencySnapshot.empty();
        pendingForegroundChunks.clear();
        pendingBlockMutations.clear();
        pendingInvalidations.clear();
        residencyPending = true;
        /*
         * An apply call is an external side effect and cannot be cancelled by
         * clearing our reference to it. Keep its lease until that call returns;
         * the epoch check will reject its acknowledgement, then the same single
         * publisher drains the new world's reset publication. This prevents two
         * world epochs from entering the renderer concurrently.
         */
        republishRequested = publicationWasInFlight;
    }

    synchronized void observeTerrainResidency(TerrainResidencySnapshot snapshot) {
        TerrainResidencySnapshot checked = Objects.requireNonNull(snapshot, "snapshot");
        if (checked.revision() < residency.revision()) {
            return;
        }
        if (checked.revision() == residency.revision()) {
            if (!checked.equals(residency)) {
                throw new IllegalStateException("terrain residency revision collision: " + checked.revision());
            }
            return;
        }
        residency = checked;
        pendingForegroundChunks.entrySet().removeIf(entry -> !isResident(entry.getKey()));
        pendingBlockMutations.entrySet().removeIf(entry -> !isResident(entry.getKey().chunkKey()));
        pendingInvalidations.removeIf(invalidation -> !touchesResident(invalidation));
        residencyPending = true;
    }

    synchronized void queueForegroundChunks(List<ChunkSnapshot> snapshots) {
        Objects.requireNonNull(snapshots, "snapshots");
        for (ChunkSnapshot snapshot : snapshots) {
            ChunkSnapshot checked = Objects.requireNonNull(snapshot, "foreground chunk snapshot");
            if (isResident(checked.chunkKey())) {
                pendingForegroundChunks.put(checked.chunkKey(), checked);
            }
        }
    }

    synchronized void queueBlockMutationSnapshots(Iterable<SectionVoxelSnapshot> snapshots) {
        Objects.requireNonNull(snapshots, "snapshots");
        for (SectionVoxelSnapshot snapshot : snapshots) {
            SectionVoxelSnapshot checked = Objects.requireNonNull(snapshot, "block mutation snapshot");
            if (isResident(checked.key().chunkKey())) {
                pendingBlockMutations.put(checked.key(), checked);
            }
        }
    }

    synchronized void queueInvalidation(RendererWorldInvalidation invalidation) {
        RendererWorldInvalidation checked = Objects.requireNonNull(invalidation, "invalidation");
        if (touchesResident(checked)) {
            pendingInvalidations.add(checked);
        }
    }

    RendererWorldPublication publishPending(RendererSceneObservationPort target) {
        return publishPending(target, ignored -> { });
    }

    RendererWorldPublication publishPending(
            RendererSceneObservationPort target,
            Consumer<RendererWorldPublication> acceptedObserver
    ) {
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(acceptedObserver, "acceptedObserver");
        RendererWorldPublication lastAccepted = null;
        boolean continuePublishing;
        do {
            RendererWorldPublication publication;
            synchronized (this) {
                if (inFlightPublication != null) {
                    republishRequested = true;
                    return null;
                }
                publication = snapshotPending();
                if (publication == null) {
                    return lastAccepted;
                }
                inFlightPublication = publication;
                republishRequested = false;
            }
            boolean applied = false;
            boolean acknowledged = false;
            try {
                target.onWorldPublication(publication);
                applied = true;
            } finally {
                synchronized (this) {
                    if (inFlightPublication == publication) {
                        inFlightPublication = null;
                    }
                    if (applied && acknowledge(publication)) {
                        lastAccepted = publication;
                        acknowledged = true;
                    }
                    continuePublishing = applied && republishRequested;
                }
                if (acknowledged) {
                    /*
                     * Report each accepted step before a requested successor is
                     * attempted. If that successor fails, the owner must still
                     * know exactly which residency the renderer already accepted.
                     */
                    acceptedObserver.accept(publication);
                }
            }
        } while (continuePublishing);
        return lastAccepted;
    }

    /**
     * Pure publication boundary for deterministic bridge tests. A caller can
     * inspect the immutable value without constructing Minecraft, Vulkan, or a
     * renderer instance. Production immediately forwards the same value to the
     * narrow scene port through {@link #publishPending(RendererSceneObservationPort)}.
     */
    synchronized RendererWorldPublication drainPending() {
        if (inFlightPublication != null) {
            throw new IllegalStateException("cannot drain while a renderer publication is in flight");
        }
        RendererWorldPublication publication = snapshotPending();
        if (publication != null) {
            acknowledge(publication);
        }
        return publication;
    }

    /** Captures pending facts without retiring them before the consumer succeeds. */
    private RendererWorldPublication snapshotPending() {
        if (!residencyPending && pendingForegroundChunks.isEmpty() && pendingBlockMutations.isEmpty()
                && pendingInvalidations.isEmpty()) {
            return null;
        }
        return new RendererWorldPublication(
                worldEpoch,
                nextPublicationSequence,
                residency,
                List.copyOf(pendingForegroundChunks.values()),
                List.copyOf(pendingBlockMutations.values()),
                List.copyOf(pendingInvalidations)
        );
    }

    /**
     * Retires exactly the facts accepted by the consumer. Reentrant callbacks
     * may replace a keyed fact or append a new invalidation while the target is
     * applying this publication; those newer facts must remain pending.
     */
    private boolean acknowledge(RendererWorldPublication publication) {
        if (publication.worldEpoch() != worldEpoch
                || publication.publicationSequence() != nextPublicationSequence) {
            return false;
        }
        for (ChunkSnapshot snapshot : publication.foregroundChunkSnapshots()) {
            pendingForegroundChunks.remove(snapshot.chunkKey(), snapshot);
        }
        for (SectionVoxelSnapshot snapshot : publication.blockMutationSnapshots()) {
            pendingBlockMutations.remove(snapshot.key(), snapshot);
        }
        int acknowledgedInvalidations = publication.invalidations().size();
        for (int index = 0; index < acknowledgedInvalidations; index++) {
            if (pendingInvalidations.isEmpty()
                    || !pendingInvalidations.getFirst().equals(publication.invalidations().get(index))) {
                break;
            }
            pendingInvalidations.removeFirst();
        }
        if (residency.equals(publication.terrainResidency())) {
            residencyPending = false;
        }
        nextPublicationSequence = Math.incrementExact(nextPublicationSequence);
        return true;
    }

    synchronized Snapshot snapshot() {
        return new Snapshot(
                worldEpoch,
                nextPublicationSequence,
                residency.revision(),
                residency.residentChunks().size(),
                pendingForegroundChunks.size(),
                pendingBlockMutations.size(),
                pendingInvalidations.size(),
                residencyPending,
                inFlightPublication != null,
                republishRequested
        );
    }

    private boolean isResident(ChunkKey chunkKey) {
        return residency.residentChunks().contains(chunkKey);
    }

    private static ChunkKey invalidationChunk(RendererWorldInvalidation invalidation) {
        return switch (invalidation.kind()) {
            case BLOCK_MUTATION -> new ChunkKey(
                    Math.floorDiv(invalidation.minX(), SectionVoxelSnapshot.SECTION_SIZE),
                    Math.floorDiv(invalidation.minZ(), SectionVoxelSnapshot.SECTION_SIZE)
            );
            case SECTION_DIRTY_WITH_NEIGHBORS, SECTION_RANGE_DIRTY, CHUNK_PACKET_REPLACEMENT ->
                    new ChunkKey(invalidation.minX(), invalidation.minZ());
        };
    }

    private boolean touchesResident(RendererWorldInvalidation invalidation) {
        if (invalidation.kind() != RendererWorldInvalidation.Kind.SECTION_RANGE_DIRTY) {
            return isResident(invalidationChunk(invalidation));
        }
        for (ChunkKey chunk : residency.residentChunks()) {
            if (chunk.x() >= invalidation.minX() && chunk.x() <= invalidation.maxX()
                    && chunk.z() >= invalidation.minZ() && chunk.z() <= invalidation.maxZ()) {
                return true;
            }
        }
        return false;
    }

    record Snapshot(
            long worldEpoch,
            long nextPublicationSequence,
            long terrainResidencyRevision,
            int residentChunks,
            int pendingForegroundChunks,
            int pendingBlockMutations,
            int pendingInvalidations,
            boolean residencyPending,
            boolean publicationInFlight,
            boolean republishRequested
    ) {
    }
}
