package top.ceroxe.mcvulkanrt.bridge;

import top.ceroxe.mcvulkanrt.renderer.RendererQueryPort.ForegroundReuseCoverage;
import top.ceroxe.mcvulkanrt.renderer.RendererSceneObservationPort;
import top.ceroxe.mcvulkanrt.renderer.scene.ChunkKey;
import top.ceroxe.mcvulkanrt.renderer.scene.RendererWorldPublication;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

/** Verifies the exact enter/retire/re-enter transaction for a moving resident window. */
public final class MinecraftResidentWindowOwnerSelfTest {
    private MinecraftResidentWindowOwnerSelfTest() {
    }

    public static void main(String[] args) {
        movesWindowWithoutRetainingDepartedSourceOrGeometry();
        nonGeneratingMissDoesNotFabricateEmptyTerrain();
        System.out.println("MinecraftResidentWindowOwnerSelfTest passed");
    }

    private static void movesWindowWithoutRetainingDepartedSourceOrGeometry() {
        Fixture fixture = new Fixture();
        ChunkKey departing = new ChunkKey(-1, 0);
        ChunkKey retained = new ChunkKey(0, 0);
        ChunkKey entering = new ChunkKey(2, 0);
        fixture.loaded.put(departing, "departing");
        fixture.loaded.put(retained, "retained");
        fixture.loaded.put(entering, "entering");

        MinecraftResidentWindowOwner.RefreshResult first = fixture.owner.refresh(
                new ChunkKey(0, 0), 1, Set.of(departing, retained), Set.of(departing, retained),
                fixture.loaded::get, fixture.renderer
        );
        require(first.residency().residentChunks().equals(Set.of(departing, retained)),
                "initial resident transaction must publish exactly its loaded cache window");
        fixture.ingress.foreground().clear();

        MinecraftResidentWindowOwner.RefreshResult moved = fixture.owner.refresh(
                new ChunkKey(1, 0), 1, Set.of(retained, entering), Set.of(retained, entering),
                fixture.loaded::get, fixture.renderer
        );
        require(moved.residency().residentChunks().equals(Set.of(retained, entering))
                        && moved.residency().retiredChunks().equals(Set.of(departing))
                        && moved.residency().enteredChunks().equals(Set.of(entering)),
                "one-chunk movement must atomically retire the trailing edge and admit the entering edge");
        require(fixture.retired.equals(List.of(Set.of(), Set.of(departing))),
                "departed bridge source ownership must retire before the moved publication");
        require(fixture.ingress.foreground().contains(entering)
                        && !fixture.ingress.foreground().contains(departing),
                "only the entering foreground column may receive new source work");

        fixture.loaded.put(departing, "departing-reentry");
        fixture.owner.refresh(
                new ChunkKey(0, 0), 1, Set.of(departing, retained), Set.of(departing, retained),
                fixture.loaded::get, fixture.renderer
        );
        require(fixture.ingress.foreground().contains(departing),
                "same-coordinate re-entry must receive fresh source admission after retirement");
    }

    private static void nonGeneratingMissDoesNotFabricateEmptyTerrain() {
        Fixture fixture = new Fixture();
        ChunkKey missing = new ChunkKey(9, 9);
        MinecraftResidentWindowOwner.RefreshResult result = fixture.owner.refresh(
                missing, 1, Set.of(missing), Set.of(missing), key -> null, fixture.renderer
        );
        require(result.residency().residentChunks().isEmpty()
                        && !fixture.ingress.foreground().hasPending(),
                "an absent non-generating cache lookup must not become empty resident terrain");
    }

    private static final class Fixture {
        private final MinecraftResidentWindowState state = new MinecraftResidentWindowState();
        private final MinecraftChunkIngressOwner<String> ingress = new MinecraftChunkIngressOwner<>();
        private final List<Set<ChunkKey>> retired = new ArrayList<>();
        private final List<RendererWorldPublication> publications = new ArrayList<>();
        private final Map<ChunkKey, String> loaded = new HashMap<>();
        private final RendererSceneObservationPort renderer = port(publications);
        private final MinecraftResidentWindowOwner<String> owner;

        private Fixture() {
            MinecraftTerrainResidencyOwner terrain = new MinecraftTerrainResidencyOwner(retired::add, () -> { });
            terrain.resetWorld(renderer);
            TerrainBridgeDiagnostics diagnostics = new TerrainBridgeDiagnostics(
                    () -> "",
                    () -> new TerrainBridgeDiagnostics.AdmissionTotals(0, 0, 0, 0, 0)
            );
            MinecraftChunkAdmissionOwner<String> admission = new MinecraftChunkAdmissionOwner<>(
                    ingress,
                    diagnostics,
                    new TerrainIngressOwnership(),
                    key -> Set.of(new SectionKey(key.x(), 4, key.z())),
                    ignored -> ForegroundReuseCoverage.NONE,
                    ignored -> { }
            );
            AtomicInteger failures = new AtomicInteger();
            owner = new MinecraftResidentWindowOwner<>(
                    state,
                    terrain,
                    admission,
                    (key, value) -> Set.of(new SectionKey(key.x(), 4, key.z())),
                    (key, failure) -> failures.incrementAndGet()
            );
        }
    }

    private static RendererSceneObservationPort port(List<RendererWorldPublication> publications) {
        return (RendererSceneObservationPort) Proxy.newProxyInstance(
                MinecraftResidentWindowOwnerSelfTest.class.getClassLoader(),
                new Class<?>[]{RendererSceneObservationPort.class},
                (proxy, method, arguments) -> {
                    if ("onWorldPublication".equals(method.getName())) {
                        publications.add((RendererWorldPublication) arguments[0]);
                    }
                    return null;
                }
        );
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
