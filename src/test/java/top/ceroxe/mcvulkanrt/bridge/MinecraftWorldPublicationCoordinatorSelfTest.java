package top.ceroxe.mcvulkanrt.bridge;

import top.ceroxe.mcvulkanrt.renderer.RendererSceneObservationPort;
import top.ceroxe.mcvulkanrt.renderer.scene.ChunkKey;
import top.ceroxe.mcvulkanrt.renderer.scene.ChunkSnapshot;
import top.ceroxe.mcvulkanrt.renderer.scene.RendererWorldPublication;
import top.ceroxe.mcvulkanrt.renderer.scene.RendererWorldInvalidation;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionVoxelSnapshot;
import top.ceroxe.mcvulkanrt.renderer.scene.TerrainResidencySnapshot;

import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.lang.reflect.Proxy;
import java.util.function.Consumer;

/**
 * Deterministic bridge contract checks. These do not start Minecraft, create a
 * Vulkan device, or depend on smoke automation.
 */
public final class MinecraftWorldPublicationCoordinatorSelfTest {
    private MinecraftWorldPublicationCoordinatorSelfTest() {
    }

    public static void main(String[] args) {
        publishesOneWorldClockForMembershipAndSources();
        rejectsLateSourcesAfterCacheRetirement();
        resetsWorldWithoutLeakingPriorFacts();
        retainsFactsAndSequenceWhenConsumerFails();
        preservesReentrantReplacementDuringAcknowledge();
        drainsReentrantWorldResetOnSameLease();
        acceptsConcurrentFactsWhileConsumerApplies();
        serializesWorldResetBehindInFlightApply();
        preservesConcurrentInvalidationForSuccessor();
        System.out.println("MinecraftWorldPublicationCoordinatorSelfTest passed");
    }

    private static void publishesOneWorldClockForMembershipAndSources() {
        MinecraftWorldPublicationCoordinator coordinator = new MinecraftWorldPublicationCoordinator();
        ChunkKey chunk = new ChunkKey(3, -7);
        SectionVoxelSnapshot section = snapshot(new SectionKey(3, 4, -7));
        coordinator.observeTerrainResidency(residency(1L, Set.of(chunk), Set.of(section.key()), Set.of(chunk), Set.of()));
        coordinator.queueForegroundChunks(List.of(new ChunkSnapshot(chunk, 4, List.of(section))));
        coordinator.queueBlockMutationSnapshots(List.of(section));

        RendererWorldPublication publication = requirePublication(coordinator.drainPending());
        require(publication.worldEpoch() > 0L, "publication must identify a world");
        require(publication.publicationSequence() == 0L, "first publication must start at sequence zero");
        require(publication.terrainResidency().residentChunks().equals(Set.of(chunk)), "membership must be complete");
        require(publication.foregroundChunkSnapshots().size() == 1, "foreground source must share the membership publication");
        require(publication.blockMutationSnapshots().size() == 1, "mutation source must share the membership publication");
        coordinator.queueInvalidation(RendererWorldInvalidation.sectionDirtyWithNeighbors(3, 4, -7));
        RendererWorldPublication invalidation = requirePublication(coordinator.drainPending());
        require(invalidation.invalidations().size() == 1, "dirty fact must share the same publication clock");
        coordinator.queueInvalidation(RendererWorldInvalidation.sectionRangeDirty(2, 4, -8, 4, 4, -6));
        RendererWorldPublication boundaryRange = requirePublication(coordinator.drainPending());
        require(boundaryRange.invalidations().size() == 1,
                "range overlapping a resident edge must remain observable for later residency clipping");
        require(coordinator.drainPending() == null, "draining must retire only the published facts");
    }

    private static void rejectsLateSourcesAfterCacheRetirement() {
        MinecraftWorldPublicationCoordinator coordinator = new MinecraftWorldPublicationCoordinator();
        ChunkKey chunk = new ChunkKey(8, 9);
        SectionVoxelSnapshot section = snapshot(new SectionKey(8, 2, 9));
        coordinator.observeTerrainResidency(residency(1L, Set.of(chunk), Set.of(section.key()), Set.of(chunk), Set.of()));
        requirePublication(coordinator.drainPending());

        coordinator.observeTerrainResidency(residency(2L, Set.of(), Set.of(), Set.of(), Set.of(chunk)));
        coordinator.queueForegroundChunks(List.of(new ChunkSnapshot(chunk, 2, List.of(section))));
        coordinator.queueBlockMutationSnapshots(List.of(section));

        RendererWorldPublication retirement = requirePublication(coordinator.drainPending());
        require(retirement.terrainResidency().residentChunks().isEmpty(), "cache retirement must be authoritative");
        require(retirement.foregroundChunkSnapshots().isEmpty(), "late CompileTask source must not revive a retired chunk");
        require(retirement.blockMutationSnapshots().isEmpty(), "late mutation source must not revive a retired chunk");
    }

    private static void resetsWorldWithoutLeakingPriorFacts() {
        MinecraftWorldPublicationCoordinator coordinator = new MinecraftWorldPublicationCoordinator();
        long before = requirePublication(coordinator.drainPending()).worldEpoch();
        coordinator.resetWorld();
        RendererWorldPublication reset = requirePublication(coordinator.drainPending());
        require(reset.worldEpoch() > before, "world reset must advance epoch");
        require(reset.publicationSequence() == 0L, "a new epoch must restart its local sequence");
        require(reset.terrainResidency().residentChunks().isEmpty(), "world reset must not retain cache membership");
    }

    private static void retainsFactsAndSequenceWhenConsumerFails() {
        MinecraftWorldPublicationCoordinator coordinator = new MinecraftWorldPublicationCoordinator();
        ChunkKey chunk = new ChunkKey(2, 2);
        SectionVoxelSnapshot section = snapshot(new SectionKey(2, 3, 2));
        coordinator.observeTerrainResidency(residency(1L, Set.of(chunk), Set.of(section.key()), Set.of(chunk), Set.of()));
        coordinator.queueForegroundChunks(List.of(new ChunkSnapshot(chunk, 3, List.of(section))));

        try {
            coordinator.publishPending(port(publication -> {
                throw new IllegalStateException("injected apply failure");
            }));
            throw new AssertionError("consumer failure must escape to the owner");
        } catch (IllegalStateException expected) {
            require(expected.getMessage().equals("injected apply failure"), "unexpected injected failure");
        }

        List<RendererWorldPublication> retried = new java.util.ArrayList<>();
        coordinator.publishPending(port(retried::add));
        require(retried.size() == 1, "failed facts must remain pending for retry");
        require(retried.getFirst().publicationSequence() == 0L,
                "a failed consumer must not advance the publication clock");
        require(retried.getFirst().foregroundChunkSnapshots().size() == 1,
                "retry must preserve the exact source fact");
    }

    private static void preservesReentrantReplacementDuringAcknowledge() {
        MinecraftWorldPublicationCoordinator coordinator = new MinecraftWorldPublicationCoordinator();
        ChunkKey chunk = new ChunkKey(-4, 6);
        SectionVoxelSnapshot first = snapshot(new SectionKey(-4, 2, 6));
        SectionVoxelSnapshot replacement = snapshot(new SectionKey(-4, 5, 6));
        coordinator.observeTerrainResidency(residency(1L, Set.of(chunk), Set.of(first.key(), replacement.key()), Set.of(chunk), Set.of()));
        coordinator.queueForegroundChunks(List.of(new ChunkSnapshot(chunk, 2, List.of(first))));
        AtomicBoolean replaced = new AtomicBoolean();

        coordinator.publishPending(port(publication -> {
            require(publication.foregroundChunkSnapshots().getFirst().sections().getFirst().key().equals(first.key()),
                    "first submission must contain the original keyed fact");
            coordinator.queueForegroundChunks(List.of(new ChunkSnapshot(chunk, 5, List.of(replacement))));
            replaced.set(true);
        }));

        require(replaced.get(), "test must inject a replacement during apply");
        RendererWorldPublication successor = requirePublication(coordinator.drainPending());
        require(successor.publicationSequence() == 1L,
                "reentrant replacement must remain pending for the next publication");
        require(successor.foregroundChunkSnapshots().getFirst().sections().getFirst().key().equals(replacement.key()),
                "acknowledging the original value must not retire its replacement");
    }

    private static void drainsReentrantWorldResetOnSameLease() {
        MinecraftWorldPublicationCoordinator coordinator = new MinecraftWorldPublicationCoordinator();
        AtomicBoolean reset = new AtomicBoolean();
        RendererWorldPublication accepted = coordinator.publishPending(port(publication -> {
            if (reset.compareAndSet(false, true)) {
                coordinator.resetWorld();
            }
        }));
        require(reset.get(), "test must reset the world during the predecessor apply");
        require(accepted != null && accepted.publicationSequence() == 0L,
                "the original lease must drain the reset publication as the new epoch's first sequence");
        require(coordinator.drainPending() == null,
                "reentrant reset must not leave a second, unordered reset publication pending");
    }

    private static void acceptsConcurrentFactsWhileConsumerApplies() {
        MinecraftWorldPublicationCoordinator coordinator = new MinecraftWorldPublicationCoordinator();
        ChunkKey chunk = new ChunkKey(5, -5);
        SectionVoxelSnapshot first = snapshot(new SectionKey(5, 2, -5));
        SectionVoxelSnapshot replacement = snapshot(new SectionKey(5, 3, -5));
        coordinator.observeTerrainResidency(residency(1L, Set.of(chunk), Set.of(first.key(), replacement.key()), Set.of(chunk), Set.of()));
        coordinator.queueForegroundChunks(List.of(new ChunkSnapshot(chunk, 2, List.of(first))));
        CountDownLatch applyStarted = new CountDownLatch(1);
        CountDownLatch releaseApply = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread publisher = new Thread(() -> {
            try {
                coordinator.publishPending(port(publication -> {
                    applyStarted.countDown();
                    await(releaseApply, "release apply");
                }));
            } catch (Throwable throwable) {
                failure.set(throwable);
            }
        }, "world-publication-test");
        publisher.start();
        await(applyStarted, "apply start");

        coordinator.queueForegroundChunks(List.of(new ChunkSnapshot(chunk, 3, List.of(replacement))));
        releaseApply.countDown();
        try {
            publisher.join(5_000L);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError("interrupted while joining publisher", interrupted);
        }
        require(!publisher.isAlive(), "publisher must complete after apply release");
        if (failure.get() != null) {
            throw new AssertionError("publisher failed", failure.get());
        }
        RendererWorldPublication successor = requirePublication(coordinator.drainPending());
        require(successor.foregroundChunkSnapshots().getFirst().sections().getFirst().key().equals(replacement.key()),
                "a concurrent replacement must survive selective acknowledge");
    }

    private static void serializesWorldResetBehindInFlightApply() {
        MinecraftWorldPublicationCoordinator coordinator = new MinecraftWorldPublicationCoordinator();
        CountDownLatch firstApplyStarted = new CountDownLatch(1);
        CountDownLatch releaseFirstApply = new CountDownLatch(1);
        AtomicBoolean first = new AtomicBoolean(true);
        List<RendererWorldPublication> applied = new CopyOnWriteArrayList<>();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread publisher = new Thread(() -> {
            try {
                coordinator.publishPending(port(publication -> {
                    applied.add(publication);
                    if (first.compareAndSet(true, false)) {
                        firstApplyStarted.countDown();
                        await(releaseFirstApply, "old-world apply release");
                    }
                }));
            } catch (Throwable throwable) {
                failure.set(throwable);
            }
        }, "world-reset-serialization-test");
        publisher.start();
        await(firstApplyStarted, "old-world apply start");

        long oldEpoch = applied.getFirst().worldEpoch();
        coordinator.resetWorld();
        require(coordinator.publishPending(port(applied::add)) == null,
                "a second publisher must not enter while the old-world apply owns the lease");
        require(applied.size() == 1,
                "new-world reset must remain serialized until the old-world callback returns");
        releaseFirstApply.countDown();
        join(publisher);
        if (failure.get() != null) {
            throw new AssertionError("serialized reset publisher failed", failure.get());
        }

        require(applied.size() == 2, "the lease owner must drain the requested new-world reset");
        RendererWorldPublication reset = applied.getLast();
        require(reset.worldEpoch() > oldEpoch && reset.publicationSequence() == 0L,
                "the successor must be the first publication of the new world epoch");
        require(coordinator.snapshot().nextPublicationSequence() == 1L,
                "only the accepted new-world reset may advance the new epoch clock");
    }

    private static void preservesConcurrentInvalidationForSuccessor() {
        MinecraftWorldPublicationCoordinator coordinator = new MinecraftWorldPublicationCoordinator();
        ChunkKey chunk = new ChunkKey(9, 4);
        SectionKey section = new SectionKey(9, 2, 4);
        coordinator.observeTerrainResidency(residency(1L, Set.of(chunk), Set.of(section), Set.of(chunk), Set.of()));
        CountDownLatch firstApplyStarted = new CountDownLatch(1);
        CountDownLatch releaseFirstApply = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread publisher = new Thread(() -> {
            try {
                coordinator.publishPending(port(publication -> {
                    firstApplyStarted.countDown();
                    await(releaseFirstApply, "invalidation predecessor release");
                }));
            } catch (Throwable throwable) {
                failure.set(throwable);
            }
        }, "world-invalidation-order-test");
        publisher.start();
        await(firstApplyStarted, "invalidation predecessor start");

        RendererWorldInvalidation successor = RendererWorldInvalidation.sectionDirtyWithNeighbors(9, 2, 4);
        coordinator.queueInvalidation(successor);
        require(coordinator.publishPending(port(ignored -> { })) == null,
                "concurrent publisher must request a successor without duplicating the predecessor");
        releaseFirstApply.countDown();
        join(publisher);
        if (failure.get() != null) {
            throw new AssertionError("invalidation publisher failed", failure.get());
        }
        require(coordinator.drainPending() == null,
                "the lease owner must drain and acknowledge the concurrently queued invalidation");
        require(coordinator.snapshot().nextPublicationSequence() == 2L,
                "residency and its concurrent invalidation must occupy two ordered publications");
    }

    private static void await(CountDownLatch latch, String edge) {
        try {
            require(latch.await(5L, TimeUnit.SECONDS), "timed out waiting for " + edge);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError("interrupted waiting for " + edge, interrupted);
        }
    }

    private static void join(Thread thread) {
        try {
            thread.join(5_000L);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError("interrupted while joining " + thread.getName(), interrupted);
        }
        require(!thread.isAlive(), "timed out joining " + thread.getName());
    }

    private static TerrainResidencySnapshot residency(
            long revision,
            Set<ChunkKey> chunks,
            Set<SectionKey> sections,
            Set<ChunkKey> entered,
            Set<ChunkKey> retired
    ) {
        return new TerrainResidencySnapshot(
                revision,
                chunks,
                sections,
                entered,
                retired,
                chunks.isEmpty() ? Set.of() : sections,
                chunks.isEmpty() ? sections : Set.of()
        );
    }

    private static SectionVoxelSnapshot snapshot(SectionKey key) {
        int size = SectionVoxelSnapshot.BLOCKS_PER_SECTION;
        return new SectionVoxelSnapshot(
                key,
                new int[size],
                new int[size],
                new byte[size],
                new int[size],
                new int[size],
                new byte[size],
                new byte[size],
                new byte[size],
                true,
                false
        );
    }

    private static RendererWorldPublication requirePublication(RendererWorldPublication publication) {
        if (publication == null) {
            throw new AssertionError("expected a publication");
        }
        return publication;
    }

    private static RendererSceneObservationPort port(Consumer<RendererWorldPublication> observer) {
        return (RendererSceneObservationPort) Proxy.newProxyInstance(
                MinecraftWorldPublicationCoordinatorSelfTest.class.getClassLoader(),
                new Class<?>[]{RendererSceneObservationPort.class},
                (proxy, method, arguments) -> {
                    if ("onWorldPublication".equals(method.getName())) {
                        observer.accept((RendererWorldPublication) arguments[0]);
                    }
                    return null;
                }
        );
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
