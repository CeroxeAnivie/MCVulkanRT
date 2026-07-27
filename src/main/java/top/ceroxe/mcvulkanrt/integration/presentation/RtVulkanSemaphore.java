package top.ceroxe.mcvulkanrt.integration.presentation;

import org.lwjgl.PointerBuffer;
import org.lwjgl.system.JNI;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.KHRExternalSemaphoreWin32;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VK11;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkExportSemaphoreCreateInfo;
import org.lwjgl.vulkan.VkImportSemaphoreWin32HandleInfoKHR;
import org.lwjgl.vulkan.VkSemaphoreCreateInfo;
import org.lwjgl.vulkan.VkSemaphoreGetWin32HandleInfoKHR;
import org.lwjgl.vulkan.VkSemaphoreTypeCreateInfo;
import top.ceroxe.rt.renderer.api.interop.vulkan.GpuFrameLease;

import java.nio.LongBuffer;

/** Native semaphore owners for producer-acquire waits and consumer-completion signals. */
final class RtVulkanSemaphore {
    static final int HANDLE_TYPE = VK11.VK_EXTERNAL_SEMAPHORE_HANDLE_TYPE_OPAQUE_WIN32_BIT;

    private RtVulkanSemaphore() {
    }

    static ImportedAcquire importAcquire(VkDevice device, GpuFrameLease.AcquireSignal signal) {
        GpuFrameLease.ExportedNativeHandle<GpuFrameLease.VulkanSemaphoreHandleType> owner =
                signal.handle();
        if (owner.handleType().value() != HANDLE_TYPE) {
            throw new UnsupportedOperationException("G10 requires OPAQUE_WIN32 acquire semaphores");
        }
        if (owner.importDisposition() != GpuFrameLease.ImportDisposition.CALLER_RETAINS_HANDLE) {
            throw new UnsupportedOperationException("OPAQUE_WIN32 semaphore handle must remain caller-owned");
        }
        long win32Handle = owner.value();
        if (!RtWin32Handle.valid(win32Handle)) {
            throw new IllegalArgumentException("acquire signal contains an invalid Win32 handle");
        }
        long importFunction = device.getCapabilities().vkImportSemaphoreWin32HandleKHR;
        if (importFunction == 0L) {
            throw new UnsupportedOperationException("VK_KHR_external_semaphore_win32 is unavailable");
        }

        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkSemaphoreCreateInfo createInfo = VkSemaphoreCreateInfo.calloc(stack).sType$Default();
            if (signal.kind() == GpuFrameLease.SemaphoreKind.TIMELINE) {
                VkSemaphoreTypeCreateInfo timeline = VkSemaphoreTypeCreateInfo.calloc(stack)
                        .sType$Default()
                        .semaphoreType(VK12.VK_SEMAPHORE_TYPE_TIMELINE)
                        .initialValue(0L);
                createInfo.pNext(timeline.address());
            }
            LongBuffer result = stack.longs(0L);
            checkVk(VK10.vkCreateSemaphore(device, createInfo, null, result),
                    "vkCreateSemaphore.acquireImport");
            long semaphore = result.get(0);
            try {
                VkImportSemaphoreWin32HandleInfoKHR importInfo =
                        VkImportSemaphoreWin32HandleInfoKHR.calloc(stack)
                                .sType$Default()
                                .semaphore(semaphore)
                                .flags(0)
                                .handleType(owner.handleType().value())
                                .handle(win32Handle);
                checkVk(JNI.callPPI(device.address(), importInfo.address(), importFunction),
                        "vkImportSemaphoreWin32HandleKHR.acquire");
                if (!owner.markImported()) {
                    throw new IllegalStateException("fresh acquire semaphore handle was already imported");
                }
                // OPAQUE_WIN32 imports retain the caller's NT handle. Discharge that independent
                // owner immediately; the imported VkSemaphore remains valid until GPU retirement.
                owner.close();
                ImportedAcquire imported = new ImportedAcquire(
                        device, semaphore, signal.kind(), signal.timelineValue()
                );
                semaphore = 0L;
                return imported;
            } finally {
                if (semaphore != 0L) VK10.vkDestroySemaphore(device, semaphore, null);
            }
        }
    }

    static ExportedCompletion exportCompletion(VkDevice device) {
        if (device.getCapabilities().vkGetSemaphoreWin32HandleKHR == 0L) {
            throw new UnsupportedOperationException("VK_KHR_external_semaphore_win32 is unavailable");
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkExportSemaphoreCreateInfo exportInfo = VkExportSemaphoreCreateInfo.calloc(stack)
                    .sType$Default()
                    .handleTypes(HANDLE_TYPE);
            VkSemaphoreCreateInfo createInfo = VkSemaphoreCreateInfo.calloc(stack)
                    .sType$Default()
                    .pNext(exportInfo.address());
            LongBuffer result = stack.longs(0L);
            checkVk(VK10.vkCreateSemaphore(device, createInfo, null, result),
                    "vkCreateSemaphore.consumerCompletion");
            long semaphore = result.get(0);
            long win32Handle = 0L;
            try {
                VkSemaphoreGetWin32HandleInfoKHR handleInfo =
                        VkSemaphoreGetWin32HandleInfoKHR.calloc(stack)
                                .sType$Default()
                                .semaphore(semaphore)
                                .handleType(HANDLE_TYPE);
                PointerBuffer handle = stack.mallocPointer(1);
                checkVk(KHRExternalSemaphoreWin32.vkGetSemaphoreWin32HandleKHR(
                        device, handleInfo, handle
                ), "vkGetSemaphoreWin32HandleKHR.consumerCompletion");
                win32Handle = handle.get(0);
                if (!RtWin32Handle.valid(win32Handle)) {
                    throw new IllegalStateException("Vulkan exported an invalid completion handle");
                }
                ExportedCompletion exported = new ExportedCompletion(device, semaphore, win32Handle);
                semaphore = 0L;
                win32Handle = 0L;
                return exported;
            } finally {
                if (win32Handle != 0L) RtWin32Handle.close(win32Handle, "unpublished completion semaphore");
                if (semaphore != 0L) VK10.vkDestroySemaphore(device, semaphore, null);
            }
        }
    }

    private static void checkVk(int result, String operation) {
        if (result != VK10.VK_SUCCESS) {
            throw new IllegalStateException(operation + " failed with VkResult " + result);
        }
    }

    static final class ImportedAcquire implements AutoCloseable {
        private final VkDevice device;
        private final GpuFrameLease.SemaphoreKind kind;
        private final long value;
        private long semaphore;

        private ImportedAcquire(
                VkDevice device,
                long semaphore,
                GpuFrameLease.SemaphoreKind kind,
                long value
        ) {
            this.device = device;
            this.semaphore = semaphore;
            this.kind = kind;
            this.value = value;
        }

        long semaphore() {
            if (semaphore == 0L) throw new IllegalStateException("imported acquire semaphore is closed");
            return semaphore;
        }

        long value() {
            return kind == GpuFrameLease.SemaphoreKind.BINARY ? 0L : value;
        }

        @Override
        public void close() {
            if (semaphore == 0L) return;
            VK10.vkDestroySemaphore(device, semaphore, null);
            semaphore = 0L;
        }
    }

    static final class ExportedCompletion implements AutoCloseable {
        private final VkDevice device;
        private long semaphore;
        private long win32Handle;

        private ExportedCompletion(VkDevice device, long semaphore, long win32Handle) {
            this.device = device;
            this.semaphore = semaphore;
            this.win32Handle = win32Handle;
        }

        long semaphore() {
            if (semaphore == 0L) throw new IllegalStateException("completion semaphore is closed");
            return semaphore;
        }

        GpuFrameLease.ExternalSemaphoreSignal signal() {
            if (win32Handle == 0L) throw new IllegalStateException("completion handle is closed");
            return new GpuFrameLease.ExternalSemaphoreSignal(
                    win32Handle,
                    new GpuFrameLease.VulkanSemaphoreHandleType(HANDLE_TYPE),
                    GpuFrameLease.SemaphoreKind.BINARY,
                    0L,
                    GpuFrameLease.ImportDisposition.CALLER_RETAINS_HANDLE
            );
        }

        void closeWin32Handle() {
            long handle = win32Handle;
            if (handle == 0L) return;
            RtWin32Handle.close(handle, "consumer completion semaphore");
            win32Handle = 0L;
        }

        @Override
        public void close() {
            RuntimeException failure = null;
            try {
                closeWin32Handle();
            } catch (RuntimeException closeFailure) {
                failure = closeFailure;
            }
            if (semaphore != 0L) VK10.vkDestroySemaphore(device, semaphore, null);
            semaphore = 0L;
            if (failure != null) throw failure;
        }
    }
}
