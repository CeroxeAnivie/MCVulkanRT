package top.ceroxe.mcvulkanrt;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import top.ceroxe.mcvulkanrt.integration.authority.McAuthorityFabricBindings;
import top.ceroxe.mcvulkanrt.integration.authority.McAuthorityObserverReporter;
import top.ceroxe.mcvulkanrt.integration.lifecycle.RtRendererLifecycle;
import top.ceroxe.mcvulkanrt.integration.frame.RtFrameGateway;
import top.ceroxe.mcvulkanrt.integration.frame.RtFrameRuntime;
import top.ceroxe.mcvulkanrt.integration.scene.RtSceneApplyGateway;

import java.util.concurrent.atomic.AtomicReference;

/** Fabric-owned process boundary for the renderer lifecycle. */
public final class MCVulkanRTClient implements ClientModInitializer {
    private static final AtomicReference<RtRendererLifecycle> ACTIVE = new AtomicReference<>();

    @Override
    public void onInitializeClient() {
        RtRendererLifecycle lifecycle = RtRendererLifecycle.production();
        if (!ACTIVE.compareAndSet(null, lifecycle)) {
            throw new IllegalStateException("MCVulkanRT client lifecycle was initialized twice");
        }

        Thread shutdownHook = Thread.ofPlatform()
                .name("mcvulkanrt-renderer-shutdown")
                .unstarted(MCVulkanRTClient::shutdownRenderer);
        try {
            McAuthorityFabricBindings.install(RtSceneApplyGateway.lifecycle(lifecycle));
            RtFrameRuntime.install(RtFrameGateway.lifecycle(lifecycle));
            Runtime.getRuntime().addShutdownHook(shutdownHook);
            ClientLifecycleEvents.CLIENT_STOPPING.register(client -> {
                RtFrameRuntime.close();
                McAuthorityObserverReporter.reportFinal();
                shutdownRenderer();
            });
            lifecycle.startAsync();
        } catch (Throwable initializationFailure) {
            shutdownRenderer();
            if (ACTIVE.get() == null) removeShutdownHook(shutdownHook);
            throw initializationFailure;
        }
    }

    private static void shutdownRenderer() {
        // G9 may own a completed external-image lease. Retire it before G8/G7 and the Provider.
        RtFrameRuntime.close();
        RtRendererLifecycle lifecycle = ACTIVE.get();
        if (lifecycle != null
                && lifecycle.closeAndAwait(RtRendererLifecycle.DEFAULT_CLOSE_TIMEOUT)) {
            // A timeout or interruption retains the owner so the later JVM shutdown path can
            // wait again. Only mechanically proven cleanup may release the process reference.
            ACTIVE.compareAndSet(lifecycle, null);
        }
    }

    private static void removeShutdownHook(Thread shutdownHook) {
        try {
            Runtime.getRuntime().removeShutdownHook(shutdownHook);
        } catch (IllegalStateException | SecurityException ignored) {
            // The JVM is already executing shutdown hooks; idempotent close remains authoritative.
        }
    }
}
