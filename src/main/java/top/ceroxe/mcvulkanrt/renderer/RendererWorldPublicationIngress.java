package top.ceroxe.mcvulkanrt.renderer;

import jdk.jfr.Category;
import jdk.jfr.Event;
import jdk.jfr.Label;
import jdk.jfr.Name;
import jdk.jfr.StackTrace;
import top.ceroxe.mcvulkanrt.renderer.scene.ChunkSnapshot;
import top.ceroxe.mcvulkanrt.renderer.scene.RendererWorldPublication;
import top.ceroxe.mcvulkanrt.renderer.scene.RendererWorldInvalidation;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;

import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;

/**
 * Applies the only versioned host-world contract to renderer-owned state.
 *
 * <p>This owner deliberately contains no Minecraft types or callbacks. A
 * world epoch change resets all renderer state before accepting any source;
 * an older epoch or a repeated sequence has no side effect. This makes late
 * compiler completions harmless rather than a route to resurrect retired
 * chunks or overwrite a newer block mutation.</p>
 */
final class RendererWorldPublicationIngress {
    private final RendererSceneIngress sceneIngress;
    private final RendererObservationController observations;
    private final RendererWorldPublicationOrder order = new RendererWorldPublicationOrder();

    RendererWorldPublicationIngress(
            RendererSceneIngress sceneIngress,
            RendererObservationController observations
    ) {
        this.sceneIngress = Objects.requireNonNull(sceneIngress, "sceneIngress");
        this.observations = Objects.requireNonNull(observations, "observations");
    }

    synchronized Acceptance accept(RendererWorldPublication publication) {
        RendererWorldPublication checked = Objects.requireNonNull(publication, "publication");
        RendererWorldPublicationOrder.Decision decision = order.classify(checked);
        if (decision == RendererWorldPublicationOrder.Decision.STALE_WORLD) {
            record(checked, decision);
            return Acceptance.STALE_WORLD;
        }
        if (decision == RendererWorldPublicationOrder.Decision.STALE_PUBLICATION) {
            record(checked, decision);
            return Acceptance.STALE_PUBLICATION;
        }
        if (decision == RendererWorldPublicationOrder.Decision.NEW_WORLD) {
            observations.onWorldChanged();
            sceneIngress.resetTerrainResidency();
        }

        /* Foreground coordinator is the sole renderer-side terrain-residency writer. */
        observations.onTerrainResidency(checked.terrainResidency());
        for (RendererWorldInvalidation invalidation : checked.invalidations()) {
            applyInvalidation(invalidation, checked);
        }
        if (!checked.foregroundChunkSnapshots().isEmpty()) {
            Set<SectionKey> requested = new LinkedHashSet<>();
            for (ChunkSnapshot snapshot : checked.foregroundChunkSnapshots()) {
                for (var section : snapshot.sections()) {
                    requested.add(section.key());
                }
            }
            sceneIngress.onForegroundSectionSnapshotReplacements(
                    checked.foregroundChunkSnapshots(),
                    Set.copyOf(requested)
            );
        }
        for (var snapshot : checked.blockMutationSnapshots()) {
            sceneIngress.onBlockMutationSectionSnapshot(snapshot);
        }
        order.commit(checked, decision);
        record(checked, decision);
        return Acceptance.ACCEPTED;
    }

    private void applyInvalidation(
            RendererWorldInvalidation invalidation,
            RendererWorldPublication publication
    ) {
        switch (invalidation.kind()) {
            case SECTION_DIRTY_WITH_NEIGHBORS -> sceneIngress.onSectionDirtyWithNeighbors(
                    invalidation.minX(), invalidation.minY(), invalidation.minZ()
            );
            case SECTION_RANGE_DIRTY -> sceneIngress.onResidentRenderDirtySections(
                    clippedRange(invalidation, publication)
            );
            case BLOCK_MUTATION -> sceneIngress.onBlockMutation(
                    invalidation.minX(), invalidation.minY(), invalidation.minZ(), invalidation.changed()
            );
            case CHUNK_PACKET_REPLACEMENT -> sceneIngress.onChunkPacketReplacement(
                    invalidation.minX(), invalidation.minZ()
            );
        }
    }

    private static Set<SectionKey> clippedRange(
            RendererWorldInvalidation invalidation,
            RendererWorldPublication publication
    ) {
        Set<SectionKey> result = new LinkedHashSet<>();
        for (SectionKey key : publication.terrainResidency().geometrySections()) {
            if (key.x() >= invalidation.minX() && key.x() <= invalidation.maxX()
                    && key.y() >= invalidation.minY() && key.y() <= invalidation.maxY()
                    && key.z() >= invalidation.minZ() && key.z() <= invalidation.maxZ()) {
                result.add(key);
            }
        }
        return Set.copyOf(result);
    }

    synchronized void reset() {
        order.reset();
        sceneIngress.resetTerrainResidency();
    }

    private static void record(
            RendererWorldPublication publication,
            RendererWorldPublicationOrder.Decision decision
    ) {
        WorldPublicationEvent event = new WorldPublicationEvent();
        if (!event.isEnabled()) {
            return;
        }
        event.worldEpoch = publication.worldEpoch();
        event.publicationSequence = publication.publicationSequence();
        event.residencyRevision = publication.terrainResidency().revision();
        event.residentChunkCount = publication.terrainResidency().residentChunks().size();
        event.geometrySectionCount = publication.terrainResidency().geometrySections().size();
        event.foregroundChunkSnapshotCount = publication.foregroundChunkSnapshots().size();
        event.blockMutationSnapshotCount = publication.blockMutationSnapshots().size();
        event.invalidationCount = publication.invalidations().size();
        event.outcome = decision.ordinal();
        event.commit();
    }

    @Name("top.ceroxe.mcvulkanrt.WorldPublication")
    @Label("Renderer World Publication")
    @Category({"MCVulkanRT", "Bridge", "Causality"})
    @StackTrace(false)
    static final class WorldPublicationEvent extends Event {
        long worldEpoch;
        long publicationSequence;
        long residencyRevision;
        int residentChunkCount;
        int geometrySectionCount;
        int foregroundChunkSnapshotCount;
        int blockMutationSnapshotCount;
        int invalidationCount;
        int outcome;
    }

    enum Acceptance {
        ACCEPTED,
        STALE_WORLD,
        STALE_PUBLICATION
    }
}
