package top.ceroxe.mcvulkanrt.bridge;

import top.ceroxe.mcvulkanrt.renderer.scene.PackedSectionMembership;
import top.ceroxe.mcvulkanrt.renderer.scene.SceneUpdateBatch;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionVoxelSnapshot;

import java.util.List;
import java.util.Comparator;
import java.util.Set;

/** Adversarial ownership checks for immutable bridge source admission. */
public final class MinecraftSourceAdmissionOwnerSelfTest {
    private MinecraftSourceAdmissionOwnerSelfTest() {
    }

    public static void main(String[] args) {
        mutationOutlivesFrustumButNotItsRefreshTicket();
        reservesIndependentProgressForMutationRecoveryAndPacketRefresh();
        compilerSnapshotCannotCrossTicketReplacement();
        compilerSnapshotCannotCrossResourceOrChunkGeneration();
        cacheRetirementPreventsSameCoordinateGenerationReuse();
        resetDropsEveryBridgeLocalOwnershipFact();
        keepsFrameAdmissionAndDiagnosticRateLimitsInsideSourceOwner();
        System.out.println("MinecraftSourceAdmissionOwnerSelfTest passed");
    }

    private static void mutationOutlivesFrustumButNotItsRefreshTicket() {
        MinecraftSourceAdmissionOwner<String> owner = owner();
        SectionKey visible = new SectionKey(1, 2, 3);
        SectionKey editedBehindCamera = new SectionKey(-40, 2, 3);
        owner.pendingRefreshes().enqueue(
                editedBehindCamera,
                "mutation",
                editedBehindCamera.y(),
                SceneUpdateBatch.sourceFlagsForBlockMutation()
        );

        PackedSectionMembership retained = owner.retentionTarget(
                PackedSectionMembership.canonicalDistinct(List.of(visible))
        );
        require(retained.contains(visible), "raster source target must remain retained");
        require(retained.contains(editedBehindCamera),
                "an authoritative mutation must not be cancelled by a frustum move");

        owner.pendingRefreshes().remove(editedBehindCamera);
        PackedSectionMembership afterConsumption = owner.retentionTarget(
                PackedSectionMembership.canonicalDistinct(List.of(visible))
        );
        require(!afterConsumption.contains(editedBehindCamera),
                "a consumed refresh ticket must release its extra worker retention");
    }

    private static void compilerSnapshotCannotCrossTicketReplacement() {
        MinecraftSourceAdmissionOwner<String> owner = owner();
        SectionKey first = new SectionKey(2, 1, 2);
        SectionKey second = new SectionKey(3, 1, 2);
        owner.replaceAdmissionTicket(Set.of(first));
        MinecraftSourceAdmissionOwner.CompilerSourceLease firstLease = owner.acquireCompilerSourceLease(first);
        require(owner.publishCompilerSnapshot(snapshot(first), firstLease),
                "current ticket must accept compiler result");
        owner.replaceAdmissionTicket(Set.of(second));
        CompiledSectionSnapshotInbox.DrainResult drained = owner.drainCompilerSnapshots(Set.of(second), 8);
        require(drained.accepted().isEmpty(), "a result from a replaced ticket must not cross the handoff");
        require(drained.stalePending() == 1, "stale compiler payload must be retired at the handoff boundary");
        require(!owner.publishCompilerSnapshot(snapshot(first), firstLease),
                "old compiler ticket must remain rejected");
        require(owner.publishCompilerSnapshot(snapshot(second), owner.acquireCompilerSourceLease(second)),
                "new compiler ticket must accept its own payload");
    }

    private static void compilerSnapshotCannotCrossResourceOrChunkGeneration() {
        MinecraftSourceAdmissionOwner<String> owner = owner();
        SectionKey key = new SectionKey(6, 3, -4);
        owner.replaceAdmissionTicket(Set.of(key));
        MinecraftSourceAdmissionOwner.CompilerSourceLease preReload = owner.acquireCompilerSourceLease(key);
        owner.invalidateResourceGeneration();
        owner.replaceAdmissionTicket(Set.of(key));
        require(!owner.publishCompilerSnapshot(snapshot(key), preReload),
                "reload-before-completion must reject an old compiler source even after same-key readmission");

        MinecraftSourceAdmissionOwner.CompilerSourceLease preRetirement = owner.acquireCompilerSourceLease(key);
        owner.retireChunks(Set.of(key.chunkKey()));
        owner.replaceAdmissionTicket(Set.of(key));
        require(!owner.publishCompilerSnapshot(snapshot(key), preRetirement),
                "chunk retirement and same-coordinate re-entry must reject the old compiler source generation");

        MinecraftSourceAdmissionOwner.CompilerSourceLease current = owner.acquireCompilerSourceLease(key);
        require(owner.publishCompilerSnapshot(snapshot(key), current),
                "the current compiler source generation must remain publishable");
    }

    private static void keepsFrameAdmissionAndDiagnosticRateLimitsInsideSourceOwner() {
        MinecraftSourceAdmissionOwner<String> owner = owner();
        require(owner.claimImmutableSourceRequestFrame(42L)
                        && !owner.claimImmutableSourceRequestFrame(42L)
                        && owner.claimImmutableSourceRequestFrame(43L),
                "one source-admission owner must claim at most one dirtying pass per frame");
        require(owner.claimRecoveryDiagnosticWindow(10L)
                        && !owner.claimRecoveryDiagnosticWindow(11L)
                        && owner.claimRecoveryDiagnosticWindow(1_000_000_010L),
                "source-recovery diagnostic throttling must be owned with its admission plan");

        owner.reset();
        require(owner.claimImmutableSourceRequestFrame(42L) && owner.claimRecoveryDiagnosticWindow(0L),
                "world reset must release source admission and diagnostic rate-limit ownership together");
    }

    private static void reservesIndependentProgressForMutationRecoveryAndPacketRefresh() {
        MinecraftSourceAdmissionOwner<String> owner = owner();
        SectionKey visibleMissing = new SectionKey(0, 4, 0);
        SectionKey packetRefresh = new SectionKey(1, 4, 0);
        SectionKey editedBehindCamera = new SectionKey(-12, 4, 0);
        owner.pendingRefreshes().enqueue(
                packetRefresh,
                "packet",
                packetRefresh.y(),
                SceneUpdateBatch.sourceFlagsForChunkStreaming()
        );
        owner.pendingRefreshes().enqueue(
                editedBehindCamera,
                "mutation",
                editedBehindCamera.y(),
                SceneUpdateBatch.sourceFlagsForBlockMutation()
        );
        MinecraftSourceAdmissionOwner.SourceAdmissionPlan plan = owner.plan(
                PackedSectionMembership.canonicalDistinct(List.of(visibleMissing, packetRefresh)),
                Comparator.comparingInt(SectionKey::x)
                        .thenComparingInt(SectionKey::y)
                        .thenComparingInt(SectionKey::z),
                1,
                2,
                false,
                true,
                target -> Set.of(visibleMissing)
        );

        require(plan.mutationSelections().equals(List.of(editedBehindCamera)),
                "the isolated mutation lane must survive an off-camera source target");
        require(plan.recoverySelections().equals(List.of(visibleMissing)),
                "large-scene pressure must reserve foreground progress for missing source recovery");
        require(plan.refreshSelections().equals(List.of(packetRefresh)),
                "the remaining foreground slot must preserve packet content refresh");
        require(plan.ticket().equals(Set.of(editedBehindCamera, visibleMissing, packetRefresh)),
                "one plan must make all three producer facts observable to LevelExtractor");
    }

    private static void resetDropsEveryBridgeLocalOwnershipFact() {
        MinecraftSourceAdmissionOwner<String> owner = owner();
        SectionKey key = new SectionKey(9, 4, -2);
        owner.pendingRefreshes().enqueue(key, "packet", key.y(), SceneUpdateBatch.sourceFlagsForChunkStreaming());
        owner.replaceAdmissionTicket(Set.of(key));
        require(owner.publishCompilerSnapshot(snapshot(key), owner.acquireCompilerSourceLease(key)),
                "precondition: compiler payload must be queued");
        owner.reset();
        require(owner.admissionTicket().isEmpty(), "world reset must clear source admission ticket");
        require(owner.pendingRefreshes().pendingSections() == 0, "world reset must clear refresh generations");
        require(owner.pendingCompilerSnapshots() == 0, "world reset must clear dense compiler handoff payloads");
        require(owner.retentionTarget(PackedSectionMembership.empty()).isEmpty(),
                "world reset must not retain any source-worker membership");
    }

    private static void cacheRetirementPreventsSameCoordinateGenerationReuse() {
        MinecraftSourceAdmissionOwner<String> owner = owner();
        SectionKey key = new SectionKey(11, 4, -9);
        owner.pendingRefreshes().enqueue(
                key,
                "old-world-edit",
                key.y(),
                SceneUpdateBatch.sourceFlagsForBlockMutation()
        );
        long oldGeneration = owner.pendingRefreshes().mutationGenerationFor(key);
        owner.replaceAdmissionTicket(Set.of(key));
        require(owner.publishCompilerSnapshot(snapshot(key), owner.acquireCompilerSourceLease(key)),
                "precondition: old compiler payload must be queued");

        owner.retireChunks(Set.of(key.chunkKey()));
        require(owner.admissionTicket().isEmpty(), "retired chunk must lose its admission ticket");
        require(owner.pendingRefreshes().pendingSections() == 0,
                "retired chunk must lose its unconsumed mutation generation");
        require(owner.pendingCompilerSnapshots() == 0,
                "retired chunk must lose its dense compiler payload");

        owner.pendingRefreshes().enqueue(
                key,
                "reentered-world-edit",
                key.y(),
                SceneUpdateBatch.sourceFlagsForBlockMutation()
        );
        require(owner.pendingRefreshes().mutationGenerationFor(key) > oldGeneration,
                "same-coordinate re-entry must receive a fresh producer generation");
    }

    private static MinecraftSourceAdmissionOwner<String> owner() {
        return new MinecraftSourceAdmissionOwner<>(new ChunkSectionExtractor());
    }

    private static SectionVoxelSnapshot snapshot(SectionKey key) {
        return new SectionVoxelSnapshot(
                key,
                new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION],
                new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION],
                false,
                false
        );
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
