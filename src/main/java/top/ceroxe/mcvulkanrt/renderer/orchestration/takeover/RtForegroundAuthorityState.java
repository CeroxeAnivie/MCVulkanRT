package top.ceroxe.mcvulkanrt.renderer.orchestration.takeover;

import top.ceroxe.mcvulkanrt.renderer.RendererFrameState;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;

import java.util.List;
import java.util.Objects;
import java.util.Set;

/** Owns the latest coherent Minecraft visibility authority and its initial-settlement lifecycle. */
final class RtForegroundAuthorityState {
    private final int minimumSettledSections;
    private final int minimumMaterialSectionDelta;
    private final long quiescenceNanos;

    private boolean visibleCameraValid;
    private int visibleCameraX;
    private int visibleCameraY;
    private int visibleCameraZ;
    private List<SectionKey> visibleSectionKeys = List.of();
    private Set<SectionKey> visibleSectionMembership = Set.of();
    private long viewRevision = -1L;
    private long frameSequence;
    private boolean initialSettlementRequired;
    private boolean initialSettled;
    private long lastVisibleChangeNanos;

    RtForegroundAuthorityState(
            int minimumSettledSections,
            int minimumMaterialSectionDelta,
            long quiescenceNanos
    ) {
        if (minimumSettledSections < 0 || minimumMaterialSectionDelta < 0 || quiescenceNanos < 0L) {
            throw new IllegalArgumentException("authority settlement limits must not be negative");
        }
        this.minimumSettledSections = minimumSettledSections;
        this.minimumMaterialSectionDelta = minimumMaterialSectionDelta;
        this.quiescenceNanos = quiescenceNanos;
    }

    void requireInitialSettlement() {
        initialSettlementRequired = true;
        initialSettled = false;
        lastVisibleChangeNanos = 0L;
    }

    Observation observe(
            RendererFrameState frameState,
            long nextViewRevision,
            List<SectionKey> nextVisibleSectionKeys,
            Set<SectionKey> nextVisibleMembership,
            long nowNanos
    ) {
        Objects.requireNonNull(frameState, "frameState");
        Objects.requireNonNull(nextVisibleSectionKeys, "nextVisibleSectionKeys");
        Objects.requireNonNull(nextVisibleMembership, "nextVisibleMembership");
        if (!frameState.valid()) {
            throw new IllegalArgumentException("authority observation requires a valid frame state");
        }
        if (nextViewRevision < -1L) {
            throw new IllegalArgumentException("viewRevision must be at least -1");
        }
        if (nextViewRevision >= 0L && viewRevision > nextViewRevision) {
            throw new IllegalArgumentException("viewRevision must not move backwards");
        }
        if (nextViewRevision >= 0L
                && viewRevision == nextViewRevision
                && !visibleSectionMembership.equals(nextVisibleMembership)) {
            throw new IllegalStateException("one view revision published conflicting section membership");
        }

        int cameraX = blockToSection(frameState.cameraX());
        int cameraY = blockToSection(frameState.cameraY());
        int cameraZ = blockToSection(frameState.cameraZ());
        boolean membershipChanged = nextViewRevision >= 0L
                ? viewRevision != nextViewRevision
                : !visibleSectionMembership.equals(nextVisibleMembership);
        boolean settlementReset = membershipChanged
                && settlementPending()
                && settlementNeedsReset(visibleSectionMembership.size(), nextVisibleMembership.size());
        boolean sameVisibleCamera = visibleCameraValid
                && visibleCameraX == cameraX
                && visibleCameraY == cameraY
                && visibleCameraZ == cameraZ;

        visibleCameraValid = true;
        visibleCameraX = cameraX;
        visibleCameraY = cameraY;
        visibleCameraZ = cameraZ;
        visibleSectionKeys = List.copyOf(nextVisibleSectionKeys);
        visibleSectionMembership = nextVisibleMembership;
        viewRevision = nextViewRevision;
        frameSequence = frameState.sequence();
        if (settlementReset) {
            lastVisibleChangeNanos = nowNanos;
            initialSettled = false;
        }
        return new Observation(membershipChanged, sameVisibleCamera && membershipChanged, settlementReset);
    }

    boolean settleIfReady(boolean loadingScreenActive, long nowNanos) {
        if (!settlementPending()) {
            return true;
        }
        if (!readyForSealing(
                loadingScreenActive,
                visibleSectionMembership.isEmpty(),
                quiescent(lastVisibleChangeNanos, nowNanos, quiescenceNanos)
        )) {
            return false;
        }
        initialSettled = true;
        return true;
    }

    void resetForCamera() {
        visibleCameraValid = false;
        visibleSectionKeys = List.of();
        visibleSectionMembership = Set.of();
        invalidateHandoff();
    }

    void invalidateHandoff() {
        initialSettled = false;
        lastVisibleChangeNanos = 0L;
        viewRevision = -1L;
        frameSequence = 0L;
    }

    void reset() {
        resetForCamera();
    }

    boolean settlementPending() {
        return initialSettlementRequired && !initialSettled;
    }

    boolean quiescent(long nowNanos) {
        return quiescent(lastVisibleChangeNanos, nowNanos, quiescenceNanos);
    }

    List<SectionKey> visibleSectionKeys() { return visibleSectionKeys; }
    Set<SectionKey> visibleSectionMembership() { return visibleSectionMembership; }
    long viewRevision() { return viewRevision; }
    long frameSequence() { return frameSequence; }

    static boolean readyForSealing(
            boolean loadingScreenActive,
            boolean candidateEmpty,
            boolean viewQuiescent
    ) {
        return !candidateEmpty && (!loadingScreenActive || viewQuiescent);
    }

    static boolean quiescent(long lastChangeNanos, long nowNanos, long requiredNanos) {
        return lastChangeNanos > 0L
                && nowNanos >= lastChangeNanos
                && nowNanos - lastChangeNanos >= requiredNanos;
    }

    private boolean settlementNeedsReset(int previousSections, int currentSections) {
        return settlementNeedsReset(
                previousSections,
                currentSections,
                minimumSettledSections,
                minimumMaterialSectionDelta
        );
    }

    static boolean settlementNeedsReset(
            int previousSections,
            int currentSections,
            int minimumSettledSections,
            int minimumMaterialSectionDelta
    ) {
        if (previousSections < 0 || currentSections < 0) {
            throw new IllegalArgumentException("initial view section counts must not be negative");
        }
        if (currentSections < minimumSettledSections || previousSections == 0) {
            return true;
        }
        int delta = Math.abs(currentSections - previousSections);
        int materialDelta = Math.max(
                minimumMaterialSectionDelta,
                Math.max(previousSections, currentSections) / 8
        );
        return delta >= materialDelta;
    }

    private static int blockToSection(double coordinate) {
        return (int) Math.floor(coordinate / 16.0D);
    }

    record Observation(boolean membershipChanged, boolean viewRelevanceChanged, boolean settlementReset) {
    }
}
