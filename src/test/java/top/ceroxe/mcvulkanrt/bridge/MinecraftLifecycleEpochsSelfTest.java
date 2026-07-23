package top.ceroxe.mcvulkanrt.bridge;

/** Adversarial ordering checks for the bridge's sole client/world/resource clock. */
public final class MinecraftLifecycleEpochsSelfTest {
    private MinecraftLifecycleEpochsSelfTest() {
    }

    public static void main(String[] args) {
        separatesWorldResourceAndClientTransactions();
        makesDuplicateWorldEdgesIdempotent();
        rejectsLifecycleResurrectionAfterShutdown();
        System.out.println("MinecraftLifecycleEpochsSelfTest passed");
    }

    private static void separatesWorldResourceAndClientTransactions() {
        MinecraftLifecycleEpochs epochs = new MinecraftLifecycleEpochs();
        MinecraftLifecycleEpochs.Snapshot initial = epochs.snapshot();
        Object firstWorld = new Object();

        require(epochs.installWorld(firstWorld), "a new world identity must advance world ownership");
        MinecraftLifecycleEpochs.Snapshot installed = epochs.snapshot();
        require(installed.worldEpoch() == initial.worldEpoch() + 1L
                        && installed.clientEpoch() == initial.clientEpoch()
                        && installed.resourceEpoch() == initial.resourceEpoch(),
                "installing a world must not fabricate client or resource transitions");

        require(epochs.clearWorld(), "leaving an active world must publish one world retirement");
        MinecraftLifecycleEpochs.Snapshot cleared = epochs.snapshot();
        require(cleared.worldEpoch() == installed.worldEpoch() + 1L
                        && cleared.clientEpoch() == installed.clientEpoch()
                        && cleared.resourceEpoch() == installed.resourceEpoch(),
                "disconnect must retire only world-scoped state");

        require(epochs.completeResourceReload(2L), "successful reload completions must advance resources");
        MinecraftLifecycleEpochs.Snapshot reloaded = epochs.snapshot();
        require(reloaded.resourceEpoch() == cleared.resourceEpoch() + 2L
                        && reloaded.worldEpoch() == cleared.worldEpoch()
                        && reloaded.clientEpoch() == cleared.clientEpoch(),
                "resource reload must not masquerade as world or client teardown");

        require(epochs.shutdown(), "the first terminal close must own client shutdown");
        MinecraftLifecycleEpochs.Snapshot shutdown = epochs.snapshot();
        require(shutdown.shutdown() && shutdown.activeWorld() == null
                        && shutdown.clientEpoch() == reloaded.clientEpoch() + 1L
                        && shutdown.resourceEpoch() == reloaded.resourceEpoch() + 1L,
                "client shutdown must retire client and resource ownership exactly once");
    }

    private static void makesDuplicateWorldEdgesIdempotent() {
        MinecraftLifecycleEpochs epochs = new MinecraftLifecycleEpochs();
        Object world = new Object();
        require(epochs.installWorld(world), "first world install must change state");
        MinecraftLifecycleEpochs.Snapshot installed = epochs.snapshot();
        require(!epochs.installWorld(world) && epochs.snapshot().equals(installed),
                "duplicate setLevel for the same identity must not create a generation");
        require(epochs.clearWorld(), "first clear must retire the active world");
        MinecraftLifecycleEpochs.Snapshot cleared = epochs.snapshot();
        require(!epochs.clearWorld() && epochs.snapshot().equals(cleared),
                "disconnect followed by clearClientLevel must be one idempotent retirement");
        require(!epochs.completeResourceReload(0L) && epochs.snapshot().equals(cleared),
                "an empty render-boundary drain must not fabricate a reload generation");
    }

    private static void rejectsLifecycleResurrectionAfterShutdown() {
        MinecraftLifecycleEpochs epochs = new MinecraftLifecycleEpochs();
        require(epochs.shutdown(), "shutdown fixture must enter its terminal state");
        MinecraftLifecycleEpochs.Snapshot terminal = epochs.snapshot();
        require(!epochs.shutdown() && epochs.snapshot().equals(terminal),
                "duplicate Minecraft.close hooks must be harmless");
        requireFailure(() -> epochs.installWorld(new Object()),
                "a closed client must not accept a new world identity");
        requireFailure(() -> epochs.completeResourceReload(1L),
                "a late reload callback must not revive client resources after shutdown");
    }

    private static void requireFailure(Runnable action, String message) {
        try {
            action.run();
            throw new AssertionError(message);
        } catch (IllegalStateException expected) {
            // Expected terminal-state rejection.
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
