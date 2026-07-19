package top.ceroxe.mcvulkanrt.renderer;

import top.ceroxe.mcvulkanrt.renderer.scene.ChunkKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
import top.ceroxe.mcvulkanrt.renderer.orchestration.takeover.RtSuccessorWorkLedger;

import java.util.Set;

/** Immutable renderer queries available to platform integration code. */
public interface RendererQueryPort {
    boolean renderReplacementOwnsWorldTail();
    boolean capturesDynamicWorldFacts();
    boolean hasCommittedTerrainChunk(int chunkX, int chunkZ);
    boolean hasCommittedRenderReplacementFrame();
    Set<SectionKey> rtSourcePreparationSectionKeys();
    Set<SectionKey> bootstrapForegroundSectionKeys();
    RendererUpdateLoop.BacklogSnapshot rendererBacklogSnapshot();
    boolean hasResidentChunkSource(ChunkKey chunkKey);
    boolean hasResidentSectionSources(Set<SectionKey> keys);
    Set<SectionKey> missingResidentSectionSources(Set<SectionKey> keys);
    Set<SectionKey> missingReusableForegroundSections(Set<SectionKey> keys);
    ForegroundReuseCoverage foregroundReuseCoverage(Set<SectionKey> keys);
    RtSuccessorWorkLedger successorWorkLedger();

    enum ForegroundReuseCoverage {
        NONE,
        RESIDENT_SOURCE,
        RETAINED_RENDERER_OUTPUT;

        public boolean reusable() {
            return this != NONE;
        }
    }
}
