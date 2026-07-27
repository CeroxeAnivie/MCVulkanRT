package top.ceroxe.mcvulkanrt.integration.presentation;

import com.mojang.blaze3d.vulkan.VulkanDevice;
import top.ceroxe.mcvulkanrt.integration.scene.RtTakeoverHud;
import top.ceroxe.rt.renderer.api.interop.vulkan.GpuFrameLease;

import java.util.concurrent.atomic.AtomicReference;

/** Process publication point between G9 completed leases and the Minecraft Vulkan surface. */
public final class RtPresentationRuntime {
    private static final AtomicReference<RtVulkanLeasePresenter> ACTIVE = new AtomicReference<>();

    private RtPresentationRuntime() {
    }

    public static void install() {
        RtVulkanLeasePresenter presenter = new RtVulkanLeasePresenter();
        if (!ACTIVE.compareAndSet(null, presenter)) {
            throw new IllegalStateException("G10 presentation runtime was installed twice");
        }
        try {
            RtTakeoverHud.activatePresentationOwner();
        } catch (Throwable failure) {
            ACTIVE.compareAndSet(presenter, null);
            presenter.close();
            throw failure;
        }
        RtPresentationReporter.installed();
    }

    public static boolean accept(GpuFrameLease lease) {
        RtVulkanLeasePresenter presenter = ACTIVE.getAcquire();
        return presenter != null && presenter.accept(lease);
    }

    public static boolean blit(
            VulkanDevice device,
            long swapchainImage,
            int swapchainFormat,
            int swapchainWidth,
            int swapchainHeight,
            long acquireSemaphore,
            long presentSemaphore
    ) {
        RtVulkanLeasePresenter presenter = ACTIVE.getAcquire();
        return presenter != null && presenter.blit(
                device, swapchainImage, swapchainFormat, swapchainWidth, swapchainHeight,
                acquireSemaphore, presentSemaphore
        );
    }

    public static void maintenance() {
        RtVulkanLeasePresenter presenter = ACTIVE.getAcquire();
        if (presenter != null) presenter.maintenance();
    }

    public static void surfacePresented(boolean success) {
        RtVulkanLeasePresenter presenter = ACTIVE.getAcquire();
        if (presenter != null) presenter.surfacePresented(success);
    }

    public static void semanticBlocked(boolean blocked) {
        RtVulkanLeasePresenter presenter = ACTIVE.getAcquire();
        if (presenter != null) presenter.semanticBlocked(blocked);
    }

    public static RtPresentationGateSnapshot snapshot() {
        RtVulkanLeasePresenter presenter = ACTIVE.getAcquire();
        return presenter == null ? null : presenter.snapshot();
    }

    public static void close() {
        RtVulkanLeasePresenter presenter = ACTIVE.getAcquire();
        if (presenter == null) return;
        boolean closed = false;
        try {
            presenter.close();
            closed = true;
            ACTIVE.compareAndSet(presenter, null);
        } finally {
            if (closed) {
                RtPresentationReporter.finalReport(presenter.snapshot());
                RtTakeoverHud.deactivatePresentationOwner();
            }
        }
    }
}
