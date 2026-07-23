package top.ceroxe.mcvulkanrt.bridge;

import top.ceroxe.mcvulkanrt.renderer.RendererFrameState;
import top.ceroxe.mcvulkanrt.renderer.RendererQueryPort.ForegroundReuseCoverage;
import top.ceroxe.mcvulkanrt.renderer.scene.ChunkKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** Locks queue drain and source admission into one independently verifiable transaction. */
public final class MinecraftChunkFlushTransactionOwnerSelfTest {
    private MinecraftChunkFlushTransactionOwnerSelfTest() {
    }

    public static void main(String[] args) {
        foregroundDrainPublishesExactlyOneSourceTransaction();
        residentDrainNeverConsumesForegroundOwnership();
        System.out.println("MinecraftChunkFlushTransactionOwnerSelfTest passed");
    }

    private static void foregroundDrainPublishesExactlyOneSourceTransaction() {
        Fixture fixture = new Fixture();
        ChunkKey chunk = new ChunkKey(1, 2);
        SectionKey section = new SectionKey(1, 4, 2);
        fixture.ingress.foreground().enqueue(chunk, "packet", true, TerrainIngressSource.PACKET);
        MinecraftChunkFlushOwner.DrainBatch<String> result = fixture.transactions.flushForeground(
                1,
                System.nanoTime() + 1_000_000_000L,
                RendererFrameState.unavailable(),
                ExtractionTarget.from(Set.of(section)),
                false
        );
        require(result.chunks().size() == 1
                        && fixture.sourceAdmission.pendingRefreshes().snapshotKeys().equals(Set.of(section))
                        && fixture.telemetry.equals(List.of("foreground:1:0")),
                "a foreground queue claim must create one matching source transaction before telemetry closes");
    }

    private static void residentDrainNeverConsumesForegroundOwnership() {
        Fixture fixture = new Fixture();
        ChunkKey resident = new ChunkKey(3, 4);
        ChunkKey foreground = new ChunkKey(4, 4);
        fixture.ingress.resident().enqueue(resident, "resident", false, TerrainIngressSource.FRUSTUM_DISCOVERY);
        fixture.ingress.foreground().enqueue(foreground, "foreground", false, TerrainIngressSource.FRUSTUM_DISCOVERY);
        fixture.transactions.flushResident(
                1,
                System.nanoTime() + 1_000_000_000L,
                RendererFrameState.unavailable(),
                ExtractionTarget.empty(),
                false
        );
        require(fixture.ingress.foreground().contains(foreground)
                        && !fixture.ingress.resident().contains(resident)
                        && fixture.telemetry.equals(List.of("resident:1:0")),
                "resident transfer must not consume or report foreground queue ownership");
    }

    private static final class Fixture {
        private final MinecraftChunkIngressOwner<String> ingress = new MinecraftChunkIngressOwner<>();
        private final MinecraftSourceAdmissionOwner<String> sourceAdmission =
                new MinecraftSourceAdmissionOwner<>(new ChunkSectionExtractor());
        private final List<String> telemetry = new ArrayList<>();
        private final MinecraftChunkFlushTransactionOwner<String> transactions;

        private Fixture() {
            TerrainBridgeDiagnostics diagnostics = new TerrainBridgeDiagnostics(
                    sourceAdmission.asyncPipeline()::exchangeTelemetry,
                    () -> new TerrainBridgeDiagnostics.AdmissionTotals(0, 0, 0, 0, 0)
            );
            MinecraftChunkFlushOwner<String> drain = new MinecraftChunkFlushOwner<>(ingress);
            MinecraftChunkSourceAdmissionOwner<String> admission = new MinecraftChunkSourceAdmissionOwner<>(
                    sourceAdmission, ingress, diagnostics, ignored -> ForegroundReuseCoverage.NONE
            );
            transactions = new MinecraftChunkFlushTransactionOwner<>(
                    ingress,
                    drain,
                    admission,
                    diagnostics,
                    new MinecraftChunkFlushTransactionOwner.FlushTelemetry() {
                        @Override
                        public void foreground(long elapsedNanos, int before, int after) {
                            telemetry.add("foreground:" + before + ':' + after);
                        }

                        @Override
                        public void resident(long elapsedNanos, int before, int after) {
                            telemetry.add("resident:" + before + ':' + after);
                        }
                    }
            );
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
