package top.ceroxe.mcvulkanrt.renderer.orchestration.takeover;

import top.ceroxe.mcvulkanrt.renderer.scene.PackedSectionMembership;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;

import java.util.ArrayList;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Mutable owner of committed-front publication, invalidation fencing, and validation cache identity. */
final class RtCommittedFrontState {
    private PackedSectionMembership sectionKeys = PackedSectionMembership.empty();
    private Map<SectionKey, Long> sectionContentRevisions = Map.of();
    private long viewRevision = -1L;
    private PackedSectionMembership invalidatedSectionKeys = PackedSectionMembership.empty();
    private long invalidationGeneration;

    private Set<SectionKey> lastPresentedRenderableSectionKeys = Set.of();
    private Set<SectionKey> lastPresentedSharedFrameSectionKeys = Set.of();
    private Map<SectionKey, Long> lastPresentedSharedFrameRevisions = Map.of();
    private long lastPresentedCandidateViewRevision = -1L;
    private RtCommittedFrontValidation validation = RtCommittedFrontValidation.unavailable();
    private long validationBuildCount;

    PackedSectionMembership sectionKeys() { return sectionKeys; }
    Map<SectionKey, Long> sectionContentRevisions() { return sectionContentRevisions; }
    long viewRevision() { return viewRevision; }
    Set<SectionKey> invalidatedSectionKeys() { return invalidatedSectionKeys; }
    long invalidationGeneration() { return invalidationGeneration; }
    RtCommittedFrontValidation validation() { return validation; }
    long validationBuildCount() { return validationBuildCount; }

    /**
     * Accumulates renderer-world removals until a successfully presented shared frame proves
     * that the retired keys are absent.
     *
     * <p>This fence deliberately does not follow camera, frustum, or bootstrap handoff resets.
     * Those transitions change view relevance, not Minecraft section lifetime. Letting them
     * replace this set can resurrect an old committed key as a presentation requirement after
     * its BLAS has already been destroyed.</p>
     */
    void invalidateSections(Set<SectionKey> retiredSectionKeys) {
        Objects.requireNonNull(retiredSectionKeys, "retiredSectionKeys");
        if (retiredSectionKeys.isEmpty() || invalidatedSectionKeys.containsAll(retiredSectionKeys)) {
            return;
        }
        ArrayList<SectionKey> additions = new ArrayList<>(retiredSectionKeys.size());
        for (SectionKey retired : retiredSectionKeys) {
            if (!invalidatedSectionKeys.contains(retired)) {
                additions.add(retired);
            }
        }
        invalidatedSectionKeys = invalidatedSectionKeys.withDelta(additions, Set.of());
        invalidationGeneration++;
    }

    /**
     * Cancels tombstones for a later authoritative terrain-residency generation.
     *
     * <p>A section coordinate may leave and then re-enter the moving 32-chunk window before the
     * next presentation commit. The entered delta is a new lifetime fact, so retaining the older
     * key-only tombstone would reject the live BLAS/TLAS forever even though every current owner
     * agrees that the section is resident again.</p>
     */
    void restoreSections(Set<SectionKey> enteredSectionKeys) {
        Objects.requireNonNull(enteredSectionKeys, "enteredSectionKeys");
        if (invalidatedSectionKeys.isEmpty() || enteredSectionKeys.isEmpty()
                || java.util.Collections.disjoint(invalidatedSectionKeys, enteredSectionKeys)) {
            return;
        }
        ArrayList<SectionKey> restored = new ArrayList<>(enteredSectionKeys.size());
        for (SectionKey entered : enteredSectionKeys) {
            if (invalidatedSectionKeys.contains(entered)) {
                restored.add(entered);
            }
        }
        invalidatedSectionKeys = invalidatedSectionKeys.withDelta(Set.of(), restored);
        invalidationGeneration++;
    }

    /**
     * Retires only tombstones proven absent from the frame that was actually presented.
     * A partial proof retains the remaining keys instead of clearing the whole fence.
     */
    void retireInvalidatedSectionsAbsentFrom(Set<SectionKey> presentedSectionKeys) {
        Objects.requireNonNull(presentedSectionKeys, "presentedSectionKeys");
        if (invalidatedSectionKeys.isEmpty()) {
            return;
        }
        PackedSectionMembership stillUnproven = invalidatedSectionKeys.intersect(presentedSectionKeys);
        if (stillUnproven == invalidatedSectionKeys) {
            return;
        }
        invalidatedSectionKeys = stillUnproven;
        invalidationGeneration++;
    }

    void publishValidation(RtCommittedFrontValidation nextValidation) {
        validation = Objects.requireNonNull(nextValidation, "nextValidation");
        validationBuildCount++;
    }

    boolean canReuse(
            Set<SectionKey> renderableSectionKeys,
            long renderableRevision,
            Set<SectionKey> sharedFrameSectionKeys,
            Map<SectionKey, Long> sharedFrameRevisions,
            long candidateViewRevision
    ) {
        return !sectionKeys.isEmpty()
                && candidateViewRevision == viewRevision
                && candidateViewRevision == lastPresentedCandidateViewRevision
                && renderableSectionKeys == lastPresentedRenderableSectionKeys
                && sharedFrameSectionKeys == lastPresentedSharedFrameSectionKeys
                && sharedFrameRevisions == lastPresentedSharedFrameRevisions;
    }

    void publishPresented(
            Set<SectionKey> renderableSectionKeys,
            Set<SectionKey> sharedFrameSectionKeys,
            Map<SectionKey, Long> sharedFrameRevisions,
            long candidateViewRevision
    ) {
        lastPresentedRenderableSectionKeys = Objects.requireNonNull(renderableSectionKeys, "renderableSectionKeys");
        lastPresentedSharedFrameSectionKeys = Objects.requireNonNull(sharedFrameSectionKeys, "sharedFrameSectionKeys");
        lastPresentedSharedFrameRevisions = Objects.requireNonNull(sharedFrameRevisions, "sharedFrameRevisions");
        lastPresentedCandidateViewRevision = candidateViewRevision;
    }

    boolean frontChanged(PackedSectionMembership nextSectionKeys, long nextViewRevision) {
        return sectionKeys != nextSectionKeys || viewRevision != nextViewRevision;
    }

    void replace(PackedSectionMembership nextSectionKeys, Map<SectionKey, Long> nextRevisions, long nextViewRevision) {
        sectionKeys = Objects.requireNonNull(nextSectionKeys, "nextSectionKeys");
        sectionContentRevisions = Objects.requireNonNull(nextRevisions, "nextRevisions");
        viewRevision = nextViewRevision;
    }

    void reset() {
        sectionKeys = PackedSectionMembership.empty();
        sectionContentRevisions = Map.of();
        viewRevision = -1L;
        invalidatedSectionKeys = PackedSectionMembership.empty();
        invalidationGeneration = 0L;
        lastPresentedRenderableSectionKeys = Set.of();
        lastPresentedSharedFrameSectionKeys = Set.of();
        lastPresentedSharedFrameRevisions = Map.of();
        lastPresentedCandidateViewRevision = -1L;
        validation = RtCommittedFrontValidation.unavailable();
        validationBuildCount = 0L;
    }
}
