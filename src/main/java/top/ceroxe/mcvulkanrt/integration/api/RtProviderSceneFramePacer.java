package top.ceroxe.mcvulkanrt.integration.api;

/** Causal pacing policy between G6 scene revisions and completed RT frames. */
final class RtProviderSceneFramePacer {
    private RtProviderSceneFramePacer() {
    }

    static boolean blocksNextScene(
            boolean worldComposition,
            boolean frameWorkPending,
            long acceptedSceneRevision,
            long completedLeases,
            long renderedSceneRevision
    ) {
        if (!worldComposition || acceptedSceneRevision < 0L) return false;
        if (frameWorkPending || completedLeases == 0L) return true;
        return renderedSceneRevision < acceptedSceneRevision;
    }
}
