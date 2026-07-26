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
}
