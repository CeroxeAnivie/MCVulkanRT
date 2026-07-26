package top.ceroxe.mcvulkanrt.integration.lifecycle;

import top.ceroxe.rt.renderer.api.RayTracingRenderer;

/**
 * Cached public Provider status. UNKNOWN is a host sentinel used before open.
 */
public enum RtProviderStatus {
    UNKNOWN,
    READY,
    RECOVERING,
    FAILED,
    CLOSED;

    static RtProviderStatus from(RayTracingRenderer.Status status) {
        return switch (status) {
            case READY -> READY;
            case RECOVERING -> RECOVERING;
            case FAILED -> FAILED;
            case CLOSED -> CLOSED;
        };
    }
}
