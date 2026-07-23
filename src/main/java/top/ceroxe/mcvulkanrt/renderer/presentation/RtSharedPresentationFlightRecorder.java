package top.ceroxe.mcvulkanrt.renderer.presentation;

import jdk.jfr.Category;
import jdk.jfr.Event;
import jdk.jfr.EventType;
import jdk.jfr.Label;
import jdk.jfr.Name;
import jdk.jfr.StackTrace;
import top.ceroxe.mcvulkanrt.renderer.rt.RtSceneReadiness;

/**
 * Correlates every smoke-only shared presentation with the exact RT scene state that produced it.
 *
 * <p>A successful Vulkan copy proves transport, not that the source image contains a converged
 * world. Recording readiness at the acknowledgement boundary distinguishes those two facts
 * without enabling CPU image readback or retaining image handles.</p>
 */
final class RtSharedPresentationFlightRecorder {
    private static final boolean ENABLED = Boolean.getBoolean("mcvulkanrt.takeoverFlightRecorder.enabled");
    private static final EventType EVENT_TYPE = eventType();

    private RtSharedPresentationFlightRecorder() {
    }

    static void record(
            long frameSequence,
            long expectedFrameSequence,
            long requiredFrameSequence,
            boolean foregroundEpochCompatible,
            int width,
            int height,
            RtSceneReadiness readiness
    ) {
        if (!ENABLED || EVENT_TYPE == null || !EVENT_TYPE.isEnabled()) return;
        try {
            SharedPresentationEvent event = new SharedPresentationEvent();
            event.frameSequence = frameSequence;
            event.expectedFrameSequence = expectedFrameSequence;
            event.requiredFrameSequence = requiredFrameSequence;
            event.foregroundEpochCompatible = foregroundEpochCompatible;
            event.width = width;
            event.height = height;
            event.worldTlasReady = readiness.worldTlasReady();
            event.observedSections = readiness.observedSectionInstances();
            event.builtSections = readiness.builtSectionInstances();
            event.pendingSections = readiness.pendingRtSectionBuilds();
            event.pendingTriangles = readiness.pendingRtTriangles();
            event.commit();
        } catch (RuntimeException | LinkageError ignored) {
            // Output diagnostics are never allowed to perturb presentation.
        }
    }

    private static EventType eventType() {
        if (!ENABLED) return null;
        try {
            return EventType.getEventType(SharedPresentationEvent.class);
        } catch (RuntimeException | LinkageError ignored) {
            return null;
        }
    }

    @Name("top.ceroxe.mcvulkanrt.SharedPresentation")
    @Label("MCVulkanRT Shared Presentation")
    @Category({"MCVulkanRT", "Presentation"})
    @StackTrace(false)
    static final class SharedPresentationEvent extends Event {
        @Label("Frame sequence") long frameSequence;
        @Label("Expected frame sequence") long expectedFrameSequence;
        @Label("Required frame sequence") long requiredFrameSequence;
        @Label("Foreground epoch compatible") boolean foregroundEpochCompatible;
        @Label("Width") int width;
        @Label("Height") int height;
        @Label("World TLAS ready") boolean worldTlasReady;
        @Label("Observed sections") long observedSections;
        @Label("Built sections") long builtSections;
        @Label("Pending sections") long pendingSections;
        @Label("Pending triangles") long pendingTriangles;
    }
}
