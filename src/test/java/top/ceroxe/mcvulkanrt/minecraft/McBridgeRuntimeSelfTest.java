package top.ceroxe.mcvulkanrt.minecraft;

import top.ceroxe.mcvulkanrt.minecraft.terrain.compile.McTerrainPipelineLimits;
import top.ceroxe.mcvulkanrt.renderer.scene.RendererWorldPublication;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;

/** World/resource generation ownership and failed-publication retry checks. */
public final class McBridgeRuntimeSelfTest {
    private McBridgeRuntimeSelfTest() {
    }

    public static void main(String[] args) throws Exception {
        advancesWorldAndResourceLifetimesWithoutDuplicateIdentityTransitions();
        retriesFailedAttachPublicationOnTheSameIdentity();
        retainsDetachedResetUntilRendererAcceptance();
        rejectsForeignThreadEvenOnTheIdentityFastPath();
        System.out.println("McBridgeRuntimeSelfTest passed");
    }

    private static void advancesWorldAndResourceLifetimesWithoutDuplicateIdentityTransitions() {
        List<RendererWorldPublication> publications = new ArrayList<>();
        McBridgeRuntime runtime = runtime(publications::add);
        Object first = new Object();
        Object second = new Object();

        runtime.onLevelChanged(first);
        require(publications.size() == 1 && publications.getFirst().worldEpoch() == 1L,
                "first ClientLevel must publish world epoch one");
        runtime.onLevelChanged(first);
        require(publications.size() == 1,
                "same ClientLevel identity must not manufacture another world transition");

        runtime.onResourceReloadCompleted();
        require(publications.size() == 2
                        && publications.getLast().worldEpoch() == 1L
                        && publications.getLast().publicationSequence()
                        > publications.getFirst().publicationSequence(),
                "resource reload must advance publication order without changing world identity");
        require(runtime.beginTerrainExtraction().isEmpty(),
                "resource transition must not invent terrain recovery work");

        runtime.onLevelChanged(second);
        runtime.onLevelChanged(null);
        require(publications.get(publications.size() - 2).worldEpoch() == 2L
                        && publications.getLast().worldEpoch() == 3L,
                "world replacement and detach must each publish a fresh monotonic epoch");
        require(publications.getLast().terrainResidency().residentChunks().isEmpty(),
                "detach publication must authoritatively clear renderer terrain residency");
        runtime.close();
        runtime.close();
        try {
            runtime.onLevelChanged(null);
            throw new AssertionError("closed runtime unexpectedly accepted lifecycle work");
        } catch (IllegalStateException expected) {
            require(expected.getMessage().contains("closed"),
                    "closed runtime must fail with an explicit terminal-state cause");
        }
    }

    private static void retriesFailedAttachPublicationOnTheSameIdentity() {
        List<RendererWorldPublication> attempts = new ArrayList<>();
        McBridgeRuntime runtime = runtime(publication -> {
            attempts.add(publication);
            if (attempts.size() == 1) {
                throw new IllegalStateException("intentional attach rejection");
            }
        });
        Object level = new Object();
        expectFailure(() -> runtime.onLevelChanged(level), "attach rejection must remain visible");
        runtime.onLevelChanged(level);
        require(attempts.size() == 2 && attempts.getFirst().equals(attempts.getLast()),
                "same level identity must retry the exact unacknowledged attach lease");
        runtime.close();
    }

    private static void retainsDetachedResetUntilRendererAcceptance() {
        List<RendererWorldPublication> attempts = new ArrayList<>();
        boolean[] rejectDetach = {false};
        McBridgeRuntime runtime = runtime(publication -> {
            attempts.add(publication);
            if (rejectDetach[0]) {
                rejectDetach[0] = false;
                throw new IllegalStateException("intentional detach rejection");
            }
        });
        runtime.onLevelChanged(new Object());
        rejectDetach[0] = true;
        expectFailure(() -> runtime.onLevelChanged(null), "detach rejection must remain visible");
        RendererWorldPublication rejected = attempts.getLast();
        runtime.onLevelChanged(null);
        require(attempts.getLast().equals(rejected),
                "detached publication owner must retain the exact reset lease for retry");
        runtime.close();
    }

    private static void rejectsForeignThreadEvenOnTheIdentityFastPath() throws Exception {
        Object level = new Object();
        McBridgeRuntime runtime = runtime(ignored -> { });
        runtime.onLevelChanged(level);
        ArrayBlockingQueue<Throwable> result = new ArrayBlockingQueue<>(1);
        Thread foreign = Thread.ofPlatform().start(() -> {
            try {
                runtime.onLevelChanged(level);
                result.offer(new AssertionError("foreign identity fast path unexpectedly succeeded"));
            } catch (Throwable failure) {
                result.offer(failure);
            }
        });
        foreign.join(5_000L);
        require(result.poll() instanceof IllegalStateException,
                "runtime must reject foreign access before comparing level identity");
        runtime.close();
    }

    private static McBridgeRuntime runtime(
            top.ceroxe.mcvulkanrt.minecraft.publication.McRendererWorldPublicationSink sink
    ) {
        return new McBridgeRuntime(
                Thread.currentThread(),
                sink,
                new McTerrainPipelineLimits(1, 4, 2, 4, 4, 4, 4, 4, 4, 1)
        );
    }

    private static void expectFailure(Runnable action, String message) {
        try {
            action.run();
            throw new AssertionError(message);
        } catch (IllegalStateException expected) {
            require(expected.getMessage().contains("intentional"),
                    "test must observe the renderer rejection rather than another failure");
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
