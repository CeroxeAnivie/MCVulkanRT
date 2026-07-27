package top.ceroxe.mcvulkanrt.integration.authority;

import net.minecraft.core.SectionPos;
import net.minecraft.world.level.ChunkPos;

/** Shared exact G4 admission predicates. */
final class RtContentReadiness {
    private RtContentReadiness() {
    }

    static boolean ready(RtChunkRecord chunk) {
        return chunk.expectedLightTicket > 0L
                && chunk.committedLightTicket == chunk.expectedLightTicket
                && chunk.lightCommitSerial > 0L;
    }

    static boolean ready(
            RtSectionRecord section,
            RtChunkMembershipIndex chunks,
            long levelEpoch
    ) {
        RtChunkRecord chunk = chunks.activeChunk(
                ChunkPos.pack(SectionPos.x(section.sectionKey), SectionPos.z(section.sectionKey)),
                levelEpoch
        );
        return chunk != null && chunk.generation == section.chunkGeneration && ready(chunk)
                && section.geometryInputRevision > 0L
                && section.shadingInputRevision > 0L
                && section.lightRevision > 0L
                && section.biomeTintRevision > 0L;
    }

    /** Exact admission predicate: missing neighbors are captured as empty, active ones must be ready. */
    static boolean dependenciesReady(
            RtSectionRecord center,
            RtChunkMembershipIndex chunks,
            long levelEpoch
    ) {
        if (!ready(center, chunks, levelEpoch)) return false;
        int centerX = SectionPos.x(center.sectionKey);
        int centerY = SectionPos.y(center.sectionKey);
        int centerZ = SectionPos.z(center.sectionKey);
        for (int dz = -1; dz <= 1; dz++) {
            for (int dy = -1; dy <= 1; dy++) {
                for (int dx = -1; dx <= 1; dx++) {
                    RtSectionRecord dependency = chunks.activeSection(
                            SectionPos.asLong(centerX + dx, centerY + dy, centerZ + dz),
                            levelEpoch
                    );
                    if (dependency != null && !ready(dependency, chunks, levelEpoch)) return false;
                }
            }
        }
        return true;
    }
}
