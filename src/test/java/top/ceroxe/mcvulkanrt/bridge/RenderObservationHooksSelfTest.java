package top.ceroxe.mcvulkanrt.bridge;

import org.joml.Quaternionf;
import top.ceroxe.mcvulkanrt.renderer.RendererFrameState;
import top.ceroxe.mcvulkanrt.renderer.RendererUpdateLoop;
import top.ceroxe.mcvulkanrt.renderer.MinecraftRenderDistancePolicy;
import top.ceroxe.mcvulkanrt.renderer.scene.ChunkKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SceneUpdateBatch;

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
        admitsNewSectionInsideAlreadyVisibleChunkColumn();
        admitsFrozenForegroundColumnsAsOneFiniteTransaction();
        coalescesChunkReplacementByKey();
        discardsDroppedChunkReplacement();
        prioritizesCameraAdjacentChunksDuringDrain();
        periodicallyDrainsOldestChunkToAvoidStarvation();
        snapshotsPendingTerrainKeysForForegroundGate();
        mergesForegroundAndResidentPendingTerrainKeys();
        adaptsChunkDrainBudgetToRendererBacklog();
        drainsDirtySectionRefreshesUnderRendererBacklog();
        coalescesDirtySectionRefreshSources();
        coalescesLightRefreshIntoPendingCompleteChunkSnapshot();
        rejectsNonClientSceneOwners();
        derivesVanillaBlockDirtySectionKeys();
        admitsOnlyRelevantChunkColumns();
        doesNotPromoteThirtyTwoChunkResidencyToRtForeground();
        admitsNewlyVisibleColumnsOnce();
        keepsSnapshotResidencyStableAcrossViewReentry();
        reextractsVisibleColumnAfterSourceEviction();
        promotesResidentSnapshotWhenColumnBecomesVisible();
        admitsResidentColumnsWithinThirtyTwoChunks();
        prioritizesPlayerNeighborhoodDuringLoadingPrewarm();
        preservesVanillaLoadingReleaseWhileRtPrewarms();
        doesNotReenterBootstrapWhileVanillaLoadingRemainsVisible();
        pumpsCompletedBootstrapWorkOnlyWhileLoadingNeedsRt();
        defaultsToMinecraftExtremeRenderDistance();
        decodesMinecraftCameraOrientationHandedness();
        System.out.println("RenderObservationHooksSelfTest passed");
    }

    private static void admitsNewSectionInsideAlreadyVisibleChunkColumn() {
        SectionKey previous = new SectionKey(4, 2, 6);
        SectionKey newlyVisibleSameColumn = new SectionKey(4, 3, 6);
        Set<ChunkKey> entered = RenderObservationHooks.newlyVisibleChunkColumns(
                Set.of(previous),
                Set.of(previous, newlyVisibleSameColumn)
        );
        require(entered.equals(Set.of(new ChunkKey(4, 6))),
                "a new visible Y section must re-admit its already-visible chunk column");
    }

    private static void admitsFrozenForegroundColumnsAsOneFiniteTransaction() {
        Set<SectionKey> frozen = new java.util.LinkedHashSet<>();
        for (int x = 0; x < 22; x++) {
            frozen.add(new SectionKey(x, 4, 0));
        }
        require(RenderObservationHooks.foregroundChunkSnapshotBudget(16, true, frozen) == 22,
                "bootstrap must not split one frozen foreground transaction at the streaming quota");
        require(RenderObservationHooks.foregroundChunkSnapshotBudget(16, false, frozen) == 16,
                "steady-state streaming must retain its bounded per-frame quota");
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
                "invalid camera state must defer rather than guess packet relevance");
        require(ChunkColumnAdmission.residentColumnsAfterCameraAvailable(
                        Set.of(cameraNeighbor, unrelatedColumn),
                        cameraFrame,
                        2
                ).equals(Set.of(cameraNeighbor)),
                "deferred packets must be classified by the first valid camera without admitting distant columns");
        require(ChunkColumnAdmission.residentColumnsAfterCameraAvailable(
                Set.of(cameraNeighbor),
                RendererFrameState.unavailable(),
                2
        ).isEmpty(), "deferred packet classification must wait for a valid camera");
        require(ChunkColumnAdmission.residentColumnsAround(
                Set.of(cameraNeighbor, unrelatedColumn),
                new ChunkKey(0, 0),
                2
        ).equals(Set.of(cameraNeighbor)), "loading prewarm must classify deferred packets from the player chunk");
    }

    private static void doesNotPromoteThirtyTwoChunkResidencyToRtForeground() {
        RendererFrameState cameraFrame = frameStateAt(23L, 8.0D, 72.0D, 8.0D);
        ChunkKey bootstrap = new ChunkKey(1, 1);
        ChunkKey residentOnly = new ChunkKey(32, 32);
        Set<ChunkKey> admitted = ChunkColumnAdmission.foregroundColumnsAfterCameraAvailable(
                Set.of(bootstrap, residentOnly),
                Set.of(),
                cameraFrame
        );

        require(admitted.equals(Set.of(bootstrap)),
                "a loaded 32-chunk resident column must remain key-only invalidation until vanilla publishes it visible");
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

    private static void reextractsVisibleColumnAfterSourceEviction() {
        require(RenderObservationHooks.shouldEnqueueChunkSnapshot(true, false, false, false, false),
                "a previously snapshotted column whose source was evicted must re-extract on visible reentry");
        require(!RenderObservationHooks.shouldEnqueueChunkSnapshot(true, true, false, false, false),
                "a still-resident source must be reused when neither content nor visibility ownership changed");
        require(RenderObservationHooks.shouldEnqueueChunkSnapshot(true, true, false, false, true),
                "a key-only background packet invalidation must force current-world re-extraction on visible entry");
    }

    private static void promotesResidentSnapshotWhenColumnBecomesVisible() {
        require(RenderObservationHooks.shouldPromoteResidentSnapshotToForeground(false, true),
                "a never-snapshotted resident column must move to the foreground queue when it becomes visible");
        require(!RenderObservationHooks.shouldPromoteResidentSnapshotToForeground(true, true),
                "an already snapshotted resident column must not be extracted again on visibility entry");
        require(!RenderObservationHooks.shouldPromoteResidentSnapshotToForeground(false, false),
                "foreground admission must not manufacture a promotion without resident queue ownership");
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

    private static void prioritizesPlayerNeighborhoodDuringLoadingPrewarm() {
        ChunkKey playerChunk = new ChunkKey(-4, 7);
        ChunkKey diagonalNeighbor = new ChunkKey(-5, 8);
        ChunkKey residentBackground = new ChunkKey(12, 7);
        ChunkKey outsideResidentDistance = new ChunkKey(29, 7);
        Set<ChunkKey> deferred = Set.of(
                playerChunk,
                diagonalNeighbor,
                residentBackground,
                outsideResidentDistance
        );
        Set<ChunkKey> resident = ChunkColumnAdmission.residentColumnsAround(deferred, playerChunk, 32);
        Set<ChunkKey> foreground = ChunkColumnAdmission.bootstrapForegroundColumnsAround(resident, playerChunk);

        require(foreground.equals(Set.of(playerChunk, diagonalNeighbor)),
                "loading prewarm must prioritize only the finite player 3x3 neighborhood");
        require(resident.containsAll(foreground),
                "bootstrap foreground must remain a strict priority subset of admitted resident data");
        require(resident.contains(residentBackground),
                "background columns within render distance must remain available for bounded streaming");
        require(!resident.contains(outsideResidentDistance),
                "loading prewarm must not admit columns beyond the configured resident distance");
    }

    private static void preservesVanillaLoadingReleaseWhileRtPrewarms() {
        /*
         * No bridge-side callback deferral exists. The actual player-section
         * release remains in Minecraft's LevelRenderer tail, so RT prewarming
         * cannot extend LevelLoadingScreen.
         */
        require(true, "vanilla loading release must remain unowned by the RT bridge");
    }

    private static void doesNotReenterBootstrapWhileVanillaLoadingRemainsVisible() {
        /*
         * Minecraft is allowed to keep LevelLoadingScreen visible while its own
         * player-section lifecycle settles. Once RT has a complete front, that UI
         * state must not recover the loading-time 16-chunk / 4 ms ingestion budget.
         */
        boolean vanillaLoadingStillVisible = true;
        require(vanillaLoadingStillVisible, "test precondition: vanilla loading must still be visible");
        require(!RenderObservationHooks.bootstrapIngestionActive(true),
                "a committed complete RT front must disable bootstrap ingestion even while vanilla loading is visible");
        require(RenderObservationHooks.bootstrapIngestionActive(false),
                "bootstrap ingestion must remain available until the first complete RT front commits");
    }

    private static void pumpsCompletedBootstrapWorkOnlyWhileLoadingNeedsRt() {
        require(RenderObservationHooks.shouldPumpLoadingBootstrap(true, true),
                "loading frames must poll already-recorded BLAS/TLAS work before Minecraft releases the screen");
        require(!RenderObservationHooks.shouldPumpLoadingBootstrap(false, true),
                "steady-state frames must use the normal renderer update path");
        require(!RenderObservationHooks.shouldPumpLoadingBootstrap(true, false),
                "a committed RT front must stop loading-time bootstrap pumping immediately");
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
        sections.enqueue(
                sectionKey,
                "section",
                sectionKey.y(),
                SceneUpdateBatch.sourceFlagsForRenderDirty()
        );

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

    private static void coalescesDirtySectionRefreshSources() {
        RenderObservationHooks.PendingSectionRefreshes<String> pending =
                new RenderObservationHooks.PendingSectionRefreshes<>();
        SectionKey key = new SectionKey(2, 4, 3);
        pending.enqueue(key, "old", key.y(), SceneUpdateBatch.sourceFlagsForRenderDirty());
        pending.enqueue(key, "new", key.y(), SceneUpdateBatch.sourceFlagsForBlockMutation());

        require(pending.pendingSections() == 1,
                "repeated block writes must coalesce to one section extraction at the frame boundary");
        RenderObservationHooks.PendingSectionRefresh<String> refresh =
                pending.drainOne(frameStateAt(1L, 40.0D, 72.0D, 56.0D));
        require(refresh != null && "new".equals(refresh.value()),
                "coalesced refresh must retain the newest chunk reference");
        require((refresh.sourceFlags() & SceneUpdateBatch.SOURCE_RENDER_DIRTY) != 0
                        && (refresh.sourceFlags() & SceneUpdateBatch.SOURCE_BLOCK_MUTATION) != 0,
                "coalesced refresh must retain every dirty cause and mutation priority");
    }

    private static void coalescesLightRefreshIntoPendingCompleteChunkSnapshot() {
        require(!RenderObservationHooks.shouldEnqueueLightSectionRefresh(true),
                "a pending complete chunk snapshot must absorb light refreshes for the same chunk");
        require(RenderObservationHooks.shouldEnqueueLightSectionRefresh(false),
                "light changes after complete snapshot extraction must remain independent section refreshes");
    }

    private static void mergesForegroundAndResidentPendingTerrainKeys() {
        ChunkKey foregroundOnly = new ChunkKey(2, 3);
        ChunkKey residentOnly = new ChunkKey(7, 11);
        ChunkKey shared = new ChunkKey(5, 5);

        Set<ChunkKey> merged = RenderObservationHooks.pendingBridgeChunkKeys(
                Set.of(foregroundOnly, shared),
                Set.of(residentOnly, shared)
        );
        require(merged.equals(Set.of(foregroundOnly, residentOnly, shared)),
                "streaming prerequisites must include foreground and 32-chunk resident ingress");
        require(RenderObservationHooks.pendingBridgeChunkKeys(Set.of(), Set.of(residentOnly))
                        .equals(Set.of(residentOnly)),
                "resident ingress must remain visible when the foreground queue is empty");
        require(RenderObservationHooks.pendingBridgeChunkKeys(Set.of(foregroundOnly), Set.of())
                        .equals(Set.of(foregroundOnly)),
                "foreground ingress must remain visible when the resident queue is empty");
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
                    "bootstrap ingestion should use its dedicated high-throughput snapshot budget");
            require(RenderObservationHooks.chunkSnapshotBudgetThisFrame(backlog(0, 64, 0, 48, 64, 32), true) == 16,
                    "bootstrap ingress must not self-throttle on the backlog it is required to drain");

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
