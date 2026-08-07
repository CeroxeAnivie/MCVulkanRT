package top.ceroxe.mcvulkanrt;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import top.ceroxe.mcvulkanrt.integration.authority.McAuthorityFabricBindings;
import top.ceroxe.mcvulkanrt.integration.authority.McAuthorityObserverReporter;
import top.ceroxe.mcvulkanrt.integration.lifecycle.RtRendererLifecycle;
import top.ceroxe.mcvulkanrt.integration.frame.RtFrameGateway;
import top.ceroxe.mcvulkanrt.integration.frame.RtFrameRuntime;
import top.ceroxe.mcvulkanrt.integration.presentation.RtPresentationRuntime;
import top.ceroxe.mcvulkanrt.integration.scene.RtSceneApplyGateway;
import top.ceroxe.mcvulkanrt.integration.semantic.RtRendererReferenceReporter;

import java.util.concurrent.atomic.AtomicReference;

/** Fabric-owned process boundary for the renderer lifecycle. */
public final class MCVulkanRTClient implements ClientModInitializer {
    public static final String G0_RUNTIME_ISOLATION_MARKER =
            "MCVulkanRT G0 runtime isolation: profile=REFERENCE_ONLY, downstreamOwnersInstalled=false";

    private static final Logger LOGGER = LoggerFactory.getLogger("MCVulkanRT/G0");
    private static final AtomicReference<RtRendererLifecycle> ACTIVE = new AtomicReference<>();

    @Override
    public void onInitializeClient() {
        RtClientRuntimeProfile profile = RtClientRuntimeProfile.current();
        profile.initialize(RtRendererReferenceReporter::reportInstalled, this::installProductionRuntime);
        if (profile == RtClientRuntimeProfile.G0_REFERENCE_ONLY) {
            LOGGER.info(G0_RUNTIME_ISOLATION_MARKER);
        }
    }

    private void installProductionRuntime() {
        RtRendererLifecycle lifecycle = RtRendererLifecycle.production();
        if (!ACTIVE.compareAndSet(null, lifecycle)) {
            throw new IllegalStateException("MCVulkanRT client lifecycle was initialized twice");
        }

        Thread shutdownHook = Thread.ofPlatform()
                .name("mcvulkanrt-renderer-shutdown")
                .unstarted(MCVulkanRTClient::shutdownRenderer);
        try {
            McAuthorityFabricBindings.install(RtSceneApplyGateway.lifecycle(lifecycle));
            RtFrameRuntime.install(RtFrameGateway.lifecycle(lifecycle), RtPresentationRuntime::accept);
            RtPresentationRuntime.install();
            Runtime.getRuntime().addShutdownHook(shutdownHook);
            ClientLifecycleEvents.CLIENT_STOPPING.register(client -> {
                McAuthorityObserverReporter.reportFinal();
                shutdownRenderer();
            });
            // RendererBootstrap may need the client-owned Vulkan device and surface. Starting from
            // onInitializeClient races Minecraft graphics construction and turns a recoverable
            // startup ordering issue into a terminal OPEN_FAILED epoch. CLIENT_STARTED is the
            // first Fabric lifecycle boundary where those resources are owned by the client.
            ClientLifecycleEvents.CLIENT_STARTED.register(client -> lifecycle.startAsync());
        } catch (Throwable initializationFailure) {
            shutdownRenderer();
            if (ACTIVE.get() == null) removeShutdownHook(shutdownHook);
            throw initializationFailure;
        }
    }

    private static void shutdownRenderer() {
        RuntimeException failure = null;
        // G10 owns leases transferred by G9, so teardown follows the ownership chain backwards.
        try {
            RtPresentationRuntime.close();
        } catch (RuntimeException closeFailure) {
            failure = closeFailure;
        }
        try {
            RtFrameRuntime.close();
        } catch (RuntimeException closeFailure) {
            failure = accumulate(failure, closeFailure);
        }
        RtRendererLifecycle lifecycle = ACTIVE.get();
        if (lifecycle != null
                && lifecycle.closeAndAwait(RtRendererLifecycle.DEFAULT_CLOSE_TIMEOUT)) {
            // A timeout or interruption retains the owner so the later JVM shutdown path can
            // wait again. Only mechanically proven cleanup may release the process reference.
            ACTIVE.compareAndSet(lifecycle, null);
        }
        if (failure != null) throw failure;
    }

    private static RuntimeException accumulate(RuntimeException current, RuntimeException next) {
        if (current == null) return next;
        current.addSuppressed(next);
        return current;
    }

    private static void removeShutdownHook(Thread shutdownHook) {
        try {
            Runtime.getRuntime().removeShutdownHook(shutdownHook);
        } catch (IllegalStateException | SecurityException ignored) {
            // The JVM is already executing shutdown hooks; idempotent close remains authoritative.
        }
    }
}
