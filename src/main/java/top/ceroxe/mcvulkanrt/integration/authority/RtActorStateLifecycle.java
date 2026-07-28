package top.ceroxe.mcvulkanrt.integration.authority;

/** Narrow G3 retirement signal; activation remains generation-validated and lazy in G11. */
@FunctionalInterface
interface RtActorStateLifecycle {
    RtActorStateLifecycle NOOP = (kind, key, levelEpoch, generation) -> {
    };

    void generationSuperseded(
            RtAuthorityRecordKind kind,
            long key,
            long levelEpoch,
            long generation
    );
}
