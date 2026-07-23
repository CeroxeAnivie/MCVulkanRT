package top.ceroxe.mcvulkanrt.bridge;

import top.ceroxe.mcvulkanrt.renderer.RendererQueryPort.ForegroundReuseCoverage;
import top.ceroxe.mcvulkanrt.renderer.scene.ChunkKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;

import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

/** Adversarial checks for the single packet/frustum/reload foreground admission path. */
public final class MinecraftChunkAdmissionOwnerSelfTest {
    private MinecraftChunkAdmissionOwnerSelfTest() {
    }

    public static void main(String[] args) {
        mergesBackgroundInvalidationIntoOneContentAdmission();
        promotesResidentWorkWithoutDuplicatingQueueOwnership();
        reusesCompleteSourceButRequeuesMissingCoverage();
        System.out.println("MinecraftChunkAdmissionOwnerSelfTest passed");
    }

    private static void mergesBackgroundInvalidationIntoOneContentAdmission() {
        Fixture fixture = new Fixture(ForegroundReuseCoverage.NONE);
        ChunkKey key = new ChunkKey(3, -2);
        fixture.ingress.markBackgroundInvalidation(key, true);
        MinecraftChunkAdmissionOwner.AdmissionResult result = fixture.owner.admit(
                key, "packet", false, TerrainIngressSource.PACKET | TerrainIngressSource.DEFERRED_PACKET
        );
        PendingChunk<String> queued = fixture.ingress.foreground().drainOne(null);
        require(result.action() == MinecraftChunkAdmissionOwner.AdmissionAction.ENQUEUED
                        && result.contentChanged() && fixture.packetAdmissions.get() == 1,
                "background content truth must merge into one authoritative admission");
        require(queued != null && queued.requiresSourceRefresh()
                        && !fixture.ingress.consumeBackgroundInvalidation(key),
                "merged invalidation must be consumed exactly once and require fresh source");

        Fixture frustumOnly = new Fixture(ForegroundReuseCoverage.NONE);
        ChunkKey frustumKey = new ChunkKey(4, -2);
        frustumOnly.ingress.markBackgroundInvalidation(frustumKey, true);
        frustumOnly.owner.admit(
                frustumKey, "frustum", false, TerrainIngressSource.FRUSTUM_DISCOVERY
        );
        require(frustumOnly.packetAdmissions.get() == 0,
                "a frustum-only admission must not fabricate packet-generation acknowledgement");
    }

    private static void promotesResidentWorkWithoutDuplicatingQueueOwnership() {
        Fixture fixture = new Fixture(ForegroundReuseCoverage.NONE);
        ChunkKey key = new ChunkKey(8, 9);
        fixture.ingress.resident().enqueue(key, "resident", false, TerrainIngressSource.FRUSTUM_DISCOVERY);
        MinecraftChunkAdmissionOwner.AdmissionResult result = fixture.owner.admit(
                key, "foreground", false, TerrainIngressSource.FRUSTUM_DISCOVERY
        );
        require(result.action() == MinecraftChunkAdmissionOwner.AdmissionAction.PROMOTED_RESIDENT
                        && !fixture.ingress.resident().contains(key)
                        && fixture.ingress.foreground().contains(key),
                "resident promotion must transfer, not duplicate, stable chunk-slot ownership");
    }

    private static void reusesCompleteSourceButRequeuesMissingCoverage() {
        Fixture reusable = new Fixture(ForegroundReuseCoverage.RESIDENT_SOURCE);
        ChunkKey key = new ChunkKey(-5, 4);
        reusable.ingress.markSnapshotted(key);
        require(reusable.owner.admit(
                        key, "reuse", false, TerrainIngressSource.FRUSTUM_DISCOVERY
                ).action() == MinecraftChunkAdmissionOwner.AdmissionAction.REUSED_OR_PENDING
                        && !reusable.ingress.foreground().hasPending(),
                "complete immutable source coverage must not duplicate extraction work");

        Fixture missing = new Fixture(ForegroundReuseCoverage.NONE);
        missing.ingress.markSnapshotted(key);
        require(missing.owner.admit(
                        key, "reextract", false, TerrainIngressSource.RESOURCE_RELOAD
                ).action() == MinecraftChunkAdmissionOwner.AdmissionAction.ENQUEUED
                        && missing.ingress.foreground().contains(key),
                "a stable key without reusable source must be re-extracted");
    }

    private static final class Fixture {
        private final MinecraftChunkIngressOwner<String> ingress = new MinecraftChunkIngressOwner<>();
        private final AtomicInteger packetAdmissions = new AtomicInteger();
        private final MinecraftChunkAdmissionOwner<String> owner;

        private Fixture(ForegroundReuseCoverage coverage) {
            TerrainBridgeDiagnostics diagnostics = new TerrainBridgeDiagnostics(() -> "", () ->
                    new TerrainBridgeDiagnostics.AdmissionTotals(0, 0, 0, 0, 0)
            );
            owner = new MinecraftChunkAdmissionOwner<>(
                    ingress,
                    diagnostics,
                    new TerrainIngressOwnership(),
                    key -> Set.of(new SectionKey(key.x(), 4, key.z())),
                    ignored -> coverage,
                    ignored -> packetAdmissions.incrementAndGet()
            );
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
