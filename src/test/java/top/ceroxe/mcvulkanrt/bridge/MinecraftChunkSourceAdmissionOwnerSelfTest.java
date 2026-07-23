package top.ceroxe.mcvulkanrt.bridge;

import top.ceroxe.mcvulkanrt.renderer.RendererQueryPort.ForegroundReuseCoverage;
import top.ceroxe.mcvulkanrt.renderer.scene.ChunkKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;

import java.util.List;
import java.util.Set;

/** Verifies drained chunk routing without Minecraft, renderer publication, or Vulkan. */
public final class MinecraftChunkSourceAdmissionOwnerSelfTest {
    private MinecraftChunkSourceAdmissionOwnerSelfTest() {
    }

    public static void main(String[] args) {
        reusesCompleteSourceWithoutCreatingRefreshWork();
        retainsPacketRefreshForEveryTargetSection();
        separatesSupersededVisibilityFromSupersededContent();
        System.out.println("MinecraftChunkSourceAdmissionOwnerSelfTest passed");
    }

    private static void reusesCompleteSourceWithoutCreatingRefreshWork() {
        Fixture fixture = new Fixture(ForegroundReuseCoverage.RESIDENT_SOURCE);
        ChunkKey chunk = new ChunkKey(2, 3);
        SectionKey section = new SectionKey(2, 4, 3);
        MinecraftChunkSourceAdmissionOwner.BatchResult result = fixture.owner.admit(
                List.of(pending(chunk, "source", false, TerrainIngressSource.FRUSTUM_DISCOVERY, 1L)),
                ExtractionTarget.from(Set.of(section)),
                false
        );
        require(result.reusedSections() == 1 && result.refreshTickets() == 0
                        && fixture.sourceAdmission.pendingRefreshes().pendingSections() == 0,
                "complete source reuse must not fabricate a producer refresh generation");
    }

    private static void retainsPacketRefreshForEveryTargetSection() {
        Fixture fixture = new Fixture(ForegroundReuseCoverage.NONE);
        ChunkKey chunk = new ChunkKey(-4, 7);
        Set<SectionKey> sections = Set.of(new SectionKey(-4, 2, 7), new SectionKey(-4, 3, 7));
        MinecraftChunkSourceAdmissionOwner.BatchResult result = fixture.owner.admit(
                List.of(pending(chunk, "packet", true, TerrainIngressSource.PACKET, 1L)),
                ExtractionTarget.from(sections),
                true
        );
        require(result.refreshTickets() == sections.size() && result.awaitingSources() == 1
                        && fixture.sourceAdmission.pendingRefreshes().snapshotKeys().equals(sections),
                "packet content truth must survive chunk admission until each immutable section source arrives");
    }

    private static void separatesSupersededVisibilityFromSupersededContent() {
        Fixture fixture = new Fixture(ForegroundReuseCoverage.NONE);
        ChunkKey staleView = new ChunkKey(8, 8);
        ChunkKey stalePacket = new ChunkKey(9, 8);
        MinecraftChunkSourceAdmissionOwner.BatchResult result = fixture.owner.admit(
                List.of(
                        pending(staleView, "view", false, TerrainIngressSource.FRUSTUM_DISCOVERY, 1L),
                        pending(stalePacket, "packet", true, TerrainIngressSource.PACKET, 2L)
                ),
                ExtractionTarget.empty(),
                false
        );
        require(result.retiredVisibilityTickets() == 1 && result.backgroundInvalidations() == 1,
                "superseded visibility may retire, while superseded packet content must remain owned");
        require(!fixture.ingress.consumeBackgroundInvalidation(staleView)
                        && fixture.ingress.consumeBackgroundInvalidation(stalePacket),
                "only producer content truth may cross from foreground into background invalidation");
    }

    private static final class Fixture {
        private final MinecraftSourceAdmissionOwner<String> sourceAdmission =
                new MinecraftSourceAdmissionOwner<>(new ChunkSectionExtractor());
        private final MinecraftChunkIngressOwner<String> ingress = new MinecraftChunkIngressOwner<>();
        private final MinecraftChunkSourceAdmissionOwner<String> owner;

        private Fixture(ForegroundReuseCoverage coverage) {
            TerrainBridgeDiagnostics diagnostics = new TerrainBridgeDiagnostics(
                    sourceAdmission.asyncPipeline()::exchangeTelemetry,
                    () -> new TerrainBridgeDiagnostics.AdmissionTotals(0, 0, 0, 0, 0)
            );
            owner = new MinecraftChunkSourceAdmissionOwner<>(
                    sourceAdmission, ingress, diagnostics, ignored -> coverage
            );
        }
    }

    private static PendingChunk<String> pending(
            ChunkKey key,
            String value,
            boolean requiresSourceRefresh,
            int sourceFlags,
            long sequence
    ) {
        return new PendingChunk<>(
                key, value, requiresSourceRefresh, sourceFlags, sequence, Math.max(1L, System.nanoTime())
        );
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
