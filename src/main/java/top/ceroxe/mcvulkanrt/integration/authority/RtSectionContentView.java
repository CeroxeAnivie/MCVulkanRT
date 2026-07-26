package top.ceroxe.mcvulkanrt.integration.authority;

/** Immutable cold-path G4 revision view for one active Section. */
public record RtSectionContentView(
        long sectionKey,
        long levelEpoch,
        long recordGeneration,
        long chunkGeneration,
        long geometryInputRevision,
        long shadingInputRevision,
        long lightRevision,
        long biomeTintRevision,
        boolean ready
) {
}
