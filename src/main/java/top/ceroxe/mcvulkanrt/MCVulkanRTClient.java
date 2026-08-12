package top.ceroxe.mcvulkanrt;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import top.ceroxe.mcvulkanrt.integration.api.RtRendererApiSceneRuntime;
import top.ceroxe.mcvulkanrt.integration.lifecycle.RtRendererLifecycle;
import top.ceroxe.mcvulkanrt.integration.frame.RtFrameGateway;
import top.ceroxe.mcvulkanrt.integration.presentation.RtPresentationRuntime;
import top.ceroxe.mcvulkanrt.integration.api.RtSceneApplyGateway;
import top.ceroxe.mcvulkanrt.integration.capture.RtPreparedGeometryRuntime;
import top.ceroxe.mcvulkanrt.integration.environment.RtCaptureFirstFrameEnvironmentRuntime;
import top.ceroxe.mcvulkanrt.integration.smoke.RtSmokeLifecycle;

import java.util.concurrent.atomic.AtomicReference;
import java.time.Duration;

/** Fabric-owned process boundary for the renderer lifecycle. */
public final class MCVulkanRTClient implements ClientModInitializer {
    public static final String G0_RUNTIME_ISOLATION_MARKER =
            "MCVulkanRT capture-first runtime isolation: profile=CAPTURE_ONLY, "
                    + "legacyOwnersInstalled=false, rendererOwnerInstalled=false";
    public static final String G5_RUNTIME_ISOLATION_MARKER =
            "MCVulkanRT G5 runtime isolation: profile=PROVIDER_ONLY, "
                    + "rendererOwnerInstalled=true, captureFirstOwnersInstalled=true, "
                    + "legacyAuthorityOwnersInstalled=false, "
                    + "providerOwnerEnabled=" + RtRendererApiSceneRuntime.providerEnabled()
                    + ", framePresentationOwnersInstalled=false, "
                    + "downstreamOwnersInstalled=false";
    public static final String G6_RUNTIME_ISOLATION_MARKER =
            "MCVulkanRT G6 runtime isolation: profile=WORLD_COMPOSITION, "
                    + "rendererOwnerInstalled=true, resourceOwnersInstalled=true, "
                    + "finalGeometryCaptureInstalled=true, legacyDynamicOwnersInstalled=false, "
                    + "providerOwnerEnabled="
                    + RtRendererApiSceneRuntime.providerEnabled()
                    + ", presentationOwnerInstalled=true, worldLayerCompositionInstalled=true, "
                    + "vanillaPostWorldReplay=true, downstreamOwnersInstalled=false";
    private static final Logger LOGGER = LoggerFactory.getLogger("MCVulkanRT/Gate");
    private static final AtomicReference<RuntimeOwner> ACTIVE = new AtomicReference<>();

    @Override
    public void onInitializeClient() {
        RtClientRuntimeProfile profile = RtClientRuntimeProfile.current();
        profile.initialize(
                () -> LOGGER.info("MCVulkanRT capture-first API surface installed"),
                this::installProviderRuntime,
                this::installWorldCompositionRuntime
        );
        if (profile == RtClientRuntimeProfile.CAPTURE_ONLY) {
            LOGGER.info(G0_RUNTIME_ISOLATION_MARKER);
        } else if (profile == RtClientRuntimeProfile.G5_PROVIDER_ONLY) {
            LOGGER.info(G5_RUNTIME_ISOLATION_MARKER);
        } else if (profile == RtClientRuntimeProfile.G6_WORLD_COMPOSITION) {
            LOGGER.info(G6_RUNTIME_ISOLATION_MARKER);
        }
    }

    private void installProviderRuntime() {
        installRendererRuntime(RuntimeTopology.PROVIDER_ONLY);
    }

    private void installWorldCompositionRuntime() {
        installRendererRuntime(RuntimeTopology.WORLD_COMPOSITION);
    }

    private void installRendererRuntime(RuntimeTopology topology) {
        RtRendererLifecycle lifecycle = RtRendererLifecycle.production();
        RuntimeOwner owner = new RuntimeOwner(lifecycle, topology);
        if (!ACTIVE.compareAndSet(null, owner)) {
            throw new IllegalStateException("MCVulkanRT client lifecycle was initialized twice");
        }

        Thread shutdownHook = Thread.ofPlatform()
                .name("mcvulkanrt-renderer-shutdown")
                .unstarted(() -> shutdownRenderer(true));
        try {
            if (topology == RuntimeTopology.PROVIDER_ONLY) {
                if (RtRendererApiSceneRuntime.providerEnabled()) {
                    RtRendererApiSceneRuntime.installProvider(
                            RtSceneApplyGateway.lifecycle(lifecycle),
                            RtFrameGateway.lifecycle(lifecycle)
                    );
                }
            } else if (topology == RuntimeTopology.WORLD_COMPOSITION) {
                if (!RtRendererApiSceneRuntime.providerEnabled()) {
                    throw new IllegalStateException(
                            "G6 world composition requires capture-first API Provider switches"
                    );
                }
                RtPresentationRuntime.install();
                // G6 remains blocked until the first image-gated terrain/prepared closure has
                // been translated and accepted by the Provider.  Installing the presenter alone
                // is not evidence that a complete RT world exists.
                RtPresentationRuntime.readinessBlocked(true);
                RtRendererApiSceneRuntime.installProvider(
                        RtSceneApplyGateway.lifecycle(lifecycle),
                        RtFrameGateway.lifecycle(lifecycle),
                        RtPresentationRuntime::accept
                );
            }
            Runtime.getRuntime().addShutdownHook(shutdownHook);
            ClientLifecycleEvents.CLIENT_STOPPING.register(client -> shutdownRenderer(false));
            // The capture-first profiles do not install the retired authority Fabric bindings.
            // Register the opt-in smoke lifecycle at the active renderer boundary so a G5/G6 run
            // still enters third-person workload mode and closes through Minecraft's own client
            // stop path. The callback is inert unless the smoke property is explicitly present.
            net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents.END_CLIENT_TICK
                    .register(RtSmokeLifecycle::tick);
            // RendererBootstrap may need the client-owned Vulkan device and surface. Starting from
            // onInitializeClient races Minecraft graphics construction and turns a recoverable
            // startup ordering issue into a terminal OPEN_FAILED epoch. CLIENT_STARTED is the
            // first Fabric lifecycle boundary where those resources are owned by the client.
            ClientLifecycleEvents.CLIENT_STARTED.register(client -> lifecycle.startAsync());
        } catch (Throwable initializationFailure) {
            try {
                shutdownRenderer(false);
            } catch (RuntimeException shutdownFailure) {
                initializationFailure.addSuppressed(shutdownFailure);
            }
            if (ACTIVE.get() == null) removeShutdownHook(shutdownHook);
            throw initializationFailure;
        }
    }

    private static void shutdownRenderer(boolean fromShutdownHook) {
        RuntimeException failure = null;
        RuntimeOwner owner = ACTIVE.get();
        if (owner == null) return;
        if (owner.topology() == RuntimeTopology.WORLD_COMPOSITION) {
            RtPreparedGeometryRuntime.close();
            // Presentation owns imported leases, so teardown follows the ownership chain backwards.
            try {
                RtPresentationRuntime.close();
            } catch (RuntimeException closeFailure) {
                failure = closeFailure;
            }
        }
        if (owner.topology().installsCaptureFirstEnvironment()) {
            RtCaptureFirstFrameEnvironmentRuntime.close();
        }
        if (owner.topology().installsProviderOwner()) {
            if (!RtRendererApiSceneRuntime.closeProviderAndAwait(Duration.ofSeconds(5))) {
                failure = accumulate(
                        failure,
                        new IllegalStateException("G5 Provider handoff cleanup did not complete")
                );
            }
        }
        boolean lifecycleClosed = owner.lifecycle().closeAndAwait(
                RtRendererLifecycle.DEFAULT_CLOSE_TIMEOUT);
        if (!lifecycleClosed) {
            failure = accumulate(
                    failure,
                    new IllegalStateException("renderer lifecycle cleanup did not complete")
            );
        }
        if (lifecycleClosed && failure == null) {
            // A timeout, interruption, or downstream failure retains the complete owner topology
            // so the later JVM shutdown path can retry every unproven cleanup step.
            ACTIVE.compareAndSet(owner, null);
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

    private enum RuntimeTopology {
        LIFECYCLE_ONLY,
        PROVIDER_ONLY,
        WORLD_COMPOSITION;

        boolean installsProviderOwner() {
            return this == PROVIDER_ONLY || this == WORLD_COMPOSITION;
        }

        boolean installsCaptureFirstEnvironment() {
            return this == PROVIDER_ONLY || this == WORLD_COMPOSITION;
        }
    }

    private static final class RuntimeOwner {
        private final RtRendererLifecycle lifecycle;
        private final RuntimeTopology topology;
        private RuntimeOwner(RtRendererLifecycle lifecycle, RuntimeTopology topology) {
            this.lifecycle = lifecycle;
            this.topology = topology;
        }

        RtRendererLifecycle lifecycle() {
            return lifecycle;
        }

        RuntimeTopology topology() {
            return topology;
        }

    }
}
