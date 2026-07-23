package top.ceroxe.mcvulkanrt.bridge;

import top.ceroxe.mcvulkanrt.renderer.scene.ChunkKey;
import top.ceroxe.mcvulkanrt.renderer.scene.ChunkSnapshot;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
import top.ceroxe.mcvulkanrt.renderer.RendererSceneObservationPort;
import top.ceroxe.mcvulkanrt.renderer.scene.RendererWorldPublication;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionVoxelSnapshot;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/** Verifies that non-generating cache truth becomes publishable terrain ownership. */
public final class MinecraftTerrainResidencyOwnerSelfTest {
    private MinecraftTerrainResidencyOwnerSelfTest() {
    }

    public static void main(String[] args) {
        publishesLoadedChunkDiscoveredWithoutPacketCallback();
        preservesIdempotentCachedChunkObservation();
        retiresSourceBeforePublishingDeparture();
        reentryPublishesFreshMembershipGeneration();
        retriesWindowPublicationAfterConsumerFailure();
        movesThirtyTwoChunkWindowWithoutRetainingDepartedGeometry();
        publishesGeometryAndSourceUnderOneResidencyRevision();
        retriesPreparationAfterSourceRetirementFailure();
        ignoresEmptySceneUpdateWithoutAdvancingWorldClock();
        System.out.println("MinecraftTerrainResidencyOwnerSelfTest passed");
    }

    private static void publishesLoadedChunkDiscoveredWithoutPacketCallback() {
        List<RendererWorldPublication> publications = new ArrayList<>();
        List<Set<ChunkKey>> retirements = new ArrayList<>();
        MinecraftTerrainResidencyOwner residency = new MinecraftTerrainResidencyOwner(
                retirements::add,
                () -> { }
        );
        RendererSceneObservationPort target = recordingPort(publications);
        residency.resetWorld(target);
        ChunkKey chunk = new ChunkKey(12, -7);
        SectionKey section = new SectionKey(12, 4, -7);

        MinecraftTerrainResidencyOwner.LoadedObservation observation =
                residency.observeLoadedChunk(chunk, Set.of(section));

        require(observation.newlyLoaded(), "a cache-discovered chunk must become loaded ownership");
        require(!observation.geometryChanged(),
                "geometry outside the active window must wait for residency publication");
        MinecraftTerrainResidencyOwner.Publication publication =
                residency.refreshWindowAndPublish(chunk, 1, target);
        require(publication.changed(), "the first cache observation must publish a residency delta");
        require(publication.snapshot().residentChunks().equals(Set.of(chunk)),
                "cache-discovered membership must survive into the resident window");
        require(publication.snapshot().geometrySections().equals(Set.of(section)),
                "cache-discovered geometry must be admitted with its loaded chunk");
        require(publications.getLast().terrainResidency().equals(publication.snapshot()),
                "the exact immutable residency must cross the versioned publication boundary");
        require(retirements.getLast().isEmpty(),
                "an additive publication must not invent source retirement");
    }

    private static void preservesIdempotentCachedChunkObservation() {
        List<RendererWorldPublication> publications = new ArrayList<>();
        MinecraftTerrainResidencyOwner residency = new MinecraftTerrainResidencyOwner(
                ignored -> { },
                () -> { }
        );
        RendererSceneObservationPort target = recordingPort(publications);
        residency.resetWorld(target);
        ChunkKey chunk = new ChunkKey(0, 0);
        SectionKey section = new SectionKey(0, 5, 0);
        residency.observeLoadedChunk(chunk, Set.of(section));
        residency.refreshWindowAndPublish(chunk, 1, target);
        int publicationCount = publications.size();

        MinecraftTerrainResidencyOwner.LoadedObservation duplicate =
                residency.observeLoadedChunk(chunk, Set.of(section));
        require(!duplicate.newlyLoaded() && !duplicate.geometryChanged(),
                "repeated cache truth must not create a false delta");
        require(!residency.refreshWindowAndPublish(chunk, 1, target).changed(),
                "stable cache truth must not republish terrain ownership");
        require(publications.size() == publicationCount,
                "a stable cache observation must not advance the world publication clock");
    }

    private static void retiresSourceBeforePublishingDeparture() {
        List<String> order = new ArrayList<>();
        List<RendererWorldPublication> publications = new ArrayList<>();
        MinecraftTerrainResidencyOwner residency = new MinecraftTerrainResidencyOwner(
                retired -> order.add("retire:" + retired),
                () -> { }
        );
        RendererSceneObservationPort target = recordingPort(publications, publication -> order.add("publish"));
        ChunkKey chunk = new ChunkKey(-3, 9);
        SectionKey section = new SectionKey(-3, 2, 9);
        residency.resetWorld(target);
        residency.observeLoadedChunk(chunk, Set.of(section));
        residency.refreshWindowAndPublish(chunk, 1, target);
        order.clear();

        MinecraftTerrainResidencyOwner.Publication retired =
                residency.retireChunkAndPublish(chunk, target);

        require(retired.changed() && retired.snapshot().residentChunks().isEmpty(),
                "a dropped chunk must publish complete residency retirement");
        require(order.size() == 2 && order.get(0).startsWith("retire:") && order.get(1).equals("publish"),
                "bridge-local source retirement must happen before core observes departed membership");
        require(publications.getLast().terrainResidency().retiredChunks().equals(Set.of(chunk)),
                "the versioned publication must preserve exact retired chunk provenance");
    }

    private static void reentryPublishesFreshMembershipGeneration() {
        List<RendererWorldPublication> publications = new ArrayList<>();
        MinecraftTerrainResidencyOwner residency = new MinecraftTerrainResidencyOwner(
                ignored -> { },
                () -> { }
        );
        RendererSceneObservationPort target = recordingPort(publications);
        ChunkKey chunk = new ChunkKey(31, 0);
        SectionKey first = new SectionKey(31, 3, 0);
        SectionKey replacement = new SectionKey(31, 4, 0);
        residency.resetWorld(target);
        residency.observeLoadedChunk(chunk, Set.of(first));
        long firstRevision = residency.refreshWindowAndPublish(new ChunkKey(0, 0), 32, target)
                .snapshot().revision();
        residency.retireChunkAndPublish(chunk, target);

        MinecraftTerrainResidencyOwner.LoadedObservation reentry =
                residency.observeLoadedChunk(chunk, Set.of(replacement));
        MinecraftTerrainResidencyOwner.Publication republished =
                residency.refreshWindowAndPublish(new ChunkKey(0, 0), 32, target);

        require(reentry.newlyLoaded(), "same-coordinate reentry must create fresh loaded ownership");
        require(republished.snapshot().revision() > firstRevision,
                "same-coordinate reentry must advance residency generation");
        require(republished.snapshot().geometrySections().equals(Set.of(replacement)),
                "reentry must publish only current geometry, never the retired section generation");
        require(publications.getLast().publicationSequence()
                        > publications.get(publications.size() - 2).publicationSequence(),
                "reentry must advance the single world publication clock");
    }

    private static void retriesWindowPublicationAfterConsumerFailure() {
        List<RendererWorldPublication> publications = new ArrayList<>();
        MinecraftTerrainResidencyOwner residency = new MinecraftTerrainResidencyOwner(
                ignored -> { },
                () -> { }
        );
        RendererSceneObservationPort recording = recordingPort(publications);
        residency.resetWorld(recording);
        ChunkKey chunk = new ChunkKey(7, -2);
        SectionKey section = new SectionKey(7, 6, -2);
        residency.observeLoadedChunk(chunk, Set.of(section));
        try {
            residency.refreshWindowAndPublish(chunk, 1, port(publication -> {
                throw new IllegalStateException("injected owner apply failure");
            }));
            throw new AssertionError("owner must surface renderer apply failure");
        } catch (IllegalStateException expected) {
            require(expected.getMessage().equals("injected owner apply failure"),
                    "unexpected owner failure");
        }
        require(residency.snapshot().residentChunks().isEmpty(),
                "failed publication must not masquerade as renderer-accepted residency");

        MinecraftTerrainResidencyOwner.Publication retry =
                residency.refreshWindowAndPublish(chunk, 1, recording);
        require(!retry.changed(), "retry must not fabricate a second Minecraft truth delta");
        require(publications.getLast().publicationSequence() == 1L,
                "failed sequence must retry unchanged after the reset publication");
        require(residency.snapshot().residentChunks().equals(Set.of(chunk)),
                "successful retry must advance published residency");
    }

    private static void movesThirtyTwoChunkWindowWithoutRetainingDepartedGeometry() {
        List<Set<ChunkKey>> retirements = new ArrayList<>();
        List<RendererWorldPublication> publications = new ArrayList<>();
        MinecraftTerrainResidencyOwner residency = new MinecraftTerrainResidencyOwner(
                retirements::add,
                () -> { }
        );
        RendererSceneObservationPort target = recordingPort(publications);
        residency.resetWorld(target);
        ChunkKey departing = new ChunkKey(-32, 0);
        ChunkKey retained = new ChunkKey(0, 0);
        ChunkKey entering = new ChunkKey(33, 0);
        SectionKey departingSection = new SectionKey(-32, 4, 0);
        SectionKey retainedSection = new SectionKey(0, 4, 0);
        SectionKey enteringSection = new SectionKey(33, 4, 0);
        residency.observeLoadedChunk(departing, Set.of(departingSection));
        residency.observeLoadedChunk(retained, Set.of(retainedSection));
        residency.observeLoadedChunk(entering, Set.of(enteringSection));
        residency.refreshWindowAndPublish(new ChunkKey(0, 0), 32, target);
        retirements.clear();

        MinecraftTerrainResidencyOwner.Publication moved =
                residency.refreshWindowAndPublish(new ChunkKey(1, 0), 32, target);

        require(moved.changed(), "crossing one chunk boundary must publish a residency delta");
        require(moved.snapshot().residentChunks().equals(Set.of(retained, entering)),
                "moved window must retain overlap and admit only the entering edge");
        require(moved.snapshot().geometrySections().equals(Set.of(retainedSection, enteringSection)),
                "moved window must not retain departed geometry");
        require(retirements.equals(List.of(Set.of(departing))),
                "source retirement must run exactly once for the departed edge");
        RendererWorldPublication publication = publications.getLast();
        require(publication.terrainResidency().enteredChunks().equals(Set.of(entering))
                        && publication.terrainResidency().retiredChunks().equals(Set.of(departing)),
                "one publication must carry both entering and retired edge provenance");
    }

    private static void publishesGeometryAndSourceUnderOneResidencyRevision() {
        List<RendererWorldPublication> publications = new ArrayList<>();
        MinecraftTerrainResidencyOwner owner = new MinecraftTerrainResidencyOwner(ignored -> { }, () -> { });
        RendererSceneObservationPort target = recordingPort(publications);
        ChunkKey chunk = new ChunkKey(4, 11);
        SectionKey section = new SectionKey(4, 7, 11);
        owner.resetWorld(target);
        owner.observeLoadedChunk(chunk, Set.of());
        owner.refreshWindowAndPublish(chunk, 1, target);
        int before = publications.size();
        SectionVoxelSnapshot source = snapshot(section);

        owner.updateSectionGeometry(section, true);
        owner.publishSceneUpdate(List.of(new ChunkSnapshot(chunk, 7, List.of(source))), List.of(), target);

        require(publications.size() == before + 1,
                "one frame-boundary update must produce exactly one world publication");
        RendererWorldPublication publication = publications.getLast();
        require(publication.terrainResidency().geometrySections().equals(Set.of(section)),
                "the publication must carry the geometry truth completed before the frame boundary");
        require(publication.foregroundChunkSnapshots().size() == 1
                        && publication.foregroundChunkSnapshots().getFirst().sections().getFirst().key().equals(section),
                "the matching source must cross the same versioned world boundary");
        require(owner.snapshot().revision() == publication.terrainResidency().revision(),
                "published ownership must identify the exact residency revision accepted by the renderer");
    }

    private static void retriesPreparationAfterSourceRetirementFailure() {
        List<RendererWorldPublication> publications = new ArrayList<>();
        AtomicBoolean rejectFirstRetirement = new AtomicBoolean(true);
        List<Set<ChunkKey>> successfulRetirements = new ArrayList<>();
        MinecraftTerrainResidencyOwner owner = new MinecraftTerrainResidencyOwner(retired -> {
            if (!retired.isEmpty() && rejectFirstRetirement.compareAndSet(true, false)) {
                throw new IllegalStateException("injected source retirement failure");
            }
            successfulRetirements.add(retired);
        }, () -> { });
        RendererSceneObservationPort target = recordingPort(publications);
        ChunkKey chunk = new ChunkKey(-6, 3);
        SectionKey section = new SectionKey(-6, 1, 3);
        owner.resetWorld(target);
        owner.observeLoadedChunk(chunk, Set.of(section));
        owner.refreshWindowAndPublish(chunk, 1, target);
        int before = publications.size();

        try {
            owner.refreshWindowAndPublish(new ChunkKey(10, 3), 1, target);
            throw new AssertionError("source retirement failure must abort publication preparation");
        } catch (IllegalStateException expected) {
            require(expected.getMessage().equals("injected source retirement failure"),
                    "unexpected source retirement failure");
        }
        require(publications.size() == before,
                "renderer must not observe residency whose bridge sources failed to retire");
        require(owner.snapshot().residentChunks().equals(Set.of(chunk)),
                "failed preparation must leave the last accepted residency observable");

        MinecraftTerrainResidencyOwner.Publication retry =
                owner.refreshWindowAndPublish(new ChunkKey(10, 3), 1, target);
        require(!retry.changed(), "retry must not invent a second Minecraft residency delta");
        require(owner.snapshot().residentChunks().isEmpty(),
                "successful preparation retry must publish the already-observed departure");
        require(successfulRetirements.getLast().equals(Set.of(chunk)),
                "retry must retire precisely the departed source ownership");
    }

    private static void ignoresEmptySceneUpdateWithoutAdvancingWorldClock() {
        List<RendererWorldPublication> publications = new ArrayList<>();
        MinecraftTerrainResidencyOwner owner = new MinecraftTerrainResidencyOwner(ignored -> { }, () -> { });
        RendererSceneObservationPort target = recordingPort(publications);
        owner.resetWorld(target);
        int before = publications.size();

        owner.publishSceneUpdate(List.of(), List.of(), target);

        require(publications.size() == before,
                "an empty frame-boundary drain must not fabricate a renderer-world publication");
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

    private static RendererSceneObservationPort recordingPort(List<RendererWorldPublication> publications) {
        return recordingPort(publications, ignored -> { });
    }

    private static RendererSceneObservationPort recordingPort(
            List<RendererWorldPublication> publications,
            java.util.function.Consumer<RendererWorldPublication> observer
    ) {
        return port(publication -> {
            publications.add(publication);
            observer.accept(publication);
        });
    }

    private static RendererSceneObservationPort port(
            java.util.function.Consumer<RendererWorldPublication> observer
    ) {
        return (RendererSceneObservationPort) Proxy.newProxyInstance(
                MinecraftTerrainResidencyOwnerSelfTest.class.getClassLoader(),
                new Class<?>[]{RendererSceneObservationPort.class},
                (proxy, method, arguments) -> {
                    if ("onWorldPublication".equals(method.getName())) {
                        RendererWorldPublication publication = (RendererWorldPublication) arguments[0];
                        observer.accept(publication);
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
