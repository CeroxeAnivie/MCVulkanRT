package top.ceroxe.mcvulkanrt.renderer;

import top.ceroxe.mcvulkanrt.renderer.diagnostics.RtTakeoverTimeline;

/** Shared read-only performance-mode policy; owns no renderer state. */
final class RendererPerformanceMode {
    private RendererPerformanceMode() {
    }

    static boolean highPerformanceDiagnosticsEnabled() {
        return MinecraftFramePacingPolicy.smokeHighFpsBenchmarkEnabled()
                || RtTakeoverTimeline.edgeLoggingEnabled();
    }
}
