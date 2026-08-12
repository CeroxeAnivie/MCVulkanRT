package top.ceroxe.mcvulkanrt.integration.presentation;

import com.mojang.blaze3d.systems.GpuDevice;
import com.mojang.blaze3d.vulkan.VulkanDevice;
import com.mojang.blaze3d.vulkan.VulkanGpuTexture;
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

    public static boolean composeWorld(
            GpuDevice gpuDevice,
            VulkanDevice device,
            VulkanGpuTexture mainTarget
    ) {
        RtVulkanLeasePresenter presenter = ACTIVE.getAcquire();
        return presenter != null && presenter.composeWorld(gpuDevice, device, mainTarget);
    }

    public static void compositionUnavailable(String reason) {
        RtVulkanLeasePresenter presenter = ACTIVE.getAcquire();
        if (presenter != null) presenter.compositionUnavailable(reason);
    }

    /** Records completion of the vanilla display-space replay paired with one RT composition. */
    public static void postWorldPresentationReplayed() {
        RtVulkanLeasePresenter presenter = ACTIVE.getAcquire();
        if (presenter != null) presenter.postWorldPresentationReplayed();
    }

    public static void maintenance() {
        RtVulkanLeasePresenter presenter = ACTIVE.getAcquire();
        if (presenter != null) presenter.maintenance();
    }

    public static void surfacePresented(boolean success) {
        RtVulkanLeasePresenter presenter = ACTIVE.getAcquire();
        if (presenter != null) presenter.surfacePresented(success);
    }

    public static void readinessBlocked(boolean blocked) {
        RtVulkanLeasePresenter presenter = ACTIVE.getAcquire();
        if (presenter != null) presenter.semanticBlocked(blocked);
    }

    /** Compatibility name for G9 callers; readiness now includes the G12 initial cutover gate. */
    public static void semanticBlocked(boolean blocked) {
        readinessBlocked(blocked);
    }

    public static boolean isReadinessBlocked() {
        RtVulkanLeasePresenter presenter = ACTIVE.getAcquire();
        return presenter == null || presenter.semanticBlocked();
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
