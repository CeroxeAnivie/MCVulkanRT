package top.ceroxe.mcvulkanrt.integration.authority;

/** Reused primitive state carrier for bounded G12 camera-region probes. */
final class RtSectionRegionState {
    boolean present;
    boolean empty;
    boolean ready;
    long levelEpoch;
    long recordGeneration;
    long chunkGeneration;
    long geometryInputRevision;
    long shadingInputRevision;
    long lightRevision;
    long biomeTintRevision;

    void clear() {
        present = false;
        empty = false;
        ready = false;
        levelEpoch = 0L;
        recordGeneration = 0L;
        chunkGeneration = 0L;
        geometryInputRevision = 0L;
        shadingInputRevision = 0L;
        lightRevision = 0L;
        biomeTintRevision = 0L;
    }
}
