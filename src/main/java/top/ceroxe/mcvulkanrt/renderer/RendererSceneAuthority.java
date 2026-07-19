package top.ceroxe.mcvulkanrt.renderer;

import top.ceroxe.mcvulkanrt.renderer.presentation.RtStableSceneCoverage;
import top.ceroxe.mcvulkanrt.renderer.scene.SceneDatabase;
import top.ceroxe.mcvulkanrt.renderer.scene.PackedSectionMembership;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
import top.ceroxe.mcvulkanrt.renderer.scene.TerrainResidencySnapshot;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Owns direction-independent RT scene membership below RendererCore orchestration.
 *
 * <p>Minecraft visibility, resident chunk lifetime, and renderer source readiness
 * are distinct authorities. This component combines them in one transaction and
 * exposes only the resulting stable-coverage decision. RendererCore remains the
 * lifecycle coordinator and never mutates the three authority inputs separately.</p>
 */
final class RendererSceneAuthority {
    private final SceneDatabase sceneDatabase;
    private final RtStableSceneCoverage stableCoverage = new RtStableSceneCoverage();
    private TerrainResidencySnapshot terrainResidency = TerrainResidencySnapshot.empty();
    private boolean terrainResidencyInitialized;
    private long publishedTerrainResidencyRevision = Long.MIN_VALUE;

    RendererSceneAuthority(SceneDatabase sceneDatabase) {
        this.sceneDatabase = Objects.requireNonNull(sceneDatabase, "sceneDatabase");
    }

    synchronized RtStableSceneCoverage.Decision observe(
            boolean replacementCommitted,
            RendererFrameState frameState,
            PackedSectionMembership liveGeometrySections,
            long nowNanos
    ) {
        Objects.requireNonNull(frameState, "frameState");
        Objects.requireNonNull(liveGeometrySections, "liveGeometrySections");
        boolean consumesTerrainResidency = replacementCommitted && frameState.valid();
        /*
         * Source readiness is only needed when a new residency generation can
         * change persistent ownership. Resolving the full resident source set
         * for an unchanged revision made every raster callback proportional to
         * the 32-chunk authority even though RtStableSceneCoverage immediately
         * returned a hold decision.
         */
        boolean enteredSectionSourcesComplete = !consumesTerrainResidency
                || !hasUnpublishedTerrainResidency()
                || terrainResidency.enteredSections().isEmpty()
                || sceneDatabase.hasResidentSectionSources(terrainResidency.enteredSections());
        RtStableSceneCoverage.Decision decision = stableCoverage.observe(
                replacementCommitted,
                frameState,
                liveGeometrySections,
                terrainResidency,
                enteredSectionSourcesComplete,
                nowNanos
        );
        if (consumesTerrainResidency) {
            publishedTerrainResidencyRevision = terrainResidency.revision();
        }
        return decision;
    }

    synchronized RtStableSceneCoverage.Decision observe(
            boolean replacementCommitted,
            RendererFrameState frameState,
            List<SectionKey> liveGeometrySections,
            long nowNanos
    ) {
        return observe(
                replacementCommitted,
                frameState,
                PackedSectionMembership.canonicalDistinct(liveGeometrySections),
                nowNanos
        );
    }

    synchronized boolean applyTerrainResidency(TerrainResidencySnapshot next) {
        Objects.requireNonNull(next, "next");
        if (terrainResidencyInitialized && next.revision() < terrainResidency.revision()) {
            return false;
        }
        if (terrainResidencyInitialized && next.revision() == terrainResidency.revision()) {
            if (!next.equals(terrainResidency)) {
                throw new IllegalStateException("terrain residency revision collision: " + next.revision());
            }
            return false;
        }
        terrainResidency = next;
        terrainResidencyInitialized = true;
        return true;
    }

    synchronized void reset() {
        stableCoverage.reset();
        terrainResidency = TerrainResidencySnapshot.empty();
        terrainResidencyInitialized = false;
        publishedTerrainResidencyRevision = Long.MIN_VALUE;
    }

    synchronized boolean hasUnpublishedTerrainResidency() {
        return terrainResidencyInitialized
                && terrainResidency.revision() != publishedTerrainResidencyRevision;
    }

    /**
     * Selects the drawable subset belonging to the same authority publication.
     *
     * <p>Before takeover, Minecraft raster visibility and drawable readiness
     * are one coherent observation. After takeover, persistent RT coverage is
     * direction-independent and the old raster list is no longer an ownership
     * source; drawable therefore means the renderer meshes currently available
     * inside that exact stable coverage generation.</p>
     */
    static List<SectionKey> drawableSectionsWithinCoverage(
            boolean replacementCommitted,
            List<SectionKey> coverageSections,
            List<SectionKey> rasterDrawableSections,
            Set<SectionKey> rendererRenderableSections
    ) {
        Objects.requireNonNull(coverageSections, "coverageSections");
        Objects.requireNonNull(rasterDrawableSections, "rasterDrawableSections");
        Objects.requireNonNull(rendererRenderableSections, "rendererRenderableSections");
        if (!replacementCommitted) {
            Set<SectionKey> coverage = Set.copyOf(coverageSections);
            if (!coverage.containsAll(rasterDrawableSections)) {
                throw new IllegalArgumentException("raster drawable sections must belong to bootstrap coverage");
            }
            return List.copyOf(rasterDrawableSections);
        }
        if (coverageSections.isEmpty() || rendererRenderableSections.isEmpty()) {
            return List.of();
        }
        ArrayList<SectionKey> drawable = new ArrayList<>();
        for (SectionKey key : coverageSections) {
            SectionKey sectionKey = Objects.requireNonNull(key, "coverage section");
            if (rendererRenderableSections.contains(sectionKey)) {
                drawable.add(sectionKey);
            }
        }
        return List.copyOf(drawable);
    }

}
