package top.ceroxe.mcvulkanrt.renderer;

import top.ceroxe.mcvulkanrt.renderer.presentation.RtStableSceneCoverage;
import top.ceroxe.mcvulkanrt.renderer.scene.SceneDatabase;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
import top.ceroxe.mcvulkanrt.renderer.scene.TerrainBuildFront;
import top.ceroxe.mcvulkanrt.renderer.scene.TerrainResidencySnapshot;

import java.util.List;
import java.util.Collection;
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
    private TerrainBuildFront terrainBuildFront = TerrainBuildFront.empty();
    private boolean terrainResidencyInitialized;
    private long cachedSourceRevision = Long.MIN_VALUE;
    private long residentChunkMembershipRevision;
    private long cachedResidentChunkMembershipRevision = Long.MIN_VALUE;
    private Set<SectionKey> cachedResidentSources = Set.of();

    RendererSceneAuthority(SceneDatabase sceneDatabase) {
        this.sceneDatabase = Objects.requireNonNull(sceneDatabase, "sceneDatabase");
    }

    synchronized RtStableSceneCoverage.Decision observe(
            boolean replacementCommitted,
            RendererFrameState frameState,
            List<SectionKey> liveGeometrySections,
            long nowNanos
    ) {
        Set<SectionKey> residentSources = residentSourceSections(replacementCommitted);
        Collection<SectionKey> geometryAuthority = replacementCommitted
                ? terrainResidency.geometrySections()
                : Objects.requireNonNull(liveGeometrySections, "liveGeometrySections");
        RtStableSceneCoverage.Decision decision = stableCoverage.observe(
                replacementCommitted,
                Objects.requireNonNull(frameState, "frameState"),
                geometryAuthority,
                residentSources,
                terrainResidency.residentChunks(),
                terrainResidency.revision(),
                nowNanos
        );
        Set<SectionKey> required = decision.publish()
                ? Set.copyOf(decision.coverage())
                : terrainBuildFront.requiredSections();
        TerrainBuildFront candidate = TerrainBuildFront.derive(
                terrainBuildFront.generation() + 1L,
                required,
                residentSources
        );
        if (!terrainBuildFront.sameContent(candidate)) {
            terrainBuildFront = candidate;
        }
        return decision;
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
        boolean sequential = terrainResidencyInitialized
                && next.revision() == terrainResidency.revision() + 1L;
        if (!terrainResidencyInitialized || !sequential || next.hasChunkMembershipDelta()) {
            residentChunkMembershipRevision++;
        }
        terrainResidency = next;
        terrainResidencyInitialized = true;
        return true;
    }

    synchronized void reset() {
        stableCoverage.reset();
        terrainResidency = TerrainResidencySnapshot.empty();
        terrainBuildFront = TerrainBuildFront.empty();
        terrainResidencyInitialized = false;
        cachedSourceRevision = Long.MIN_VALUE;
        residentChunkMembershipRevision = 0L;
        cachedResidentChunkMembershipRevision = Long.MIN_VALUE;
        cachedResidentSources = Set.of();
    }

    synchronized TerrainBuildFront terrainBuildFront() {
        return terrainBuildFront;
    }

    private Set<SectionKey> residentSourceSections(boolean replacementCommitted) {
        if (!replacementCommitted) {
            return Set.of();
        }
        long sourceRevision = sceneDatabase.residentSectionSourceRevision();
        if (cachedSourceRevision == sourceRevision
                && cachedResidentChunkMembershipRevision == residentChunkMembershipRevision) {
            return cachedResidentSources;
        }
        cachedResidentSources = sceneDatabase.snapshotResidentSectionKeys(terrainResidency.residentChunks());
        cachedSourceRevision = sourceRevision;
        cachedResidentChunkMembershipRevision = residentChunkMembershipRevision;
        return cachedResidentSources;
    }

}
