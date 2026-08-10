package top.ceroxe.mcvulkanrt.integration.authority;

import net.minecraft.server.Bootstrap;
import net.minecraft.SharedConstants;

import java.util.concurrent.atomic.AtomicReference;

/** Verifies that the isolated G7 runtime owns assets but cannot allocate any G8+ owner. */
public final class McAuthorityG7TopologySelfTest {
    private McAuthorityG7TopologySelfTest() {
    }

    public static void main(String[] args) {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        McAuthorityObserverHub hub = McAuthorityObserverHub.assetCompilationOnly(256);
        try {
            require(hub.registryInstalled(), "G7 omitted the G3 authority registry");
            require(hub.contentDependencyInstalled(), "G7 omitted the G4 content owner");
            require(hub.snapshotFactoryInstalled(), "G7 omitted the G5 snapshot factory");
            require(hub.assetCompilationInstalled(), "G7 omitted the host asset compiler");
            require(!hub.downstreamOwnersInstalled(), "G7 installed a production downstream owner");
            require(hub.frameEnvironmentSnapshot() == null, "G7 installed the G11 frame owner");
            require(hub.actorStateSnapshot() == null, "G7 installed the actor owner");
            require(hub.transientStateSnapshot() == null, "G7 installed the transient owner");
            require(hub.assetPipelineSnapshot().scene() == null, "G7 installed the G8 scene owner");
            System.out.println("G7_TOPOLOGY_PASS assetCompilation=true scene=false frame=false actor=false transient=false");
        } finally {
            hub.drainAndResetForShutdown();
            require(hub.assetPipelineSnapshot().closed(), "G7 asset pipeline did not close cleanly");
        }
        shutdownHookCleanupPreservesOwnerContract();
    }

    private static void shutdownHookCleanupPreservesOwnerContract() {
        McAuthorityObserverHub hub = McAuthorityObserverHub.assetCompilationOnly(256);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread hook = Thread.ofPlatform().start(() -> {
            try {
                hub.drainAndResetForShutdownFromHook();
            } catch (Throwable error) {
                failure.set(error);
            }
        });
        try {
            hook.join(5_000L);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError("shutdown-hook regression test was interrupted", interrupted);
        }
        require(!hook.isAlive() && failure.get() == null,
                "shutdown-hook cleanup crossed an owner boundary: " + failure.get());
        require(hub.assetPipelineSnapshot().closed(),
                "shutdown-hook cleanup did not close the G7 pipeline");
        require(hub.snapshotFactorySnapshot().closed()
                        && hub.snapshotFactorySnapshot().wrongThread() == 0L,
                "shutdown-hook cleanup manufactured a G5 wrong-thread failure");
        require(hub.registrySnapshot().wrongThreadEvents() == 0L,
                "shutdown-hook cleanup manufactured a G3 wrong-thread failure");
        require(!hub.assetPipelineSnapshot().gateFailed(),
                "zero-debt shutdown-hook cleanup concealed a G7 failure");
        System.out.println("G7_SHUTDOWN_HOOK_PASS ownerContractPreserved=true");
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
