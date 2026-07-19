package top.ceroxe.mcvulkanrt.renderer.rt.device;

import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkPhysicalDevice;
import top.ceroxe.mcvulkanrt.renderer.presentation.interop.OpenGlVulkanExternalMemoryProbe;
import top.ceroxe.mcvulkanrt.renderer.presentation.interop.OpenGlVulkanExternalSemaphoreProbe;
import top.ceroxe.mcvulkanrt.renderer.rt.device.interop.VulkanWin32ExternalMemoryProbe;
import top.ceroxe.mcvulkanrt.renderer.rt.device.interop.VulkanWin32ExternalSemaphoreProbe;
import top.ceroxe.mcvulkanrt.renderer.rt.pipeline.RtRayTracingPipeline;
import top.ceroxe.mcvulkanrt.renderer.rt.runtime.RtCore;

import java.util.Objects;

/** Owns cross-API probe resource lifetimes and converts native failures into stable diagnostics. */
final class RtExternalInteropProbeOrchestrator {
    private RtExternalInteropProbeOrchestrator() {
    }

    static RtCore.OpenGlExternalMemoryInteropProbe probeMemory(
            VkPhysicalDevice physicalDevice,
            VkDevice device,
            boolean gpuInteropCandidate,
            String supportReason,
            boolean vulkanProbeSuccessful,
            String vulkanProbeReason,
            boolean dedicatedOnly
    ) {
        Objects.requireNonNull(physicalDevice, "physicalDevice");
        Objects.requireNonNull(device, "device");
        if (!gpuInteropCandidate) {
            return RtCore.OpenGlExternalMemoryInteropProbe.skipped(supportReason);
        }
        if (!vulkanProbeSuccessful) {
            return RtCore.OpenGlExternalMemoryInteropProbe.skipped(
                    "vulkanExternalMemoryProbeNotReady:" + vulkanProbeReason
            );
        }
        VulkanWin32ExternalMemoryProbe.ExportedImage exportedImage = null;
        try {
            exportedImage = VulkanWin32ExternalMemoryProbe.exportImage(
                    physicalDevice,
                    device,
                    RtRayTracingPipeline.bootstrapOutputFormat(),
                    dedicatedOnly
            );
            return OpenGlVulkanExternalMemoryProbe.importExternalImage(exportedImage);
        } catch (RuntimeException | LinkageError | OutOfMemoryError ex) {
            return RtCore.OpenGlExternalMemoryInteropProbe.failed(
                    failureReason(ex),
                    VulkanWin32ExternalMemoryProbe.PROBE_WIDTH,
                    VulkanWin32ExternalMemoryProbe.PROBE_HEIGHT,
                    RtRayTracingPipeline.bootstrapOutputFormat(),
                    VulkanWin32ExternalMemoryProbe.GL_RGBA8_INTERNAL_FORMAT,
                    exportedImage == null ? 0L : exportedImage.allocationSize(),
                    exportedImage == null ? -1 : exportedImage.memoryTypeIndex(),
                    dedicatedOnly,
                    false,
                    false,
                    exportedImage != null && exportedImage.handleClosed(),
                    false,
                    false,
                    0
            );
        } finally {
            if (exportedImage != null) {
                exportedImage.close();
            }
        }
    }

    static RtCore.OpenGlExternalSemaphoreInteropProbe probeSemaphore(
            VkDevice device,
            boolean gpuInteropCandidate,
            String supportReason,
            boolean vulkanProbeSuccessful,
            String vulkanProbeReason
    ) {
        Objects.requireNonNull(device, "device");
        if (!gpuInteropCandidate) {
            return RtCore.OpenGlExternalSemaphoreInteropProbe.skipped(supportReason);
        }
        if (!vulkanProbeSuccessful) {
            return RtCore.OpenGlExternalSemaphoreInteropProbe.skipped(
                    "vulkanExternalSemaphoreProbeNotReady:" + vulkanProbeReason
            );
        }
        VulkanWin32ExternalSemaphoreProbe.ExportedSemaphore exportedSemaphore = null;
        try {
            exportedSemaphore = VulkanWin32ExternalSemaphoreProbe.exportSemaphore(device);
            return OpenGlVulkanExternalSemaphoreProbe.importExternalSemaphore(exportedSemaphore);
        } catch (RuntimeException | LinkageError | OutOfMemoryError ex) {
            return RtCore.OpenGlExternalSemaphoreInteropProbe.failed(
                    failureReason(ex),
                    0,
                    false,
                    false,
                    exportedSemaphore != null && exportedSemaphore.handleClosed(),
                    0
            );
        } finally {
            if (exportedSemaphore != null) {
                exportedSemaphore.close();
            }
        }
    }

    private static String failureReason(Throwable failure) {
        return failure.getClass().getSimpleName() + ": " + Objects.toString(failure.getMessage(), "");
    }
}
