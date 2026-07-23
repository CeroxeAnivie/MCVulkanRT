package top.ceroxe.mcvulkanrt.renderer.orchestration.takeover;

import top.ceroxe.mcvulkanrt.renderer.RendererViewState;
import top.ceroxe.mcvulkanrt.renderer.rt.runtime.RtCore;
import top.ceroxe.mcvulkanrt.renderer.scene.PackedSectionMembership;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;

import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Immutable proof that one shared frame can replace the committed front. */
record RtCommittedFrontValidation(
        PackedSectionMembership candidateMembership,
        long candidateViewRevision,
        boolean candidateAuthoritative,
        Set<SectionKey> renderableSections,
        long renderableRevision,
        Set<SectionKey> sharedSections,
        Map<SectionKey, Long> sharedRevisions,
        Set<SectionKey> committedSections,
        long committedViewRevision,
        Set<SectionKey> invalidatedSections,
        long invalidationGeneration,
        Set<SectionKey> blockingRemovedSections,
        PackedSectionMembership successorGeneration,
        PackedSectionMembership successorPresentation,
        PackedSectionMembership resolvedEmptySections,
        boolean successorTopologyResolved,
        long successorTopologyRevision,
        long successorViewRevision,
        Set<SectionKey> survivingCommittedSections,
        Set<SectionKey> knownEmptySections,
        Set<SectionKey> requiredSections,
        float survivingCoverage,
        float requiredCoverage,
        boolean allRequiredSectionsShared,
        Set<SectionKey> missingRequiredSections,
        boolean olderViewRevision,
        boolean successorComplete,
        boolean successorEligible
) {
    private static final RtCommittedFrontValidation UNAVAILABLE = new RtCommittedFrontValidation(
            PackedSectionMembership.empty(), -1L, false, Set.of(), -1L, Set.of(), Map.of(), Set.of(), -1L,
            Set.of(), -1L, Set.of(), PackedSectionMembership.empty(), PackedSectionMembership.empty(),
            PackedSectionMembership.empty(), false, -1L, -1L, Set.of(), Set.of(), Set.of(), 0.0F, 0.0F,
            false, Set.of(), false, false, false
    );

    RtCommittedFrontValidation {
        Objects.requireNonNull(candidateMembership, "candidateMembership");
        Objects.requireNonNull(renderableSections, "renderableSections");
        Objects.requireNonNull(sharedSections, "sharedSections");
        Objects.requireNonNull(sharedRevisions, "sharedRevisions");
        Objects.requireNonNull(committedSections, "committedSections");
        Objects.requireNonNull(invalidatedSections, "invalidatedSections");
        Objects.requireNonNull(blockingRemovedSections, "blockingRemovedSections");
        Objects.requireNonNull(successorGeneration, "successorGeneration");
        Objects.requireNonNull(successorPresentation, "successorPresentation");
        Objects.requireNonNull(resolvedEmptySections, "resolvedEmptySections");
        Objects.requireNonNull(survivingCommittedSections, "survivingCommittedSections");
        Objects.requireNonNull(knownEmptySections, "knownEmptySections");
        Objects.requireNonNull(requiredSections, "requiredSections");
        Objects.requireNonNull(missingRequiredSections, "missingRequiredSections");
    }

    static RtCommittedFrontValidation unavailable() {
        return UNAVAILABLE;
    }

    boolean matches(
            RendererViewState candidateViewState,
            Set<SectionKey> renderableSectionKeys,
            long currentRenderableRevision,
            RtCore.SharedFrameState sharedFrameState,
            Set<SectionKey> currentCommittedSections,
            long currentCommittedViewRevision,
            Set<SectionKey> currentInvalidatedSections,
            long currentInvalidationGeneration,
            PackedSectionMembership currentSuccessorGeneration,
            PackedSectionMembership currentSuccessorPresentation,
            PackedSectionMembership currentResolvedEmptySections,
            boolean currentSuccessorTopologyResolved,
            long currentSuccessorTopologyRevision,
            long currentSuccessorViewRevision
    ) {
        return candidateMembership == candidateViewState.visibleSectionMembership()
                && candidateViewRevision == candidateViewState.revision()
                && candidateAuthoritative == candidateViewState.authoritative()
                && renderableSections == renderableSectionKeys
                && renderableRevision == currentRenderableRevision
                && sharedSections == sharedFrameState.sectionKeys()
                && sharedRevisions == sharedFrameState.sectionContentRevisions()
                && committedSections == currentCommittedSections
                && committedViewRevision == currentCommittedViewRevision
                && invalidatedSections == currentInvalidatedSections
                && invalidationGeneration == currentInvalidationGeneration
                && successorGeneration == currentSuccessorGeneration
                && successorPresentation == currentSuccessorPresentation
                && resolvedEmptySections == currentResolvedEmptySections
                && successorTopologyResolved == currentSuccessorTopologyResolved
                && successorTopologyRevision == currentSuccessorTopologyRevision
                && successorViewRevision == currentSuccessorViewRevision;
    }
}
