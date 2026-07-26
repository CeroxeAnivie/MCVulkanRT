package top.ceroxe.mcvulkanrt.integration.authority;

import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.ChunkPos;

/** Central schema routing and event-time owner-generation capture for G3/G4. */
final class RtAuthorityEventRouting {
    private RtAuthorityEventRouting() {
    }

    static boolean isMembership(McAuthorityEventType type) {
        return switch (type) {
            case CHUNK_ADD_HINT, CHUNK_REMOVED, CHUNK_PACKET_APPLIED,
                    SECTION_EMPTINESS_HINT,
                    ENTITY_TRACKING_STARTED, ENTITY_TRACKING_ENDED, ENTITY_SECTION_CHANGED,
                    BLOCK_ENTITY_ADDED, BLOCK_ENTITY_REMOVED -> true;
            default -> false;
        };
    }

    static boolean isContent(McAuthorityEventType type) {
        return switch (type) {
            case CHUNK_PACKET_APPLIED,
                    BLOCK_STATE_CHANGED,
                    BLOCK_ENTITY_ADDED, BLOCK_ENTITY_REMOVED, BLOCK_ENTITY_CONTENT_CHANGED,
                    BIOME_DATA_REPLACED,
                    FULL_CHUNK_LIGHT_QUEUED, LIGHT_PACKET_QUEUED, LIGHT_DATA_APPLIED,
                    LIGHT_COMMIT_BOUNDARY, SECTION_LIGHT_DIRTY,
                    MODEL_RESOURCES_RELOADED, RENDER_CONFIG_INVALIDATED -> true;
            default -> false;
        };
    }

    static long captureGeneration(
            McAuthorityEventType type,
            long subject,
            RtChunkMembershipIndex chunks,
            RtAuthorityReconciliationQueue reconciliation,
            long levelEpoch
    ) {
        long ownerKey;
        boolean sectionOwner;
        switch (type) {
            case BLOCK_STATE_CHANGED, BLOCK_ENTITY_ADDED, BLOCK_ENTITY_REMOVED,
                    BLOCK_ENTITY_CONTENT_CHANGED -> {
                ownerKey = SectionPos.asLong(
                        SectionPos.blockToSectionCoord(BlockPos.getX(subject)),
                        SectionPos.blockToSectionCoord(BlockPos.getY(subject)),
                        SectionPos.blockToSectionCoord(BlockPos.getZ(subject))
                );
                sectionOwner = true;
            }
            case SECTION_LIGHT_DIRTY -> {
                ownerKey = subject;
                sectionOwner = true;
            }
            case BIOME_DATA_REPLACED, LIGHT_PACKET_QUEUED -> {
                ownerKey = subject;
                sectionOwner = false;
            }
            default -> {
                return 0L;
            }
        }
        long chunkKey = sectionOwner
                ? ChunkPos.pack(SectionPos.x(ownerKey), SectionPos.z(ownerKey))
                : ownerKey;
        if (reconciliation.hasChunkDebt(chunkKey)) return 0L;
        if (sectionOwner) {
            RtSectionRecord section = chunks.activeSection(ownerKey, levelEpoch);
            return section == null ? -1L : section.generation;
        }
        RtChunkRecord chunk = chunks.activeChunk(ownerKey, levelEpoch);
        return chunk == null ? -1L : chunk.generation;
    }
}
