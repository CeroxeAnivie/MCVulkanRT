package top.ceroxe.mcvulkanrt.renderer.orchestration.takeover;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import top.ceroxe.mcvulkanrt.renderer.RendererViewState;
import top.ceroxe.mcvulkanrt.renderer.scene.PackedSectionMembership;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;

/** Selects bounded source-preparation candidates from one authoritative view. */
class RtSourcePreparationFrontier {
    private final int lookaheadSections;
    private final long maxDenseRingRadius;
    private final ArrayList<SectionKey> ringCandidates = new ArrayList<>();
    private final ArrayList<SectionKey> selected;

    RtSourcePreparationFrontier(int lookaheadSections, long maxDenseRingRadius) {
        if (lookaheadSections <= 0 || maxDenseRingRadius < 0L) {
            throw new IllegalArgumentException("source preparation limits must be positive/non-negative");
        }
        this.lookaheadSections = lookaheadSections;
        this.maxDenseRingRadius = maxDenseRingRadius;
        this.selected = new ArrayList<>(lookaheadSections);
    }

    List<SectionKey> select(
            PackedSectionMembership authority,
            RendererViewState view,
            Comparator<SectionKey> priority,
            Set<SectionKey> currentTransaction,
            Set<SectionKey> committedFront,
            Set<SectionKey> resolvedEmpty,
            Set<SectionKey> invalidated,
            Set<SectionKey> preparedSections
    ) {
        selected.clear();
        if (authority.isEmpty()) {
            return selected;
        }
        if (!view.cameraValid()) {
            selectBoundedFromCanonicalAuthority(
                    authority,
                    priority,
                    currentTransaction,
                    committedFront,
                    resolvedEmpty,
                    invalidated,
                    preparedSections
            );
            return selected;
        }

        int scannedAuthoritySections = 0;
        for (long radius = 0L;
                radius <= maxDenseRingRadius;
                radius++) {
            ringCandidates.clear();
            scannedAuthoritySections += collectRing(
                    authority,
                    view.cameraSectionX(),
                    view.cameraSectionZ(),
                    radius,
                    currentTransaction,
                    committedFront,
                    resolvedEmpty,
                    invalidated,
                    preparedSections
            );
            ringCandidates.sort(priority);
            int remaining = lookaheadSections - selected.size();
            int accepted = Math.min(remaining, ringCandidates.size());
            selected.addAll(ringCandidates.subList(0, accepted));
            if (selected.size() == lookaheadSections
                    || scannedAuthoritySections >= authority.size()) {
                return selected;
            }
        }

        selectBoundedFromCanonicalAuthority(
                authority,
                priority,
                currentTransaction,
                committedFront,
                resolvedEmpty,
                invalidated,
                preparedSections
        );
        return selected;
    }

    private int collectRing(
            PackedSectionMembership authority,
            int cameraX,
            int cameraZ,
            long radius,
            Set<SectionKey> currentTransaction,
            Set<SectionKey> committedFront,
            Set<SectionKey> resolvedEmpty,
            Set<SectionKey> invalidated,
            Set<SectionKey> preparedSections
    ) {
        if (radius == 0L) {
            return collectColumn(
                    authority,
                    cameraX,
                    cameraZ,
                    currentTransaction,
                    committedFront,
                    resolvedEmpty,
                    invalidated,
                    preparedSections
            );
        }

        int scanned = 0;
        long minX = (long) cameraX - radius;
        long maxX = (long) cameraX + radius;
        long minZ = (long) cameraZ - radius;
        long maxZ = (long) cameraZ + radius;
        for (long x = minX; x <= maxX; x++) {
            scanned += collectColumn(
                    authority, x, minZ,
                    currentTransaction, committedFront, resolvedEmpty, invalidated, preparedSections
            );
            scanned += collectColumn(
                    authority, x, maxZ,
                    currentTransaction, committedFront, resolvedEmpty, invalidated, preparedSections
            );
        }
        for (long z = minZ + 1L; z < maxZ; z++) {
            scanned += collectColumn(
                    authority, minX, z,
                    currentTransaction, committedFront, resolvedEmpty, invalidated, preparedSections
            );
            scanned += collectColumn(
                    authority, maxX, z,
                    currentTransaction, committedFront, resolvedEmpty, invalidated, preparedSections
            );
        }
        return scanned;
    }

    private int collectColumn(
            PackedSectionMembership authority,
            long columnX,
            long columnZ,
            Set<SectionKey> currentTransaction,
            Set<SectionKey> committedFront,
            Set<SectionKey> resolvedEmpty,
            Set<SectionKey> invalidated,
            Set<SectionKey> preparedSections
    ) {
        if (columnX < Integer.MIN_VALUE || columnX > Integer.MAX_VALUE
                || columnZ < Integer.MIN_VALUE || columnZ > Integer.MAX_VALUE) {
            return 0;
        }
        Set<SectionKey> column = authority.sectionsInChunk((int) columnX, (int) columnZ);
        for (SectionKey candidate : column) {
            if (eligible(
                    candidate,
                    currentTransaction,
                    committedFront,
                    resolvedEmpty,
                    invalidated,
                    preparedSections
            )) {
                ringCandidates.add(candidate);
            }
        }
        return column.size();
    }

    private void selectBoundedFromCanonicalAuthority(
            PackedSectionMembership authority,
            Comparator<SectionKey> priority,
            Set<SectionKey> currentTransaction,
            Set<SectionKey> committedFront,
            Set<SectionKey> resolvedEmpty,
            Set<SectionKey> invalidated,
            Set<SectionKey> preparedSections
    ) {
        selected.clear();
        for (SectionKey candidate : authority) {
            if (!eligible(
                    candidate,
                    currentTransaction,
                    committedFront,
                    resolvedEmpty,
                    invalidated,
                    preparedSections
            )) {
                continue;
            }
            int insertion = Collections.binarySearch(selected, candidate, priority);
            if (insertion < 0) {
                insertion = -insertion - 1;
            }
            if (insertion >= lookaheadSections) {
                continue;
            }
            selected.add(insertion, candidate);
            if (selected.size() > lookaheadSections) {
                selected.remove(lookaheadSections);
            }
        }
    }

    private static boolean eligible(
            SectionKey candidate,
            Set<SectionKey> currentTransaction,
            Set<SectionKey> committedFront,
            Set<SectionKey> resolvedEmpty,
            Set<SectionKey> invalidated,
            Set<SectionKey> preparedSections
    ) {
        return !currentTransaction.contains(candidate)
                && !committedFront.contains(candidate)
                && !resolvedEmpty.contains(candidate)
                && !invalidated.contains(candidate)
                && !preparedSections.contains(candidate);
    }
}
