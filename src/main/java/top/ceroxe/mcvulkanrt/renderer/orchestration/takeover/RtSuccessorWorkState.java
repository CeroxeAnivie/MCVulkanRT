package top.ceroxe.mcvulkanrt.renderer.orchestration.takeover;

import top.ceroxe.mcvulkanrt.renderer.RendererViewState;
import top.ceroxe.mcvulkanrt.renderer.scene.PackedSectionMembership;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionMeshCache;

import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.PriorityQueue;
import java.util.Set;

/**
 * Single mutable owner of the bounded successor transaction state machine.
 *
 * <p>The foreground epoch supplies authority and committed-front inputs, but it cannot mutate
 * successor membership, topology progress, settled suppression, or generation counters directly.
 * Keeping every transition here prevents capture, removal, topology completion, and presentation
 * commit from updating overlapping field subsets independently.</p>
 */
final class RtSuccessorWorkState {
    private final int maxResidentSections;

    private long generation;
    private PackedSectionMembership generationSectionKeys = PackedSectionMembership.empty();
    private PackedSectionMembership presentationSectionKeys = PackedSectionMembership.empty();
    private PackedSectionMembership resolvedEmptySectionKeys = PackedSectionMembership.empty();
    private boolean topologyResolved;
    private boolean topologyDirty;
    private boolean topologyDeltaObserved;
    private long topologySnapshotRevision = -1L;
    private long topologyBuildCount;
    private long generationViewRevision = -1L;
    private long settledAuthorityViewRevision = -1L;
    private PackedSectionMembership settledCommittedFrontSectionKeys = PackedSectionMembership.empty();

    RtSuccessorWorkState(int maxResidentSections) {
        if (maxResidentSections <= 0) {
            throw new IllegalArgumentException("maxResidentSections must be positive");
        }
        this.maxResidentSections = maxResidentSections;
    }

    RtSuccessorWorkLedger ledger() {
        return new RtSuccessorWorkLedger(
                generation,
                generationSectionKeys,
                presentationSectionKeys,
                resolvedEmptySectionKeys,
                topologyResolved,
                topologyDirty,
                topologyDeltaObserved,
                topologySnapshotRevision,
                topologyBuildCount,
                generationViewRevision,
                settledAuthorityViewRevision,
                settledCommittedFrontSectionKeys
        );
    }

    CaptureResult capture(
            RendererViewState authoritativeView,
            Set<SectionKey> desiredSections,
            PackedSectionMembership committedFront,
            Set<SectionKey> invalidatedSections,
            int maxAdditions,
            Comparator<SectionKey> priority
    ) {
        return capture(
                authoritativeView,
                desiredSections,
                committedFront,
                invalidatedSections,
                maxAdditions,
                priority,
                false
        );
    }

    /**
     * Replaces a successor whose membership was contracted by an authoritative lifetime removal.
     *
     * <p>An ordinary frustum update must never retarget an in-flight transaction: doing that would
     * let camera motion supersede a complete shared frame before presentation can commit it. A
     * terrain retirement is different. It makes the old transaction impossible to commit, so
     * preserving that generation while merely deleting retired members creates a one-way state
     * machine (members can leave but replacements can never enter). Rebuild from the latest
     * versioned authority and advance {@link #generation}; every downstream proof can therefore
     * reject the obsolete transaction without observing a mutable membership.</p>
     */
    CaptureResult replaceAfterRetirement(
            RendererViewState authoritativeView,
            Set<SectionKey> desiredSections,
            PackedSectionMembership committedFront,
            Set<SectionKey> invalidatedSections,
            int maxAdditions,
            Comparator<SectionKey> priority
    ) {
        return capture(
                authoritativeView,
                desiredSections,
                committedFront,
                invalidatedSections,
                maxAdditions,
                priority,
                true
        );
    }

    private CaptureResult capture(
            RendererViewState authoritativeView,
            Set<SectionKey> desiredSections,
            PackedSectionMembership committedFront,
            Set<SectionKey> invalidatedSections,
            int maxAdditions,
            Comparator<SectionKey> priority,
            boolean replaceInFlight
    ) {
        Objects.requireNonNull(authoritativeView, "authoritativeView");
        Objects.requireNonNull(desiredSections, "desiredSections");
        Objects.requireNonNull(committedFront, "committedFront");
        Objects.requireNonNull(invalidatedSections, "invalidatedSections");
        Objects.requireNonNull(priority, "priority");
        if (maxAdditions <= 0) {
            throw new IllegalArgumentException("successor addition batch must be positive");
        }
        if (!authoritativeView.authoritative()
                || committedFront.isEmpty()
                || authoritativeView.visibleSectionKeys().isEmpty()
                || (inFlight() && !replaceInFlight)) {
            return CaptureResult.notCaptured();
        }

        retainResolvedEmptyAuthority(desiredSections);
        LinkedHashSet<SectionKey> retainedCandidates = new LinkedHashSet<>();
        for (SectionKey committed : committedFront) {
            if (desiredSections.contains(committed) && !invalidatedSections.contains(committed)) {
                retainedCandidates.add(committed);
            }
        }

        PriorityQueue<SectionKey> nearestAdditions = new PriorityQueue<>(maxAdditions, priority.reversed());
        for (SectionKey desired : desiredSections) {
            if (retainedCandidates.contains(desired)
                    || invalidatedSections.contains(desired)
                    || resolvedEmptySectionKeys.contains(desired)) {
                continue;
            }
            offerBounded(nearestAdditions, desired, maxAdditions, priority);
        }

        PriorityQueue<SectionKey> selectedWindow = new PriorityQueue<>(
                maxResidentSections,
                priority.reversed()
        );
        for (SectionKey candidate : retainedCandidates) {
            offerBounded(selectedWindow, candidate, maxResidentSections, priority);
        }
        for (SectionKey candidate : nearestAdditions) {
            offerBounded(selectedWindow, candidate, maxResidentSections, priority);
        }

        LinkedHashSet<SectionKey> nextGeneration = new LinkedHashSet<>(selectedWindow);
        int admittedAdditions = 0;
        for (SectionKey candidate : nextGeneration) {
            if (!committedFront.contains(candidate)) {
                admittedAdditions++;
            }
        }
        PackedSectionMembership nextMembership = PackedSectionMembership.canonicalDistinct(
                nextGeneration,
                committedFront
        );
        if (replaceInFlight && sameMembership(nextMembership, generationSectionKeys)
                && generationViewRevision == authoritativeView.revision()) {
            return CaptureResult.notCaptured();
        }
        if (!replaceInFlight && (nextMembership.isEmpty() || nextMembership == committedFront)) {
            settledAuthorityViewRevision = authoritativeView.revision();
            settledCommittedFrontSectionKeys = committedFront;
            return CaptureResult.notCaptured();
        }

        int previousSections = generationSectionKeys.size();
        clearSettledAuthority();
        generation = Math.incrementExact(generation);
        if (nextMembership.isEmpty() || nextMembership == committedFront) {
            /* The current committed contraction is already the complete desired transaction. */
            clearActiveTransaction();
            settledAuthorityViewRevision = authoritativeView.revision();
            settledCommittedFrontSectionKeys = committedFront;
        } else {
            generationSectionKeys = nextMembership;
            presentationSectionKeys = PackedSectionMembership.empty();
            topologyResolved = false;
            topologyDirty = true;
            topologyDeltaObserved = false;
            topologySnapshotRevision = -1L;
            generationViewRevision = authoritativeView.revision();
        }
        return new CaptureResult(
                true,
                previousSections,
                admittedAdditions,
                desiredSections.size(),
                generation,
                authoritativeView.revision(),
                generationSectionKeys.size(),
                resolvedEmptySectionKeys.size()
        );
    }

    boolean refreshTopology(SectionMeshCache.RenderableSectionsSnapshot topology) {
        Objects.requireNonNull(topology, "topology");
        if (!inFlight() || topology.revision() == topologySnapshotRevision) {
            return false;
        }
        topologySnapshotRevision = topology.revision();
        boolean rebuildMembership = !topologyDeltaObserved || topologyDirty;
        topologyDeltaObserved = false;
        topologyDirty = false;
        if (!rebuildMembership) {
            return false;
        }
        topologyBuildCount++;
        if (!topology.resolvedSectionKeys().containsAll(generationSectionKeys)) {
            boolean changed = topologyResolved;
            presentationSectionKeys = PackedSectionMembership.empty();
            topologyResolved = false;
            return changed;
        }

        PackedSectionMembership nextPresentation = generationSectionKeys.intersect(topology.sectionKeys());
        if (nextPresentation.size() == presentationSectionKeys.size()
                && nextPresentation.containsAll(presentationSectionKeys)) {
            nextPresentation = presentationSectionKeys;
        }
        boolean changed = !topologyResolved || presentationSectionKeys != nextPresentation;
        presentationSectionKeys = nextPresentation;
        topologyResolved = true;
        return changed;
    }

    void observeTopologyChanges(Set<SectionKey> changedSectionKeys) {
        Objects.requireNonNull(changedSectionKeys, "changedSectionKeys");
        if (changedSectionKeys.isEmpty()) {
            return;
        }
        topologyDeltaObserved = true;
        for (SectionKey changed : changedSectionKeys) {
            if (generationSectionKeys.contains(changed)) {
                topologyDirty = true;
                break;
            }
        }
        if (resolvedEmptySectionKeys.isEmpty()) {
            return;
        }
        LinkedHashSet<SectionKey> retained = null;
        for (SectionKey changed : changedSectionKeys) {
            if (!resolvedEmptySectionKeys.contains(changed)) {
                continue;
            }
            if (retained == null) {
                retained = new LinkedHashSet<>(resolvedEmptySectionKeys);
            }
            retained.remove(changed);
        }
        if (retained != null) {
            resolvedEmptySectionKeys = PackedSectionMembership.canonicalDistinct(retained);
            clearSettledAuthority();
        }
    }

    boolean removeExplicitSections(Set<SectionKey> retiredSections) {
        Objects.requireNonNull(retiredSections, "retiredSections");
        if (retiredSections.isEmpty()) {
            return false;
        }
        boolean generationContracted = !generationSectionKeys.isEmpty()
                && !java.util.Collections.disjoint(generationSectionKeys, retiredSections);
        boolean emptyResolutionContracted = !resolvedEmptySectionKeys.isEmpty()
                && !java.util.Collections.disjoint(resolvedEmptySectionKeys, retiredSections);
        if (!generationContracted && !emptyResolutionContracted) {
            return false;
        }
        clearSettledAuthority();
        generationSectionKeys = withoutSections(generationSectionKeys, retiredSections);
        presentationSectionKeys = withoutSections(presentationSectionKeys, retiredSections);
        resolvedEmptySectionKeys = withoutSections(resolvedEmptySectionKeys, retiredSections);
        topologyDirty = true;
        topologySnapshotRevision = -1L;
        return generationContracted;
    }

    void commitEligibleSuccessor() {
        LinkedHashSet<SectionKey> resolvedEmpty = new LinkedHashSet<>(generationSectionKeys);
        resolvedEmpty.removeAll(presentationSectionKeys);
        if (!resolvedEmpty.isEmpty()) {
            resolvedEmpty.addAll(resolvedEmptySectionKeys);
            resolvedEmptySectionKeys = PackedSectionMembership.canonicalDistinct(resolvedEmpty);
        }
        clearActiveTransaction();
    }

    void reset() {
        clearActiveTransaction();
        resolvedEmptySectionKeys = PackedSectionMembership.empty();
        clearSettledAuthority();
    }

    void clearSettledAuthority() {
        settledAuthorityViewRevision = -1L;
        settledCommittedFrontSectionKeys = PackedSectionMembership.empty();
    }

    boolean settledFor(long authorityViewRevision, PackedSectionMembership committedFront) {
        Objects.requireNonNull(committedFront, "committedFront");
        return !inFlight()
                && settledAuthorityViewRevision == authorityViewRevision
                && settledCommittedFrontSectionKeys == committedFront;
    }

    boolean inFlight() { return !generationSectionKeys.isEmpty(); }
    long generation() { return generation; }
    PackedSectionMembership generationSectionKeys() { return generationSectionKeys; }
    PackedSectionMembership presentationSectionKeys() { return presentationSectionKeys; }
    PackedSectionMembership resolvedEmptySectionKeys() { return resolvedEmptySectionKeys; }
    boolean topologyResolved() { return topologyResolved; }
    long topologySnapshotRevision() { return topologySnapshotRevision; }
    long topologyBuildCount() { return topologyBuildCount; }
    long generationViewRevision() { return generationViewRevision; }

    private void retainResolvedEmptyAuthority(Set<SectionKey> desiredSections) {
        if (resolvedEmptySectionKeys.isEmpty() || desiredSections.containsAll(resolvedEmptySectionKeys)) {
            return;
        }
        LinkedHashSet<SectionKey> retained = new LinkedHashSet<>(resolvedEmptySectionKeys);
        retained.retainAll(desiredSections);
        resolvedEmptySectionKeys = PackedSectionMembership.canonicalDistinct(retained);
    }

    private void clearActiveTransaction() {
        generationSectionKeys = PackedSectionMembership.empty();
        presentationSectionKeys = PackedSectionMembership.empty();
        topologyResolved = false;
        topologyDirty = false;
        topologyDeltaObserved = false;
        topologySnapshotRevision = -1L;
        generationViewRevision = -1L;
    }

    private static void offerBounded(
            PriorityQueue<SectionKey> selected,
            SectionKey candidate,
            int capacity,
            Comparator<SectionKey> priority
    ) {
        if (selected.size() < capacity) {
            selected.add(candidate);
        } else if (priority.compare(candidate, selected.peek()) < 0) {
            selected.poll();
            selected.add(candidate);
        }
    }

    private static PackedSectionMembership withoutSections(
            PackedSectionMembership source,
            Set<SectionKey> removed
    ) {
        if (source.isEmpty() || removed.isEmpty()) {
            return source;
        }
        java.util.ArrayList<SectionKey> retired = new java.util.ArrayList<>(
                Math.min(source.size(), removed.size())
        );
        for (SectionKey key : removed) {
            if (source.contains(key)) {
                retired.add(key);
            }
        }
        return retired.isEmpty() ? source : source.withDelta(Set.of(), retired);
    }

    private static boolean sameMembership(Set<SectionKey> first, Set<SectionKey> second) {
        return first == second || (first.size() == second.size() && first.containsAll(second));
    }

    record CaptureResult(
            boolean captured,
            int previousSections,
            int admittedAdditions,
            int desiredSections,
            long generation,
            long viewRevision,
            int sectionCount,
            int resolvedEmptySections
    ) {
        private static final CaptureResult NOT_CAPTURED =
                new CaptureResult(false, 0, 0, 0, -1L, -1L, 0, 0);

        private static CaptureResult notCaptured() {
            return NOT_CAPTURED;
        }
    }
}
