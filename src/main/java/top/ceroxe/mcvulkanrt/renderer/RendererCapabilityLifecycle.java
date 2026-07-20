package top.ceroxe.mcvulkanrt.renderer;

import com.mojang.blaze3d.systems.RenderSystem;
import top.ceroxe.mcvulkanrt.MCVulkanRT;
import top.ceroxe.mcvulkanrt.diagnostics.VulkanRtCapabilityProbe;
import top.ceroxe.mcvulkanrt.renderer.rt.runtime.RtCore;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Owns the asynchronous Vulkan capability audit and its render-thread handoff.
 *
 * <p>Capability enumeration may run away from Minecraft's render thread, but
 * accepting the result can open resources on Minecraft's borrowed Vulkan
 * device. Keeping both halves in one owner makes that thread boundary explicit
 * and prevents lifecycle flags from leaking into frame orchestration.</p>
 */
final class RendererCapabilityLifecycle implements AutoCloseable {
    private static final String DELAY_FRAMES_PROPERTY = "mcvulkanrt.vulkanCapabilityProbe.delayFrames";
    private static final String DISABLED_PROPERTY = "mcvulkanrt.disableVulkanRtCapabilityProbe";
    private static final long DELAY_FRAMES = nonNegativeLongProperty(DELAY_FRAMES_PROPERTY, 0L);

    private final AtomicReference<RendererState> rendererState;
    private final RtCore rtCore;
    private final AtomicBoolean scheduled = new AtomicBoolean();
    private final AtomicBoolean closed = new AtomicBoolean();
    private final AtomicReference<VulkanRtCapabilityProbe.Result> publishedCapability = new AtomicReference<>();
    private final AtomicReference<VulkanRtCapabilityProbe.Result> pendingRenderThreadCapability =
            new AtomicReference<>();
    private volatile Thread probeThread;

    RendererCapabilityLifecycle(AtomicReference<RendererState> rendererState, RtCore rtCore) {
        this.rendererState = Objects.requireNonNull(rendererState, "rendererState");
        this.rtCore = Objects.requireNonNull(rtCore, "rtCore");
    }

    VulkanRtCapabilityProbe.Result publishedCapability() {
        return publishedCapability.get();
    }

    void maybeStart(long frameEnds) {
        if (frameEnds < DELAY_FRAMES) {
            return;
        }
        start("frameEndDelaySatisfied");
    }

    private void start(String reason) {
        if (closed.get() || Boolean.getBoolean(DISABLED_PROPERTY)) {
            return;
        }
        if (rendererState.get() != RendererState.READY_FOR_AUDIT || !scheduled.compareAndSet(false, true)) {
            return;
        }
        if (!rendererState.compareAndSet(RendererState.READY_FOR_AUDIT, RendererState.VULKAN_CAPABILITY_PROBE)) {
            scheduled.set(false);
            return;
        }

        Thread worker = new Thread(this::capture, "MCVulkanRT-VulkanCapabilityProbe");
        worker.setDaemon(true);
        worker.setPriority(Thread.NORM_PRIORITY);
        probeThread = worker;
        MCVulkanRT.LOGGER.info(
                "vulkan rt capability probe scheduled: reason={}, delayFrames={}",
                reason,
                DELAY_FRAMES
        );
        worker.start();
    }

    private void capture() {
        VulkanRtCapabilityProbe.Result result = VulkanRtCapabilityProbe.capture();
        if (closed.get()) {
            return;
        }
        pendingRenderThreadCapability.set(result);
        MCVulkanRT.LOGGER.info(
                "vulkan rt capability probe published for Render thread activation: hardwareReady={}, summary={}",
                result.hardwareRayTracingReady(),
                result.summary()
        );
    }

    /**
     * Activates a captured capability only on Minecraft's render owner.
     * Re-publishing before throwing preserves the result if a caller violates
     * the boundary and a later valid frame-end retries it.
     */
    void consumePendingOnRenderThread() {
        VulkanRtCapabilityProbe.Result result = pendingRenderThreadCapability.getAndSet(null);
        if (result == null || closed.get()) {
            return;
        }
        if (!RenderSystem.isOnRenderThread()) {
            pendingRenderThreadCapability.compareAndSet(null, result);
            throw new IllegalStateException("borrowed Vulkan backend activation must run on Minecraft Render thread");
        }

        publishedCapability.set(result);
        rtCore.acceptCapability(result);
        RendererState nextState = switch (rtCore.state()) {
            case READY_FOR_SCENE_UPDATES -> RendererState.VULKAN_RT_CAPABLE;
            case DISABLED_BACKEND_FAILURE -> RendererState.DISABLED_BACKEND_FAILURE;
            default -> RendererState.DISABLED_UNSUPPORTED;
        };
        if (rendererState.compareAndSet(RendererState.VULKAN_CAPABILITY_PROBE, nextState)) {
            MCVulkanRT.LOGGER.info(
                    "deferred Vulkan RT capability probe activated on Render thread: state={}, {}, {}",
                    nextState,
                    result.summary(),
                    rtCore.summary().asLogFragment()
            );
        } else if (rendererState.get() != RendererState.CLOSED) {
            MCVulkanRT.LOGGER.info(
                    "deferred Vulkan RT capability probe activated after state transition: state={}, {}, {}",
                    rendererState.get(),
                    result.summary(),
                    rtCore.summary().asLogFragment()
            );
        }
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        pendingRenderThreadCapability.set(null);
        probeThread = null;
    }

    private static long nonNegativeLongProperty(String name, long defaultValue) {
        if (defaultValue < 0L) {
            throw new IllegalArgumentException("defaultValue must be non-negative");
        }
        String value = System.getProperty(name);
        if (value == null || value.isBlank()) {
            return defaultValue;
        }
        try {
            long parsed = Long.parseLong(value);
            return parsed >= 0L ? parsed : defaultValue;
        } catch (NumberFormatException ignored) {
            return defaultValue;
        }
    }
}
