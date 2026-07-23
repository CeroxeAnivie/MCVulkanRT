package top.ceroxe.mcvulkanrt.bridge;

import jdk.jfr.Category;
import jdk.jfr.Event;
import jdk.jfr.Label;
import jdk.jfr.Name;
import jdk.jfr.StackTrace;
import top.ceroxe.mcvulkanrt.renderer.RendererUpdateLoop;

/**
 * Records the admission budget before source extraction is requested.
 *
 * <p>This is intentionally a frame-level event rather than a section event:
 * it explains a deferred section without allocating an event for every member
 * of a large frustum.  The section lifecycle stream supplies the per-key join
 * once a ticket is actually admitted.</p>
 */
final class SourceAdmissionPressureFlightRecorder {
    private static final boolean ENABLED = Boolean.getBoolean("mcvulkanrt.takeoverFlightRecorder.enabled");

    private SourceAdmissionPressureFlightRecorder() {
    }

    static void record(
            long frameSequence,
            int targetSections,
            int pendingMutations,
            int missingSources,
            int interactiveSlots,
            int foregroundSlots,
            int recoverySlots,
            int refreshSlots,
            boolean ordinaryRefreshPending,
            RendererUpdateLoop.BacklogSnapshot backlog
    ) {
        if (!ENABLED) {
            return;
        }
        SourceAdmissionPressureEvent event = new SourceAdmissionPressureEvent();
        if (!event.isEnabled()) {
            return;
        }
        event.frameSequence = frameSequence;
        event.targetSections = targetSections;
        event.pendingMutations = pendingMutations;
        event.missingSources = missingSources;
        event.interactiveSlots = interactiveSlots;
        event.foregroundSlots = foregroundSlots;
        event.recoverySlots = recoverySlots;
        event.refreshSlots = refreshSlots;
        event.ordinaryRefreshPending = ordinaryRefreshPending;
        event.pendingSceneSections = backlog.pendingSceneSections();
        event.pendingCpuBuilds = backlog.pendingCpuBuilds();
        event.completedCpuBuildsWaiting = backlog.completedCpuBuildsWaiting();
        event.cachedMeshSections = backlog.cachedMeshSections();
        event.knownRenderableMeshSections = backlog.knownRenderableMeshSections();
        event.totalEvictedMeshSections = backlog.totalEvictedMeshSections();
        event.commit();
    }

    @Name("top.ceroxe.mcvulkanrt.SourceAdmissionPressure")
    @Label("MCVulkanRT Source Admission Pressure")
    @Category({"MCVulkanRT", "Terrain", "Admission"})
    @StackTrace(false)
    static final class SourceAdmissionPressureEvent extends Event {
        long frameSequence;
        int targetSections;
        int pendingMutations;
        int missingSources;
        int interactiveSlots;
        int foregroundSlots;
        int recoverySlots;
        int refreshSlots;
        boolean ordinaryRefreshPending;
        int pendingSceneSections;
        int pendingCpuBuilds;
        int completedCpuBuildsWaiting;
        int cachedMeshSections;
        int knownRenderableMeshSections;
        long totalEvictedMeshSections;
    }
}
