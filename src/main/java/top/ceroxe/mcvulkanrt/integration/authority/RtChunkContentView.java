package top.ceroxe.mcvulkanrt.integration.authority;

/** Immutable cold-path G4 light-readiness view for one active Chunk generation. */
public record RtChunkContentView(
        long chunkKey,
        long levelEpoch,
        long chunkGeneration,
        long expectedLightTicket,
        long stagedLightTicket,
        long committedLightTicket,
        long lightCommitSerial,
        boolean ready
) {
}
