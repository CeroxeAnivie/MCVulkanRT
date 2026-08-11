package top.ceroxe.mcvulkanrt;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import top.ceroxe.mcvulkanrt.integration.authority.McAuthorityFabricBindings;
import top.ceroxe.mcvulkanrt.integration.authority.McAuthorityObservers;
import top.ceroxe.mcvulkanrt.integration.api.RtRendererApiSceneRuntime;
import top.ceroxe.mcvulkanrt.integration.lifecycle.RtRendererLifecycle;
import top.ceroxe.mcvulkanrt.integration.frame.RtFrameGateway;
import top.ceroxe.mcvulkanrt.integration.frame.RtFrameRuntime;
import top.ceroxe.mcvulkanrt.integration.presentation.RtPresentationRuntime;
import top.ceroxe.mcvulkanrt.integration.scene.RtSceneApplyGateway;
import top.ceroxe.mcvulkanrt.integration.semantic.RtRendererReferenceReporter;

import java.util.concurrent.atomic.AtomicReference;
import java.time.Duration;

/** Fabric-owned process boundary for the renderer lifecycle. */
public final class MCVulkanRTClient implements ClientModInitializer {
    public static final String G0_RUNTIME_ISOLATION_MARKER =
            "MCVulkanRT G0 runtime isolation: profile=REFERENCE_ONLY, downstreamOwnersInstalled=false";
    public static final String G1_RUNTIME_ISOLATION_MARKER =
            "MCVulkanRT G1 runtime isolation: profile=LIFECYCLE_ONLY, "
                    + "rendererOwnerInstalled=true, minecraftHooksInstalled=false";
    public static final String G2_RUNTIME_ISOLATION_MARKER =
            "MCVulkanRT G2 runtime isolation: profile=AUTHORITY_ONLY, "
                    + "rendererOwnerInstalled=true, authorityObserversInstalled=true, "
                    + "downstreamOwnersInstalled=false";
    public static final String G3_RUNTIME_ISOLATION_MARKER =
            "MCVulkanRT G3 runtime isolation: profile=REGISTRY_ONLY, "
                    + "rendererOwnerInstalled=true, authorityObserversInstalled=true, "
                    + "registryInstalled=true, downstreamOwnersInstalled=false";
    public static final String G4_RUNTIME_ISOLATION_MARKER =
            "MCVulkanRT G4 runtime isolation: profile=CONTENT_DEPENDENCY_ONLY, "
                    + "rendererOwnerInstalled=true, authorityObserversInstalled=true, "
                    + "registryInstalled=true, contentDependencyInstalled=true, "
                    + "downstreamOwnersInstalled=false";
    public static final String G5_RUNTIME_ISOLATION_MARKER =
            "MCVulkanRT G5 runtime isolation: profile=SNAPSHOT_ONLY, "
                    + "rendererOwnerInstalled=true, authorityObserversInstalled=true, "
                    + "registryInstalled=true, contentDependencyInstalled=true, "
                    + "snapshotFactoryInstalled=true, liveCaptureAuditInstalled=true, "
                    + "providerOwnerEnabled=" + RtRendererApiSceneRuntime.providerEnabled()
                    + ", framePresentationOwnersInstalled=false, "
                    + "downstreamOwnersInstalled=false";
    public static final String G6_RUNTIME_ISOLATION_MARKER =
            "MCVulkanRT G6 runtime isolation: profile=SEMANTIC_ONLY, "
                    + "rendererOwnerInstalled=true, authorityObserversInstalled=true, "
                    + "registryInstalled=true, contentDependencyInstalled=true, "
                    + "snapshotFactoryInstalled=true, liveCaptureAuditInstalled=true, "
                    + "semanticGateInstalled=true, downstreamOwnersInstalled=false";
    public static final String G7_RUNTIME_ISOLATION_MARKER =
            "MCVulkanRT G7 runtime isolation: profile=ASSET_COMPILATION_ONLY, "
                    + "rendererOwnerInstalled=true, authorityObserversInstalled=true, "
                    + "registryInstalled=true, contentDependencyInstalled=true, "
                    + "snapshotFactoryInstalled=true, semanticGateInstalled=true, "
                    + "assetCompilationInstalled=true, sceneOwnerInstalled=false, "
                    + "frameOwnerInstalled=false, downstreamOwnersInstalled=false";

    private static final Logger LOGGER = LoggerFactory.getLogger("MCVulkanRT/Gate");
    private static final AtomicReference<RuntimeOwner> ACTIVE = new AtomicReference<>();

    @Override
    public void onInitializeClient() {
        RtClientRuntimeProfile profile = RtClientRuntimeProfile.current();
        profile.initialize(
                RtRendererReferenceReporter::reportInstalled,
                this::installLifecycleOnlyRuntime,
                this::installAuthorityOnlyRuntime,
                this::installRegistryOnlyRuntime,
                this::installContentDependencyOnlyRuntime,
                this::installSnapshotOnlyRuntime,
                this::installSemanticOnlyRuntime,
                this::installAssetCompilationOnlyRuntime,
                this::installProductionRuntime
        );
        if (profile == RtClientRuntimeProfile.G0_REFERENCE_ONLY) {
            LOGGER.info(G0_RUNTIME_ISOLATION_MARKER);
        } else if (profile == RtClientRuntimeProfile.G1_LIFECYCLE_ONLY) {
            LOGGER.info(G1_RUNTIME_ISOLATION_MARKER);
        } else if (profile == RtClientRuntimeProfile.G2_AUTHORITY_ONLY) {
            LOGGER.info(G2_RUNTIME_ISOLATION_MARKER);
        } else if (profile == RtClientRuntimeProfile.G3_REGISTRY_ONLY) {
            LOGGER.info(G3_RUNTIME_ISOLATION_MARKER);
        } else if (profile == RtClientRuntimeProfile.G4_CONTENT_DEPENDENCY_ONLY) {
            LOGGER.info(G4_RUNTIME_ISOLATION_MARKER);
        } else if (profile == RtClientRuntimeProfile.G5_SNAPSHOT_ONLY) {
            LOGGER.info(G5_RUNTIME_ISOLATION_MARKER);
        } else if (profile == RtClientRuntimeProfile.G6_SEMANTIC_ONLY) {
            LOGGER.info(G6_RUNTIME_ISOLATION_MARKER);
        } else if (profile == RtClientRuntimeProfile.G7_ASSET_COMPILATION_ONLY) {
            LOGGER.info(G7_RUNTIME_ISOLATION_MARKER);
        }
    }

    private void installLifecycleOnlyRuntime() {
        installRendererRuntime(RuntimeTopology.LIFECYCLE_ONLY);
    }

    private void installAuthorityOnlyRuntime() {
        installRendererRuntime(RuntimeTopology.AUTHORITY_ONLY);
    }

    private void installRegistryOnlyRuntime() {
        installRendererRuntime(RuntimeTopology.REGISTRY_ONLY);
    }

    private void installContentDependencyOnlyRuntime() {
        installRendererRuntime(RuntimeTopology.CONTENT_DEPENDENCY_ONLY);
    }

    private void installSnapshotOnlyRuntime() {
        installRendererRuntime(RuntimeTopology.SNAPSHOT_ONLY);
    }

    private void installSemanticOnlyRuntime() {
        installRendererRuntime(RuntimeTopology.SEMANTIC_ONLY);
    }

    private void installAssetCompilationOnlyRuntime() {
        installRendererRuntime(RuntimeTopology.ASSET_COMPILATION_ONLY);
    }

    private void installProductionRuntime() {
        installRendererRuntime(RuntimeTopology.PRODUCTION);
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
            if (topology == RuntimeTopology.AUTHORITY_ONLY) {
                McAuthorityFabricBindings.installObserverOnly();
            } else if (topology == RuntimeTopology.REGISTRY_ONLY) {
                McAuthorityFabricBindings.installRegistryOnly();
            } else if (topology == RuntimeTopology.CONTENT_DEPENDENCY_ONLY) {
                McAuthorityFabricBindings.installContentDependencyOnly();
            } else if (topology == RuntimeTopology.SNAPSHOT_ONLY) {
                McAuthorityFabricBindings.installSnapshotOnly();
                if (RtRendererApiSceneRuntime.providerEnabled()) {
                    RtRendererApiSceneRuntime.installProvider(
                            RtSceneApplyGateway.lifecycle(lifecycle),
                            RtFrameGateway.lifecycle(lifecycle)
                    );
                }
            } else if (topology == RuntimeTopology.SEMANTIC_ONLY) {
                McAuthorityFabricBindings.installSemanticOnly();
            } else if (topology == RuntimeTopology.ASSET_COMPILATION_ONLY) {
                McAuthorityFabricBindings.installAssetCompilationOnly();
            } else if (topology == RuntimeTopology.PRODUCTION) {
                McAuthorityFabricBindings.install(RtSceneApplyGateway.lifecycle(lifecycle));
                RtFrameRuntime.install(
                        RtFrameGateway.lifecycle(lifecycle), RtPresentationRuntime::accept);
                RtPresentationRuntime.install();
            }
            Runtime.getRuntime().addShutdownHook(shutdownHook);
            ClientLifecycleEvents.CLIENT_STOPPING.register(client -> shutdownRenderer(false));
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
        if (owner.topology() == RuntimeTopology.PRODUCTION) {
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
        }
        if (owner.topology().installsAuthorityObservers()) {
            try {
                owner.reportAuthorityFinalOnce(fromShutdownHook);
            } catch (RuntimeException closeFailure) {
                failure = accumulate(failure, closeFailure);
            }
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
        LIFECYCLE_ONLY(false),
        AUTHORITY_ONLY(true),
        REGISTRY_ONLY(true),
        CONTENT_DEPENDENCY_ONLY(true),
        SNAPSHOT_ONLY(true),
        SEMANTIC_ONLY(true),
        ASSET_COMPILATION_ONLY(true),
        PRODUCTION(true);

        private final boolean authorityObservers;

        RuntimeTopology(boolean authorityObservers) {
            this.authorityObservers = authorityObservers;
        }

        boolean installsAuthorityObservers() {
            return authorityObservers;
        }

        boolean installsProviderOwner() {
            return this == SNAPSHOT_ONLY;
        }
    }

    private static final class RuntimeOwner {
        private final RtRendererLifecycle lifecycle;
        private final RuntimeTopology topology;
        private final java.util.concurrent.atomic.AtomicBoolean authorityFinalReported =
                new java.util.concurrent.atomic.AtomicBoolean();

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

        void reportAuthorityFinalOnce(boolean fromShutdownHook) {
            if (!authorityFinalReported.compareAndSet(false, true)) return;
            try {
                if (fromShutdownHook) {
                    McAuthorityObservers.reportFinalFromShutdownHook();
                } else {
                    McAuthorityObservers.reportFinal();
                }
            } catch (RuntimeException failure) {
                authorityFinalReported.set(false);
                throw failure;
            }
        }
    }
}
