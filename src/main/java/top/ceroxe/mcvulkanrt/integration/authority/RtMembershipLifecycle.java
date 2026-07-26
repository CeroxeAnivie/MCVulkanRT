package top.ceroxe.mcvulkanrt.integration.authority;

/**
 * Exact G3-to-G4 generation ownership boundary.
 *
 * <p>G3 announces supersession synchronously so G4 cannot keep accepting work for the old
 * generation. Retirement is confirmed separately, after earlier G4 input debt has drained, and
 * only for the exact retirement generation still linked by the owning index.</p>
 */
interface RtMembershipLifecycle {
    void generationSuperseded(
            RtAuthorityRecordKind kind,
            long key,
            long levelEpoch,
            long generation
    );

    boolean releaseRetirement(
            RtAuthorityRecordKind kind,
            long key,
            long levelEpoch,
            long retiredGeneration,
            long retirementGeneration
    );
}
