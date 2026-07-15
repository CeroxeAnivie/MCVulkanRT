package top.ceroxe.mcvulkanrt.renderer;

import top.ceroxe.mcvulkanrt.renderer.orchestration.takeover.RtTakeoverTimeline;
import top.ceroxe.mcvulkanrt.renderer.presentation.RtStableSceneCoverage;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;

import java.util.List;
import java.util.Objects;

/** Bounded stage telemetry for renderer-view authority publication. */
final class RendererVisiblePublishTiming {
    long calls;
    long viewMicros;
    long renderableMicros;
    long epochMicros;
    long capacityMicros;
    long loadingMicros;
    long foregroundQueueMicros;
    long nativeViewMicros;
    private long viewChanges;
    private long cameraSectionChanges;
    private long visibleAdded;
    private long visibleRemoved;
    private long suppressedRasterObservations;
    private long ownerDiscoveries;
    private long ownerRetirements;
    private long frustumOnlyHolds;
    private int latestRasterVisibleSections;
    private int latestDrawableSections;
    private int latestPublishedCoverageSections;
    private long windowStartNanos;
    private final long[] last = new long[8];

    void maybeLog() {
        if (!RtTakeoverTimeline.edgeLoggingEnabled()) {
            return;
        }
        long now = System.nanoTime();
        if (windowStartNanos == 0L) {
            windowStartNanos = now;
            remember();
            return;
        }
        if (now - windowStartNanos < 1_000_000_000L) {
            return;
        }
        RtTakeoverTimeline.logSmokeAggregate(
                "visiblePublishCoreStages",
                "windowMs=" + (now - windowStartNanos) / 1_000_000L
                        + ", calls=" + delta(calls, last[0])
                        + ", micros={view=" + delta(viewMicros, last[1])
                        + ", renderable=" + delta(renderableMicros, last[2])
                        + ", epoch=" + delta(epochMicros, last[3])
                        + ", capacity=" + delta(capacityMicros, last[4])
                        + ", loading=" + delta(loadingMicros, last[5])
                        + ", foregroundQueue=" + delta(foregroundQueueMicros, last[6])
                        + ", nativeView=" + delta(nativeViewMicros, last[7]) + "}"
                        + ", viewDelta={changes=" + viewChanges
                        + ", cameraSectionChanges=" + cameraSectionChanges
                        + ", added=" + visibleAdded
                        + ", removed=" + visibleRemoved
                        + ", suppressedRasterObservations=" + suppressedRasterObservations + "}"
                        + ", ownerDecisions={discoveries=" + ownerDiscoveries
                        + ", retirements=" + ownerRetirements
                        + ", frustumOnlyHolds=" + frustumOnlyHolds + "}"
                        + ", coverage={rasterVisible=" + latestRasterVisibleSections
                        + ", drawable=" + latestDrawableSections
                        + ", published=" + latestPublishedCoverageSections + "}"
        );
        windowStartNanos = now;
        remember();
        viewChanges = 0L;
        cameraSectionChanges = 0L;
        visibleAdded = 0L;
        visibleRemoved = 0L;
        suppressedRasterObservations = 0L;
        ownerDiscoveries = 0L;
        ownerRetirements = 0L;
        frustumOnlyHolds = 0L;
    }

    void recordSuppressedRasterObservation(String reason) {
        Objects.requireNonNull(reason, "reason");
        suppressedRasterObservations++;
    }

    void recordOwnerDecision(RtStableSceneCoverage.Decision decision) {
        Objects.requireNonNull(decision, "decision");
        switch (decision.reason()) {
            case "liveGeometryAdmittedPendingSource", "liveGeometryAdmittedReadySource" -> ownerDiscoveries++;
            case "residentWindowRetiredSlots", "liveGeometryRetiredSlots" -> ownerRetirements++;
            case "liveGeometryUnchanged" -> frustumOnlyHolds++;
            default -> {
                // Bootstrap and invalid-frame decisions are outside steady-state ownership accounting.
            }
        }
    }

    void recordCoverageObservation(int rasterVisible, int drawable, int publishedCoverage) {
        if (rasterVisible < 0 || drawable < 0 || publishedCoverage < 0) {
            throw new IllegalArgumentException("coverage observations must be non-negative");
        }
        latestRasterVisibleSections = rasterVisible;
        latestDrawableSections = drawable;
        latestPublishedCoverageSections = publishedCoverage;
    }

    void recordViewDelta(RendererViewState previous, RendererViewState candidate) {
        Objects.requireNonNull(previous, "previous");
        Objects.requireNonNull(candidate, "candidate");
        if (previous.cameraValid() == candidate.cameraValid()
                && previous.cameraSectionX() == candidate.cameraSectionX()
                && previous.cameraSectionY() == candidate.cameraSectionY()
                && previous.cameraSectionZ() == candidate.cameraSectionZ()
                && previous.visibleSectionKeys().equals(candidate.visibleSectionKeys())) {
            return;
        }
        viewChanges++;
        if (previous.cameraValid() != candidate.cameraValid()
                || previous.cameraSectionX() != candidate.cameraSectionX()
                || previous.cameraSectionY() != candidate.cameraSectionY()
                || previous.cameraSectionZ() != candidate.cameraSectionZ()) {
            cameraSectionChanges++;
        }
        List<SectionKey> before = previous.visibleSectionKeys();
        List<SectionKey> after = candidate.visibleSectionKeys();
        int left = 0;
        int right = 0;
        while (left < before.size() && right < after.size()) {
            int order = compareSectionKeys(before.get(left), after.get(right));
            if (order < 0) {
                visibleRemoved++;
                left++;
            } else if (order > 0) {
                visibleAdded++;
                right++;
            } else {
                left++;
                right++;
            }
        }
        visibleRemoved += before.size() - left;
        visibleAdded += after.size() - right;
    }

    private static int compareSectionKeys(SectionKey first, SectionKey second) {
        int x = Integer.compare(first.x(), second.x());
        if (x != 0) {
            return x;
        }
        int y = Integer.compare(first.y(), second.y());
        return y != 0 ? y : Integer.compare(first.z(), second.z());
    }

    private void remember() {
        last[0] = calls;
        last[1] = viewMicros;
        last[2] = renderableMicros;
        last[3] = epochMicros;
        last[4] = capacityMicros;
        last[5] = loadingMicros;
        last[6] = foregroundQueueMicros;
        last[7] = nativeViewMicros;
    }

    private static long delta(long current, long previous) {
        return Math.max(0L, current - previous);
    }
}
