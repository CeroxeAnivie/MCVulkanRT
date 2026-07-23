package top.ceroxe.mcvulkanrt.bridge;

import net.minecraft.world.level.chunk.LevelChunk;
import top.ceroxe.mcvulkanrt.renderer.RendererSceneObservationPort;
import top.ceroxe.mcvulkanrt.renderer.scene.PackedSectionMembership;
import top.ceroxe.mcvulkanrt.renderer.scene.SceneUpdateBatch;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionVoxelSnapshot;

import java.lang.reflect.Proxy;
import java.util.Set;

/** Verifies source publication behavior at zero-capacity and invalid frame budgets. */
public final class MinecraftSourcePublicationOwnerSelfTest {
    private MinecraftSourcePublicationOwnerSelfTest() {
    }

    public static void main(String[] args) {
        zeroBudgetRetainsCurrentPayloadAndRetiresStalePayload();
        negativeBudgetRemainsInvalid();
        System.out.println("MinecraftSourcePublicationOwnerSelfTest passed");
    }

    private static void zeroBudgetRetainsCurrentPayloadAndRetiresStalePayload() {
        MinecraftSourceAdmissionOwner<LevelChunk> admission = sourceAdmission();
        SectionKey retained = new SectionKey(3, 4, 5);
        SectionKey stale = new SectionKey(33, 4, 5);
        admission.replaceAdmissionTicket(Set.of(retained, stale));
        require(admission.publishCompilerSnapshot(
                        snapshot(retained, 1), admission.acquireCompilerSourceLease(retained)),
                "current compiler payload must enter the bounded inbox");
        require(admission.publishCompilerSnapshot(
                        snapshot(stale, 2), admission.acquireCompilerSourceLease(stale)),
                "soon-to-be stale compiler payload must enter the bounded inbox");

        owner(admission).flush(
                PackedSectionMembership.copyOf(Set.of(retained)),
                0,
                null,
                noOpRenderer()
        );

        require(admission.hasPendingCompilerSnapshot(retained),
                "zero downstream capacity must retain the current payload for a later frame");
        require(!admission.hasPendingCompilerSnapshot(stale),
                "zero downstream capacity must still retire payloads outside the current target");
        require(admission.pendingCompilerSnapshots() == 1,
                "zero-budget reconciliation must leave only the current payload pending");
    }

    private static void negativeBudgetRemainsInvalid() {
        MinecraftSourceAdmissionOwner<LevelChunk> admission = sourceAdmission();
        try {
            owner(admission).flush(PackedSectionMembership.empty(), -1, null, noOpRenderer());
            throw new AssertionError("negative compiler drain budget must fail fast");
        } catch (IllegalArgumentException expected) {
            require(expected.getMessage().contains("must not be negative"),
                    "negative-budget failure must identify the violated contract");
        }
    }

    private static MinecraftSourceAdmissionOwner<LevelChunk> sourceAdmission() {
        return new MinecraftSourceAdmissionOwner<>(new ChunkSectionExtractor());
    }

    private static MinecraftSourcePublicationOwner owner(
            MinecraftSourceAdmissionOwner<LevelChunk> admission
    ) {
        return new MinecraftSourcePublicationOwner(
                admission,
                new MinecraftTerrainResidencyOwner(ignored -> { }, () -> { }),
                new MinecraftChunkIngressOwner<>(),
                new TerrainBridgeDiagnostics(
                        () -> "",
                        () -> new TerrainBridgeDiagnostics.AdmissionTotals(0, 0, 0, 0, 0)
                ),
                new RenderObservationFailures(),
                SceneUpdateBatch.sourceFlagsForChunkStreaming()
        );
    }

    private static RendererSceneObservationPort noOpRenderer() {
        return (RendererSceneObservationPort) Proxy.newProxyInstance(
                MinecraftSourcePublicationOwnerSelfTest.class.getClassLoader(),
                new Class<?>[]{RendererSceneObservationPort.class},
                (proxy, method, arguments) -> null
        );
    }

    private static SectionVoxelSnapshot snapshot(SectionKey key, int marker) {
        int blocks = SectionVoxelSnapshot.BLOCKS_PER_SECTION;
        int[] stateIds = new int[blocks];
        stateIds[0] = marker;
        return new SectionVoxelSnapshot(
                key,
                stateIds,
                new int[blocks],
                new byte[blocks],
                new int[blocks],
                new int[blocks],
                new byte[blocks],
                new byte[blocks],
                new byte[blocks],
                true,
                false
        );
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
