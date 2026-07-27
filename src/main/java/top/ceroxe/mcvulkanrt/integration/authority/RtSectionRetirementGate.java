package top.ceroxe.mcvulkanrt.integration.authority;

/** Exact G3 Section retirement may complete only after its G8 scene removal is accepted. */
@FunctionalInterface
interface RtSectionRetirementGate {
    RtSectionRetirementGate IMMEDIATE = (key, epoch, generation) -> true;

    boolean release(long sectionKey, long levelEpoch, long retiredGeneration);
}
