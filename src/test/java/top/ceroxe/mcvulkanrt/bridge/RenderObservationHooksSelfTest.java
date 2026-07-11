package top.ceroxe.mcvulkanrt.bridge;

import org.joml.Quaternionf;
import top.ceroxe.mcvulkanrt.renderer.RendererFrameState;
import top.ceroxe.mcvulkanrt.renderer.RendererUpdateLoop;
import top.ceroxe.mcvulkanrt.renderer.MinecraftRenderDistancePolicy;
import top.ceroxe.mcvulkanrt.renderer.scene.ChunkKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;

import java.util.List;
import java.util.Set;

public final class RenderObservationHooksSelfTest {
    private static final String MAX_CHUNK_SNAPSHOTS_PER_FRAME_PROPERTY =
            "mcvulkanrt.bridge.maxChunkSnapshotsPerFrame";
    private static final String MAX_DIRTY_SECTION_REFRESHES_PER_FRAME_PROPERTY =
            "mcvulkanrt.bridge.maxDirtySectionRefreshesPerFrame";

    private RenderObservationHooksSelfTest() {
    }

    public static void main(String[] args) {
        coalescesChunkReplacementByKey();
        discardsDroppedChunkReplacement();
        prioritizesCameraAdjacentChunksDuringDrain();
        periodicallyDrainsOldestChunkToAvoidStarvation();
        snapshotsPendingTerrainKeysForForegroundGate();
        adaptsChunkDrainBudgetToRendererBacklog();
        drainsDirtySectionRefreshesUnderRendererBacklog();
        rejectsNonClientSceneOwners();
        derivesVanillaBlockDirtySectionKeys();
        admitsOnlyRelevantChunkColumns();
        admitsNewlyVisibleColumnsOnce();
        keepsSnapshotResidencyStableAcrossViewReentry();
        admitsResidentColumnsWithinThirtyTwoChunks();
        defersVanillaLoadingReleaseUntilRtPresentation();
        defaultsToMinecraftExtremeRenderDistance();
        decodesMinecraftCameraOrientationHandedness();
        System.out.println("RenderObservationHooksSelfTest passed");
    }

    private static void coalescesChunkReplacementByKey() {
        RenderObservationHooks.PendingChunkReplacements<String> pending =
                new RenderObservationHooks.PendingChunkReplacements<>();
        ChunkKey key = new ChunkKey(4, 5);

        pending.enqueue(key, "old");
        pending.enqueue(key, "new");

        List<RenderObservationHooks.PendingChunk<String>> drained = pending.drain(8, RendererFrameState.unavailable());
        require(drained.size() == 1, "same chunk should be coalesced into one pending replacement");
        require(drained.get(0).key().equals(key), "drained chunk key should match replacement key");
        require(drained.get(0).value().equals("new"), "latest replacement payload should win");
        require(pending.pendingChunks() == 0, "drain should remove selected replacement");
    }

    private static void admitsOnlyRelevantChunkColumns() {
        RendererFrameState cameraFrame = frameStateAt(21L, 8.0D, 72.0D, 8.0D);
        ChunkKey cameraNeighbor = new ChunkKey(1, 1);
        ChunkKey visibleColumn = new ChunkKey(8, 9);
        ChunkKey unrelatedColumn = new ChunkKey(32, 32);
        Set<ChunkKey> visibleColumns = ChunkColumnAdmission.visibleColumns(Set.of(
                new SectionKey(visibleColumn.x(), -2, visibleColumn.z()),
                new SectionKey(visibleColumn.x(), 11, visibleColumn.z())
        ));

        require(ChunkColumnAdmission.admitsPacket(cameraNeighbor, visibleColumns, cameraFrame),
                "camera-neighbor chunk packet must bootstrap before the first visibility result");
        require(ChunkColumnAdmission.admitsPacket(visibleColumn, visibleColumns, cameraFrame),
                "a vanilla-visible column must be admitted regardless of vertical section");
        require(!ChunkColumnAdmission.admitsPacket(unrelatedColumn, visibleColumns, cameraFrame),
                "an unrelated resident chunk packet must not consume foreground ingestion budget");
        require(!ChunkColumnAdmission.admitsPacket(cameraNeighbor, Set.of(), RendererFrameState.unavailable()),
                "invalid camera state must not turn arbitrary residency into RT relevance");
    }

    private static void admitsNewlyVisibleColumnsOnce() {
        SectionKey retainedLow = new SectionKey(4, -2, 5);
        SectionKey retainedHigh = new SectionKey(4, 10, 5);
        SectionKey enteredLow = new SectionKey(6, -1, 7);
        SectionKey enteredHigh = new SectionKey(6, 12, 7);

        Set<ChunkKey> entered = ChunkColumnAdmission.enteredColumns(
                ChunkColumnAdmission.visibleColumns(Set.of(retainedLow)),
                ChunkColumnAdmission.visibleColumns(Set.of(retainedLow, retainedHigh, enteredLow, enteredHigh))
        );
        require(entered.equals(Set.of(enteredLow.chunkKey())),
                "new visibility must enqueue one whole-column extraction instead of per-Y fragments");
        require(ChunkColumnAdmission.enteredColumns(
                ChunkColumnAdmission.visibleColumns(Set.of(retainedLow, enteredLow)),
                ChunkColumnAdmission.visibleColumns(Set.of(retainedHigh, enteredHigh))
        ).isEmpty(), "vertical visibility changes inside resident columns must not re-extract the column");
    }

    private static void keepsSnapshotResidencyStableAcrossViewReentry() {
        require(RenderObservationHooks.shouldEnqueueChunkSnapshot(false, false, false, false),
                "a never-snapshotted resident column must be extracted once");
        require(!RenderObservationHooks.shouldEnqueueChunkSnapshot(true, false, false, false),
                "view reentry must reuse the persistent chunk source snapshot");
        require(!RenderObservationHooks.shouldEnqueueChunkSnapshot(false, true, false, false),
                "foreground queue ownership must coalesce duplicate visibility events");
        require(!RenderObservationHooks.shouldEnqueueChunkSnapshot(false, false, true, false),
                "resident queue ownership must coalesce duplicate visibility events");
        require(RenderObservationHooks.shouldEnqueueChunkSnapshot(true, false, false, true),
                "a real packet replacement must supersede persistent snapshot residency");
    }

    private static void admitsResidentColumnsWithinThirtyTwoChunks() {
        RendererFrameState cameraFrame = frameStateAt(22L, 8.0D, 72.0D, 8.0D);
        require(ChunkColumnAdmission.withinResidentDistance(new ChunkKey(32, 32), cameraFrame, 32),
                "Sodium/Iris-style 32 chunk residency must include the horizontal edge");
        require(!ChunkColumnAdmission.withinResidentDistance(new ChunkKey(33, 0), cameraFrame, 32),
                "32 chunk residency must reject columns beyond the horizontal edge");
        require(ChunkColumnAdmission.withinResidentDistance(new ChunkKey(-32, -32), cameraFrame, 32),
                "32 chunk residency must preserve negative-coordinate symmetry");
    }

    private static void defersVanillaLoadingReleaseUntilRtPresentation() {
        require(RenderObservationHooks.shouldDeferVanillaPlayerCompiledSectionCallback(true, true),
                "RT replacement must own the loading-screen release callback");
        require(!RenderObservationHooks.shouldDeferVanillaPlayerCompiledSectionCallback(false, true),
                "normal world frames must not suppress the vanilla callback");
        require(!RenderObservationHooks.shouldDeferVanillaPlayerCompiledSectionCallback(true, false),
                "disabled RT replacement must preserve vanilla loading behavior");
    }

    private static void defaultsToMinecraftExtremeRenderDistance() {
        require(MinecraftRenderDistancePolicy.DEFAULT_RENDER_DISTANCE_CHUNKS == 32,
                "RT default must match Minecraft/Sodium/Iris 32 chunk view distance semantics");
    }

    private static void discardsDroppedChunkReplacement() {
        RenderObservationHooks.PendingChunkReplacements<String> pending =
                new RenderObservationHooks.PendingChunkReplacements<>();
        ChunkKey dropped = new ChunkKey(6, 7);
        ChunkKey retained = new ChunkKey(7, 7);

        pending.enqueue(dropped, "drop");
        pending.enqueue(retained, "keep");
        pending.discard(dropped);

        List<RenderObservationHooks.PendingChunk<String>> drained = pending.drain(8, RendererFrameState.unavailable());
        require(drained.size() == 1, "discard should remove only the dropped chunk");
        require(drained.get(0).key().equals(retained), "retained chunk should still drain");
    }

    private static void prioritizesCameraAdjacentChunksDuringDrain() {
        RenderObservationHooks.PendingChunkReplacements<String> pending =
                new RenderObservationHooks.PendingChunkReplacements<>();
        ChunkKey far = new ChunkKey(32, 32);
        ChunkKey middle = new ChunkKey(8, 8);
        ChunkKey near = new ChunkKey(0, 0);

        pending.enqueue(far, "far");
        pending.enqueue(middle, "middle");
        pending.enqueue(near, "near");

        RendererFrameState frameState = frameStateAt(11L, 1.0D, 65.0D, 1.0D);
        List<RenderObservationHooks.PendingChunk<String>> first = pending.drain(1, frameState);
        require(first.size() == 1 && first.get(0).key().equals(near),
                "camera-adjacent chunk should drain before older far chunks");

        List<RenderObservationHooks.PendingChunk<String>> second = pending.drain(1, frameState);
        require(second.size() == 1 && second.get(0).key().equals(middle),
                "remaining chunks should continue draining by camera distance");
    }

    private static void periodicallyDrainsOldestChunkToAvoidStarvation() {
        RenderObservationHooks.PendingChunkReplacements<String> pending =
                new RenderObservationHooks.PendingChunkReplacements<>();
        ChunkKey farOld = new ChunkKey(128, 128);
        RendererFrameState frameState = frameStateAt(12L, 1.0D, 65.0D, 1.0D);

        pending.enqueue(farOld, "far-old");
        for (int index = 0; index < 7; index++) {
            pending.enqueue(new ChunkKey(index, 0), "near-" + index);
            List<RenderObservationHooks.PendingChunk<String>> drained = pending.drain(1, frameState);
            require(drained.size() == 1, "each pre-fairness drain should select one chunk");
            require(!drained.get(0).key().equals(farOld),
                    "old far chunk should wait while fairness interval has not elapsed");
        }

        pending.enqueue(new ChunkKey(7, 0), "near-7");
        List<RenderObservationHooks.PendingChunk<String>> fairDrain = pending.drain(1, frameState);
        require(fairDrain.size() == 1 && fairDrain.get(0).key().equals(farOld),
                "oldest pending chunk should drain at the fairness interval");
    }

    private static void snapshotsPendingTerrainKeysForForegroundGate() {
        RenderObservationHooks.PendingChunkReplacements<String> chunks =
                new RenderObservationHooks.PendingChunkReplacements<>();
        RenderObservationHooks.PendingSectionRefreshes<String> sections =
                new RenderObservationHooks.PendingSectionRefreshes<>();
        ChunkKey chunkKey = new ChunkKey(2, 3);
        SectionKey sectionKey = new SectionKey(2, 4, 3);
        chunks.enqueue(chunkKey, "chunk");
        sections.enqueue(sectionKey, "section", sectionKey.y());

        Set<ChunkKey> chunkSnapshot = chunks.snapshotKeys();
        Set<SectionKey> sectionSnapshot = sections.snapshotKeys();
        require(chunkSnapshot.equals(Set.of(chunkKey)), "foreground gate must see exact pending bridge chunks");
        require(sectionSnapshot.equals(Set.of(sectionKey)), "foreground gate must see exact pending section refreshes");

        chunks.drainOne(RendererFrameState.unavailable());
        sections.drainOne(RendererFrameState.unavailable());
        require(chunks.snapshotKeys().isEmpty(), "drained bridge chunk must leave the next pending snapshot");
        require(sections.snapshotKeys().isEmpty(), "drained section refresh must leave the next pending snapshot");
        require(chunkSnapshot.equals(Set.of(chunkKey)), "published bridge chunk snapshot must remain immutable");
        require(sectionSnapshot.equals(Set.of(sectionKey)), "published section snapshot must remain immutable");
    }

    private static void adaptsChunkDrainBudgetToRendererBacklog() {
        String previousBudget = System.getProperty(MAX_CHUNK_SNAPSHOTS_PER_FRAME_PROPERTY);
        try {
            System.clearProperty(MAX_CHUNK_SNAPSHOTS_PER_FRAME_PROPERTY);
            require(RenderObservationHooks.chunkSnapshotBudgetThisFrame(backlog(0, 0, 0, 48, 64, 32)) == 1,
                    "empty backlog should use the production default chunk snapshot budget");
            require(RenderObservationHooks.chunkSnapshotBudgetThisFrame(backlog(96, 0, 0, 48, 64, 32)) == 1,
                    "moderate scene backlog should keep production-default chunk extraction at the minimum");
            require(RenderObservationHooks.chunkSnapshotBudgetThisFrame(backlog(192, 0, 0, 48, 64, 32)) == 1,
                    "large scene backlog should keep production-default chunk extraction at the minimum");
            require(RenderObservationHooks.chunkSnapshotBudgetThisFrame(backlog(0, 0, 0, 48, 64, 32), true) == 16,
                    "bootstrap ingestion should batch immutable chunk snapshots until the first RT front commits");
            require(RenderObservationHooks.chunkSnapshotBudgetThisFrame(backlog(0, 64, 0, 48, 64, 32), true) == 2,
                    "bootstrap ingestion must remain bounded under CPU backpressure");

            System.setProperty(MAX_CHUNK_SNAPSHOTS_PER_FRAME_PROPERTY, "8");
            require(RenderObservationHooks.chunkSnapshotBudgetThisFrame(backlog(0, 0, 0, 48, 64, 32)) == 8,
                    "empty backlog should honor the configured chunk snapshot budget");
            require(RenderObservationHooks.chunkSnapshotBudgetThisFrame(backlog(96, 0, 0, 48, 64, 32)) == 4,
                    "moderate scene backlog should halve configured chunk extraction");
            require(RenderObservationHooks.chunkSnapshotBudgetThisFrame(backlog(192, 0, 0, 48, 64, 32)) == 2,
                    "large scene backlog should quarter configured chunk extraction");
            require(RenderObservationHooks.chunkSnapshotBudgetThisFrame(backlog(0, 64, 0, 48, 64, 32)) == 1,
                    "full CPU build queue should reduce chunk extraction to one chunk");
            require(RenderObservationHooks.chunkSnapshotBudgetThisFrame(backlog(0, 0, 32, 48, 64, 32)) == 1,
                    "full completed-build queue should reduce chunk extraction to one chunk");
        } finally {
            if (previousBudget == null) {
                System.clearProperty(MAX_CHUNK_SNAPSHOTS_PER_FRAME_PROPERTY);
            } else {
                System.setProperty(MAX_CHUNK_SNAPSHOTS_PER_FRAME_PROPERTY, previousBudget);
            }
        }
    }

    private static void drainsDirtySectionRefreshesUnderRendererBacklog() {
        String previousBudget = System.getProperty(MAX_DIRTY_SECTION_REFRESHES_PER_FRAME_PROPERTY);
        try {
            System.clearProperty(MAX_DIRTY_SECTION_REFRESHES_PER_FRAME_PROPERTY);
            require(RenderObservationHooks.dirtySectionRefreshBudgetThisFrame(backlog(0, 0, 0, 48, 64, 32)) == 8,
                    "empty backlog should use the production dirty-section refresh budget");
            require(RenderObservationHooks.dirtySectionRefreshBudgetThisFrame(backlog(1, 0, 0, 48, 64, 32)) == 4,
                    "pending scene sections should reduce but not starve dirty-section refreshes");
            require(RenderObservationHooks.dirtySectionRefreshBudgetThisFrame(backlog(0, 1, 0, 48, 64, 32)) == 4,
                    "light CPU work should reduce but not starve dirty-section refreshes");
            require(RenderObservationHooks.dirtySectionRefreshBudgetThisFrame(backlog(0, 0, 1, 48, 64, 32)) == 4,
                    "light completed-build work should reduce but not starve dirty-section refreshes");
            require(RenderObservationHooks.dirtySectionRefreshBudgetThisFrame(backlog(0, 64, 0, 48, 64, 32)) == 1,
                    "full CPU build queue should leave one dirty-section refresh moving");
            require(RenderObservationHooks.dirtySectionRefreshBudgetThisFrame(backlog(0, 0, 32, 48, 64, 32)) == 1,
                    "full completed-build queue should leave one dirty-section refresh moving");

            System.setProperty(MAX_DIRTY_SECTION_REFRESHES_PER_FRAME_PROPERTY, "6");
            require(RenderObservationHooks.dirtySectionRefreshBudgetThisFrame(backlog(0, 0, 0, 48, 64, 32)) == 6,
                    "empty backlog should honor configured dirty-section refresh budget");
            require(RenderObservationHooks.dirtySectionRefreshBudgetThisFrame(backlog(32, 0, 0, 48, 64, 32)) == 3,
                    "moderate renderer backlog should reduce but continue dirty-section refreshes");
            require(RenderObservationHooks.dirtySectionRefreshBudgetThisFrame(backlog(192, 0, 0, 48, 64, 32)) == 1,
                    "large renderer backlog should keep at least one dirty-section refresh moving");
        } finally {
            if (previousBudget == null) {
                System.clearProperty(MAX_DIRTY_SECTION_REFRESHES_PER_FRAME_PROPERTY);
            } else {
                System.setProperty(MAX_DIRTY_SECTION_REFRESHES_PER_FRAME_PROPERTY, previousBudget);
            }
        }
    }

    private static void rejectsNonClientSceneOwners() {
        require(!RenderObservationHooks.ownsClientRenderScene(null),
                "missing world ownership must not enter the client RT scene");
        require(!RenderObservationHooks.ownsClientRenderScene(new Object()),
                "non-client world ownership must not enter the client RT scene");
    }

    private static void derivesVanillaBlockDirtySectionKeys() {
        requireSectionKeys(
                RenderObservationHooks.dirtySectionKeysForBlockMutation(new net.minecraft.core.BlockPos(8, 72, 8)),
                Set.of(new SectionKey(0, 4, 0)),
                "interior block edit should dirty only its containing section"
        );
        requireSectionKeys(
                RenderObservationHooks.dirtySectionKeysForBlockMutation(new net.minecraft.core.BlockPos(15, 72, 15)),
                Set.of(
                        new SectionKey(0, 4, 0),
                        new SectionKey(1, 4, 0),
                        new SectionKey(0, 4, 1),
                        new SectionKey(1, 4, 1)
                ),
                "horizontal section-edge edit should dirty the four touched sections"
        );
        requireSectionKeys(
                RenderObservationHooks.dirtySectionKeysForBlockMutation(new net.minecraft.core.BlockPos(15, 63, 15)),
                Set.of(
                        new SectionKey(0, 3, 0),
                        new SectionKey(1, 3, 0),
                        new SectionKey(0, 4, 0),
                        new SectionKey(1, 4, 0),
                        new SectionKey(0, 3, 1),
                        new SectionKey(1, 3, 1),
                        new SectionKey(0, 4, 1),
                        new SectionKey(1, 4, 1)
                ),
                "triple section-edge edit should dirty exactly the eight touched sections"
        );
        requireSectionKeys(
                RenderObservationHooks.dirtySectionKeysForBlockMutation(new net.minecraft.core.BlockPos(-1, 72, -1)),
                Set.of(
                        new SectionKey(-1, 4, -1),
                        new SectionKey(0, 4, -1),
                        new SectionKey(-1, 4, 0),
                        new SectionKey(0, 4, 0)
                ),
                "negative block coordinates should use floor division like vanilla SectionPos"
        );
    }

    private static void decodesMinecraftCameraOrientationHandedness() {
        RenderObservationHooks.CameraBasis north = cameraBasisFromMinecraftRotation(180.0F, 0.0F);
        requireNear(north.forward().x(), 0.0F, "yaw 180 forward x");
        requireNear(north.forward().y(), 0.0F, "yaw 180 forward y");
        requireNear(north.forward().z(), -1.0F, "yaw 180 should look north");
        requireNear(north.right().x(), 1.0F, "yaw 180 right x should point east");
        requireNear(north.right().z(), 0.0F, "yaw 180 right z");

        RenderObservationHooks.CameraBasis east = cameraBasisFromMinecraftRotation(-90.0F, 0.0F);
        requireNear(east.forward().x(), 1.0F, "yaw -90 should look east");
        requireNear(east.forward().z(), 0.0F, "yaw -90 forward z");
        requireNear(east.right().x(), 0.0F, "yaw -90 right x");
        requireNear(east.right().z(), 1.0F, "yaw -90 right should point south");

        RenderObservationHooks.CameraBasis west = cameraBasisFromMinecraftRotation(90.0F, 0.0F);
        requireNear(west.forward().x(), -1.0F, "yaw 90 should look west");
        requireNear(west.forward().z(), 0.0F, "yaw 90 forward z");
        requireNear(west.right().x(), 0.0F, "yaw 90 right x");
        requireNear(west.right().z(), -1.0F, "yaw 90 right should point north");

        RenderObservationHooks.CameraBasis steepUp = cameraBasisFromMinecraftRotation(180.0F, -89.0F);
        require(steepUp.forward().y() > 0.99F, "negative Minecraft xRot should pitch the forward vector upward");
        require(steepUp.up().z() > 0.0F, "steep upward pitch should keep up vector finite and screen-up consistent");

        RenderObservationHooks.CameraBasis steepDown = cameraBasisFromMinecraftRotation(180.0F, 89.0F);
        require(steepDown.forward().y() < -0.99F, "positive Minecraft xRot should pitch the forward vector downward");
        require(steepDown.up().z() < 0.0F, "steep downward pitch should keep up vector finite and screen-up consistent");
    }

    private static RenderObservationHooks.CameraBasis cameraBasisFromMinecraftRotation(float yRot, float xRot) {
        Quaternionf orientation = new Quaternionf().rotationYXZ(
                (float) Math.PI - yRot * ((float) Math.PI / 180.0F),
                -xRot * ((float) Math.PI / 180.0F),
                0.0F
        );
        RenderObservationHooks.CameraBasis basis = RenderObservationHooks.CameraBasis.fromOrientation(orientation);
        require(basis != null, "camera basis should decode Minecraft orientation");
        return basis;
    }

    private static RendererUpdateLoop.BacklogSnapshot backlog(
            int pendingSceneSections,
            int pendingCpuBuilds,
            int completedCpuBuildsWaiting,
            int adaptiveSectionSnapshotsPerFrame,
            int maxCpuBuildsInFlight,
            int maxCompletedBuildsWaiting
    ) {
        return new RendererUpdateLoop.BacklogSnapshot(
                pendingSceneSections,
                0,
                pendingCpuBuilds,
                completedCpuBuildsWaiting,
                adaptiveSectionSnapshotsPerFrame,
                48,
                8,
                maxCpuBuildsInFlight,
                maxCompletedBuildsWaiting
        );
    }

    private static RendererFrameState frameStateAt(long sequence, double cameraX, double cameraY, double cameraZ) {
        return new RendererFrameState(
                sequence,
                true,
                1280,
                720,
                cameraX,
                cameraY,
                cameraZ,
                15.0F,
                180.0F,
                0.0F,
                0.0F,
                -1.0F,
                1.0F,
                0.0F,
                0.0F,
                0.0F,
                1.0F,
                0.0F,
                1.0F,
                1.0F,
                1.0F,
                0.0F,
                -1.0F,
                0.0F,
                true,
                true
        );
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    private static void requireNear(float actual, float expected, String message) {
        if (Math.abs(actual - expected) > 1.0e-5F) {
            throw new AssertionError(message + ": expected=" + expected + ", actual=" + actual);
        }
    }

    private static void requireSectionKeys(List<SectionKey> actual, Set<SectionKey> expected, String message) {
        Set<SectionKey> actualSet = Set.copyOf(actual);
        require(actual.size() == actualSet.size(), message + ": duplicate section keys in " + actual);
        require(actualSet.equals(expected), message + ": expected=" + expected + ", actual=" + actualSet);
    }
}
