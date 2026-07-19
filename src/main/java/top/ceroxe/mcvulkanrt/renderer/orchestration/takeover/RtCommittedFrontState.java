package top.ceroxe.mcvulkanrt.renderer.orchestration.takeover;

import top.ceroxe.mcvulkanrt.renderer.scene.PackedSectionMembership;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;

import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Mutable owner of committed-front publication, invalidation fencing, and validation cache identity. */
final class RtCommittedFrontState {
    private PackedSectionMembership sectionKeys = PackedSectionMembership.empty();
    private Map<SectionKey, Long> sectionContentRevisions = Map.of();
    private long viewRevision = -1L;
    private Set<SectionKey> invalidatedSectionKeys = Set.of();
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

    void publishInvalidatedSections(Set<SectionKey> nextInvalidatedSectionKeys) {
        Objects.requireNonNull(nextInvalidatedSectionKeys, "nextInvalidatedSectionKeys");
        if (invalidatedSectionKeys == nextInvalidatedSectionKeys
                || invalidatedSectionKeys.equals(nextInvalidatedSectionKeys)) {
            return;
        }
        invalidatedSectionKeys = nextInvalidatedSectionKeys;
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
        invalidatedSectionKeys = Set.of();
        invalidationGeneration = 0L;
        lastPresentedRenderableSectionKeys = Set.of();
        lastPresentedSharedFrameSectionKeys = Set.of();
        lastPresentedSharedFrameRevisions = Map.of();
        lastPresentedCandidateViewRevision = -1L;
        validation = RtCommittedFrontValidation.unavailable();
        validationBuildCount = 0L;
    }
}
