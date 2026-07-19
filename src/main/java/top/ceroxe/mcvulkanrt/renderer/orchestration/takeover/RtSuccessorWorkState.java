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
                || inFlight()) {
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
        if (nextMembership.isEmpty() || nextMembership == committedFront) {
            settledAuthorityViewRevision = authoritativeView.revision();
            settledCommittedFrontSectionKeys = committedFront;
            return CaptureResult.notCaptured();
        }

        int previousSections = generationSectionKeys.size();
        clearSettledAuthority();
        generation = Math.incrementExact(generation);
        generationSectionKeys = nextMembership;
        presentationSectionKeys = PackedSectionMembership.empty();
        topologyResolved = false;
        topologyDirty = true;
        topologySnapshotRevision = -1L;
        generationViewRevision = authoritativeView.revision();
        return new CaptureResult(
                true,
                previousSections,
                admittedAdditions,
                desiredSections.size(),
                generation,
                generationViewRevision,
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
            resolvedEmptySectionKeys = PackedSectionMembership.copyOf(retained);
            clearSettledAuthority();
        }
    }

    void removeExplicitSections(Set<SectionKey> retiredSections) {
        Objects.requireNonNull(retiredSections, "retiredSections");
        if (retiredSections.isEmpty()) {
            return;
        }
        clearSettledAuthority();
        generationSectionKeys = withoutSections(generationSectionKeys, retiredSections);
        presentationSectionKeys = withoutSections(presentationSectionKeys, retiredSections);
        resolvedEmptySectionKeys = withoutSections(resolvedEmptySectionKeys, retiredSections);
        topologyDirty = true;
        topologySnapshotRevision = -1L;
    }

    void commitEligibleSuccessor() {
        LinkedHashSet<SectionKey> resolvedEmpty = new LinkedHashSet<>(generationSectionKeys);
        resolvedEmpty.removeAll(presentationSectionKeys);
        if (!resolvedEmpty.isEmpty()) {
            resolvedEmpty.addAll(resolvedEmptySectionKeys);
            resolvedEmptySectionKeys = PackedSectionMembership.copyOf(resolvedEmpty);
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
        resolvedEmptySectionKeys = PackedSectionMembership.copyOf(retained);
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
        LinkedHashSet<SectionKey> retained = new LinkedHashSet<>(source);
        retained.removeAll(removed);
        return PackedSectionMembership.copyOf(retained);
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
