package top.ceroxe.mcvulkanrt.renderer;

import top.ceroxe.mcvulkanrt.renderer.scene.ChunkKey;
import top.ceroxe.mcvulkanrt.renderer.scene.ChunkSnapshot;
import top.ceroxe.mcvulkanrt.renderer.scene.SceneCacheBudget;
import top.ceroxe.mcvulkanrt.renderer.scene.SceneDatabase;
import top.ceroxe.mcvulkanrt.renderer.scene.SceneUpdateBatch;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionGeometryCache;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionMaterialCache;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionMeshCache;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionVoxelSnapshot;
import top.ceroxe.mcvulkanrt.renderer.rt.material.RtBlendMode;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

public final class RendererUpdateLoopSelfTest {
    private static final long WAIT_TIMEOUT_NANOS = 5_000_000_000L;

    private RendererUpdateLoopSelfTest() {
    }

    public static void main(String[] args) {
        suppressesVisibilityRecaptureForResolvedEmptySections();
        carriesLatestFrameStateOnEmptyAndChangedUpdates();
        rejectsRetainedGeometryCacheInMeshCommitLoop();
        drainsDynamicOnlySceneWithoutTerrainResults();
        rejectsMismatchedExplicitCommitPlans();
        drainsCollectedDynamicFactsWithoutTerrainResults();
        drainsCollectedWeatherAndEnvironmentWithoutTerrainResults();
        drainsFrameScopedSkyWeatherAndFogTogether();
        publishesCollectedEnvironmentClockChurnWithoutWorldTlasWork();
        drainsFrameScopedDynamicClearWithoutRetainingOldFacts();
        preservesDynamicContentAcrossLightmapOnlyPublication();
        keepsPublicationRevisionMonotonicAcrossDirectSceneAndCollectedClear();
        rejectsConflictingPayloadForOneLightmapRevision();
        directDynamicSceneDiscardsOlderCollectedFacts();
        offloadsLargeChunkSnapshotBatches();
        prioritizesPublishedForegroundBeforeCameraDistance();
        prioritizesCameraAdjacentSectionsDuringSnapshotDrain();
        sceneBackedPendingWorkResolvesOnlyLatestResidentGeneration();
        periodicallyDrainsOldestSectionToAvoidCameraPriorityStarvation();
        keepsBackpressuredRequeuesEligibleForFairDrain();
        preservesStreamingNeighborAgeAcrossBackpressureRequeue();
        preservesNewerIngressAcrossOlderBackpressureRequeue();
        coalescesBootstrapNeighborLaneUntilDirectWorkSettles();
        coalescesSuccessorNeighborLaneWithoutStarvingBackgroundDirectWork();
        coalescesStreamingNeighborAcrossAdjacentBridgeWave();
        backfillAccountsForPendingAndSubmittedTerrainWork();
        reusesGenerationKeyedPendingTerrainMetadata();
        streamsGeometryBeforePendingChunkNeighborsSettle();
        preservesBatchSourceAcrossPendingWorkSplitsAndRequeues();
        keepsPumpingPendingWorkOnEmptySceneFrames();
        drainsMaterialOnlySectionUpdatesWithoutMeshRebuild();
        pausesSubmissionsWhenCpuPipelineIsBackpressured();
        countsQueuedCpuWorkAsBackpressure();
        drainsCompletedBuildsWithinFrameBudget();
        adaptsCompletedBuildCommitBudgetToRenderThreadCost();
        drainsCompletedBuildsWithinMeshByteBudget();
        replacesStalePendingSectionWork();
        fastPathsEmptyAirSections();
        emitsCommitPlanForSectionRemoval();
        emitsCommitPlanForFullResync();
        keepsCommittedFrontOutOfLoadingBootstrap();
        System.out.println("RendererUpdateLoopSelfTest passed");
    }

    private static void suppressesVisibilityRecaptureForResolvedEmptySections() {
        SectionKey resolvedAir = new SectionKey(4, 3, 8);
        SectionKey resolvedMesh = new SectionKey(4, 4, 8);
        SectionKey missingEverything = new SectionKey(4, 5, 8);
        Set<SectionKey> missingSources = Set.of(resolvedAir, resolvedMesh, missingEverything);

        Set<SectionKey> missingBoth = RendererCore.missingAfterResolvedOutput(
                missingSources,
                Set.of(resolvedAir, resolvedMesh)
        );
        require(missingBoth.equals(Set.of(missingEverything)),
                "source eviction must not re-admit resolved air or retained mesh output");
        require(RendererCore.missingAfterResolvedOutput(missingSources, Set.of()).equals(missingSources),
                "source and output eviction together must preserve explicit recovery admission");

        SceneDatabase database = new SceneDatabase();
        require(database.missingResidentSectionSourcesWithoutResolvedOutput(
                        missingSources,
                        Set.of(resolvedAir, resolvedMesh)
                ).equals(Set.of(missingEverything)),
                "single-lock source/output query must suppress resolved empty sections without an intermediate set");
    }

    private static void carriesLatestFrameStateOnEmptyAndChangedUpdates() {
        SceneDatabase database = new SceneDatabase();
        try (RendererUpdateLoop loop = updateLoop(database, 1, 1)) {
            RendererFrameState frameState = frameState(17L, 1280, 720);
            loop.updateFrameState(frameState);

            RendererFrameUpdate empty = loop.drainFrameUpdates();
            require(empty.frameState().equals(frameState), "empty updates should carry the latest frame state");

            SectionKey key = new SectionKey(1, 0, 1);
            database.replaceChunkSnapshot(new ChunkSnapshot(new ChunkKey(1, 1), 0, List.of(filledSection(key, 55))));
            RendererFrameUpdate changed = drainUntil(loop, update -> update.hasChanges()
                    && update.meshResult().builtInBatch() == 1, "changed update should eventually be built");
            require(changed.frameState().equals(frameState), "changed updates should carry the latest frame state");
            require(changed.commitPlan().hasTerrainWork(), "changed terrain update should publish RT terrain work");
            require(changed.commitPlan().sectionMeshCount() == 1,
                    "changed terrain update should publish one section mesh in the RT commit plan");
            require(changed.commitPlan().materialSectionCount() == 1,
                    "changed terrain update should publish one material section in the RT commit plan");
            require(changed.commitPlan().hasMaterialWork(),
                    "section mesh upload should be visible as RT material-slot work");
            require(changed.commitPlan().sectionTriangles() == changed.meshResult().trianglesInBatch(),
                    "RT commit plan triangle count must match mesh cache result");
        }
    }

    private static void rejectsRetainedGeometryCacheInMeshCommitLoop() {
        RuntimeException failure = expectFailure(() -> new RendererUpdateLoop(
                new SceneDatabase(),
                new SectionMaterialCache(),
                new SectionGeometryCache(),
                new SectionMeshCache()
        ));
        require(failure instanceof IllegalArgumentException,
                "mesh commit loop must reject a retained object-geometry cache");
        require(failure.getMessage().contains("packed meshes"),
                "rejection should state the single committed geometry authority");
    }

    private static void drainsDynamicOnlySceneWithoutTerrainResults() {
        SceneDatabase database = new SceneDatabase();
        try (RendererUpdateLoop loop = updateLoop(database, 1, 1)) {
            RendererFrameState frameState = frameState(18L, 1280, 720);
            DynamicRenderScene scene = representativeDynamicScene(3L);
            loop.updateFrameState(frameState);
            loop.submitDynamicScene(scene);

            RendererFrameUpdate update = loop.drainFrameUpdates();
            require(update.hasChanges(), "dynamic-only update should be a changed frame");
            require(!update.hasTerrainChanges(), "dynamic-only update must not report terrain changes");
            require(update.hasDynamicContent(), "dynamic-only update should carry dynamic content");
            require(update.meshResult() == null, "dynamic-only update must not require terrain mesh results");
            require(update.dynamicScene().equals(scene), "dynamic scene should drain unchanged");
            require(update.frameState().equals(frameState), "dynamic-only update should carry frame state");
            require(update.commitPlan().dynamicSceneUpdate(),
                    "dynamic-only update should publish dynamic scene work in the RT commit plan");
            require(update.commitPlan().dynamicTlasGeometryContent(),
                    "MODEL dynamic primitives should be visible as TLAS geometry content");
            require(update.commitPlan().hasWorldTlasWork(),
                    "MODEL dynamic primitives should publish world TLAS work");
            require(!update.commitPlan().hasTerrainWork(),
                    "dynamic-only update must not publish terrain work in the RT commit plan");
            require(loop.lastChangedUpdate().equals(update), "last changed update should track dynamic-only frames");
            require(loop.summary().contains("submittedDynamicScenes=1"), "summary should count submitted dynamic scenes");
            require(loop.summary().contains("drainedDynamicScenes=1"), "summary should count drained dynamic scenes");
            require(loop.summary().contains("drainedDynamicElements=" + scene.totalElements()),
                    "summary should count drained dynamic elements");

            RendererFrameUpdate empty = loop.drainFrameUpdates();
            require(!empty.hasChanges(), "dynamic scene should be consumed once");
            require(empty.dynamicScene().equals(DynamicRenderScene.empty()), "empty update should not retain old dynamic content");
        }
    }

    private static void keepsCommittedFrontOutOfLoadingBootstrap() {
        require(!RendererCore.bootstrapTerrainPreparationRequired(true),
                "a committed RT front must keep terrain preparation on bounded frame-end streaming");
        require(RendererCore.bootstrapTerrainPreparationRequired(false),
                "terrain preparation must remain available until the first complete RT front commits");
    }

    private static void drainsMaterialOnlySectionUpdatesWithoutMeshRebuild() {
        SceneDatabase database = new SceneDatabase();
        SectionKey key = new SectionKey(21, 0, 22);
        try (RendererUpdateLoop loop = updateLoop(database, 1, 1)) {
            database.replaceChunkSnapshot(new ChunkSnapshot(key.chunkKey(), 0, List.of(filledSection(key, 55))));
            drainUntil(loop, update -> update.hasChanges()
                    && update.meshResult().builtInBatch() == 1, "initial terrain section should build mesh once");

            database.replaceChunkSnapshot(new ChunkSnapshot(key.chunkKey(), 0, List.of(recoloredSection(key, 55, 0x336699))));
            RendererFrameUpdate materialOnly = drainUntil(loop, update -> update.hasChanges()
                    && update.materialResult().updatedInBatch() == 1, "material-only section update should drain");

            require(materialOnly.materialResult().updatedInBatch() == 1,
                    "material-only update should refresh section material payload");
            require(materialOnly.geometryResult().builtInBatch() == 0,
                    "material-only update must not rebuild section geometry");
            require(materialOnly.meshResult().builtInBatch() == 0,
                    "material-only update must not rebuild mesh or BLAS input");
            require(materialOnly.batch().hasMaterialOnlySourceForSection(key),
                    "material-only update should carry explicit diagnostics source");
        }
    }

    private static void reusesGenerationKeyedPendingTerrainMetadata() {
        SceneDatabase database = new SceneDatabase();
        SectionKey key = new SectionKey(23, 0, 24);
        try (RendererUpdateLoop loop = updateLoop(database, 1, 1)) {
            PendingTerrainMetadata empty = loop.snapshotPendingTerrainMetadata();
            require(loop.snapshotPendingTerrainMetadata() == empty,
                    "stable pending terrain reads must retain one immutable publication");

            database.replaceBlockMutationSectionSnapshot(filledSection(key, 71));
            PendingTerrainMetadata scenePending = loop.snapshotPendingTerrainMetadata();
            int expectedFlags = SceneUpdateBatch.sourceFlagsForDirectContent(
                    SceneUpdateBatch.sourceFlagsForBlockMutation()
            );
            require(scenePending != empty && scenePending.sectionKeys().equals(Set.of(key)),
                    "scene mutation must invalidate pending terrain membership");
            require(scenePending.revisions().get(key) == 1L,
                    "first pending scene generation must target content revision one");
            require((scenePending.sourceFlags().get(key) & expectedFlags) == expectedFlags,
                    "scene publication must retain direct block-mutation provenance");
            require(loop.snapshotPendingTerrainSectionKeys() == scenePending.sectionKeys()
                            && loop.snapshotPendingTerrainSectionRevisions() == scenePending.revisions()
                            && loop.snapshotPendingTerrainSectionSourceFlags() == scenePending.sourceFlags(),
                    "legacy pending terrain views must reuse the same combined publication lanes");
            require(expectFailure(() -> scenePending.sectionKeys().remove(key)) instanceof UnsupportedOperationException,
                    "shared pending membership view must reject external mutation");
            require(expectFailure(() -> scenePending.revisions().put(key, 99L)) instanceof UnsupportedOperationException,
                    "shared pending revision lane must reject external mutation");
            require(expectFailure(() -> scenePending.sourceFlags().put(key, 0)) instanceof UnsupportedOperationException,
                    "shared pending source lane must reject external mutation");

            loop.drainFrameUpdates();
            PendingTerrainMetadata buildPending = loop.snapshotPendingTerrainMetadata();
            require(buildPending != scenePending && buildPending.sectionKeys().equals(Set.of(key)),
                    "queue drain and build-ticket publication must invalidate metadata once");
            require(buildPending.revisions().get(key) == 1L,
                    "build-ticket transition must preserve its target content revision");
            require((buildPending.sourceFlags().get(key) & expectedFlags) == expectedFlags,
                    "build-ticket transition must preserve accumulated source flags");
            require(loop.snapshotPendingTerrainMetadata() == buildPending,
                    "visual decisions must reuse metadata while scene, queue, and ticket generations are stable");

            drainUntil(loop, update -> update.hasChanges() && update.meshResult().builtInBatch() == 1,
                    "pending terrain metadata test section should complete its first build");
            require(loop.snapshotPendingTerrainMetadata().sectionKeys().isEmpty(),
                    "completed build ticket must retire pending terrain metadata");

            database.replaceBlockMutationSectionSnapshot(filledSection(key, 72));
            PendingTerrainMetadata successor = loop.snapshotPendingTerrainMetadata();
            require(successor.revisions().get(key) == 2L,
                    "successor scene mutation must derive revision from the committed content generation");
            require((successor.sourceFlags().get(key) & expectedFlags) == expectedFlags,
                    "successor publication must not lose source flags after cache reuse");
        }
    }

    private static void rejectsMismatchedExplicitCommitPlans() {
        SceneUpdateBatch emptyBatch = new SceneUpdateBatch(
                Set.of(),
                Set.of(),
                Set.of(),
                Set.of(),
                Map.of(),
                false,
                0L,
                0L,
                0L,
                0L,
                0L,
                0L,
                0L
        );
        DynamicRenderScene dynamicScene = representativeDynamicScene(21L);
        RendererFrameCommitPlan stalePlan = new RendererFrameCommitPlan(
                false,
                Set.of(),
                Set.of(),
                Map.of(),
                Set.of(),
                0,
                0L,
                0L,
                false,
                false,
                false
        );

        RuntimeException failure = expectFailure(() -> new RendererFrameUpdate(
                emptyBatch,
                null,
                null,
                null,
                frameState(21L, 1280, 720),
                RendererUpdateLoop.BacklogSnapshot.empty(),
                dynamicScene,
                stalePlan
        ));
        require(failure.getMessage().contains("commit plan"),
                "frame update should reject an explicit RT commit plan that disagrees with its payload");
    }

    private static void drainsCollectedDynamicFactsWithoutTerrainResults() {
        SceneDatabase database = new SceneDatabase();
        try (RendererUpdateLoop loop = updateLoop(database, 1, 1)) {
            RendererFrameState frameState = frameState(19L, 1280, 720);
            loop.updateFrameState(frameState);
            loop.submitDynamicPrimitive(new DynamicRenderScene.DynamicPrimitive(
                    33L,
                    DynamicRenderScene.PrimitiveKind.DROPPED_ITEM,
                    DynamicRenderScene.PrimitiveGeometryKind.IMPOSTOR,
                    2.0D,
                    65.0D,
                    -4.0D,
                    0.0F,
                    0.0F,
                    0.0F,
                    0.35F,
                    0xFFFFAA00,
                    0,
                    0x00F000F0,
                    true,
                    "dropped-item"
            ));

            RendererFrameUpdate update = loop.drainFrameUpdates();
            require(update.hasChanges(), "collected dynamic fact should produce a changed frame");
            require(!update.hasTerrainChanges(), "collected dynamic fact must not report terrain changes");
            require(update.dynamicScene().primitives().size() == 1, "collected primitive should drain into scene");
            require(update.dynamicScene().primitives().get(0).kind() == DynamicRenderScene.PrimitiveKind.DROPPED_ITEM,
                    "collected primitive kind should survive the update loop");
            require(!update.commitPlan().dynamicTlasGeometryContent(),
                    "IMPOSTOR primitives must stay on the analytic SSBO path");
            require(!update.commitPlan().hasWorldTlasWork(),
                    "analytic dynamic primitives must not force world TLAS work");
            require(loop.summary().contains("submittedDynamicFacts=1"),
                    "summary should count submitted dynamic facts");
            require(loop.summary().contains("dynamicCollector{revision=1"),
                    "summary should include collector drain status");
        }
    }

    private static void drainsCollectedWeatherAndEnvironmentWithoutTerrainResults() {
        SceneDatabase database = new SceneDatabase();
        try (RendererUpdateLoop loop = updateLoop(database, 1, 1)) {
            RendererFrameState frameState = frameState(29L, 1280, 720);
            loop.updateFrameState(frameState);
            loop.submitDynamicEnvironmentState(new DynamicRenderScene.EnvironmentState(
                    true,
                    0.2F,
                    0.3F,
                    0.4F,
                    1.0F,
                    8.0F,
                    96.0F,
                    112.0F,
                    128.0F,
                    160.0F,
                    192.0F,
                    true,
                    0xCC8899AA,
                    128.0F,
                    12,
                    2,
                    3000L,
                    0.25F,
                    true
            ));
            loop.submitDynamicWeatherColumn(new DynamicRenderScene.WeatherColumn(
                    DynamicRenderScene.WeatherKind.RAIN,
                    0.0D,
                    1.0D,
                    62.0F,
                    72.0F,
                    0.0F,
                    0.5F,
                    0x00F000F0,
                    0.8F
            ));

            RendererFrameUpdate update = loop.drainFrameUpdates();
            require(update.hasChanges(), "weather/environment facts should produce a changed frame");
            require(!update.hasTerrainChanges(), "weather/environment facts must not report terrain changes");
            require(update.dynamicScene().weatherColumns().size() == 1, "weather column should drain into dynamic scene");
            require(update.dynamicScene().environmentState().fogKnown(), "environment fog should drain into dynamic scene");
            require(update.commitPlan().dynamicSceneUpdate(),
                    "weather/environment update should publish dynamic scene work in the RT commit plan");
            require(!update.commitPlan().dynamicTlasGeometryContent(),
                    "weather/environment facts must not be promoted to TLAS geometry content");
            require(!update.commitPlan().hasWorldTlasWork(),
                    "weather/environment SSBO updates must not force world TLAS work");
        }
    }

    private static void drainsFrameScopedSkyWeatherAndFogTogether() {
        SceneDatabase database = new SceneDatabase();
        try (RendererUpdateLoop loop = updateLoop(database, 1, 1)) {
            RendererFrameState frameState = frameState(39L, 1920, 1080);
            loop.updateFrameState(frameState);
            loop.beginDynamicFrameCollection();
            loop.submitDynamicCelestialBody(new DynamicRenderScene.CelestialBody(
                    DynamicRenderScene.CelestialKind.SUN,
                    0.0F,
                    1.0F,
                    0.0F,
                    0.14F,
                    0xFFFFF2CC,
                    0,
                    1.0F
            ));
            loop.submitDynamicLight(new DynamicRenderScene.SceneLight(
                    0x5A5A5A5A5A5A5A5AL,
                    DynamicRenderScene.LightKind.SKY,
                    0.0D,
                    0.0D,
                    0.0D,
                    0.0F,
                    1.0F,
                    0.0F,
                    1.0F,
                    1.0F,
                    0xBBD7FF,
                    false
            ));
            loop.submitDynamicEnvironmentState(environmentState(4096L, 0.5F, 0.85F));
            loop.submitDynamicWeatherColumn(weatherColumn(0.9F));
            loop.endDynamicFrameCollection();

            RendererFrameUpdate update = loop.drainFrameUpdates();
            require(update.hasDynamicSceneUpdate(), "frame-scoped sky/weather/fog must publish RT dynamic work");
            require(update.dynamicScene().celestialBodies().size() == 1,
                    "sun/moon facts must survive LevelRenderer frame collection");
            require(update.dynamicScene().lights().size() == 1,
                    "sky light must survive LevelRenderer frame collection");
            require(update.dynamicScene().weatherColumns().size() == 1,
                    "rain/snow columns must survive LevelRenderer frame collection");
            require(update.dynamicScene().environmentState().fogKnown(),
                    "fog state must survive LevelRenderer frame collection");
            require(update.dynamicScene().environmentState().cloudKnown(),
                    "cloud state must survive LevelRenderer frame collection");
            require(!update.commitPlan().hasWorldTlasWork(),
                    "sky/weather/fog frame facts must remain dynamic SSBO work, not terrain/TLAS churn");
        }
    }

    private static void publishesCollectedEnvironmentClockChurnWithoutWorldTlasWork() {
        SceneDatabase database = new SceneDatabase();
        try (RendererUpdateLoop loop = updateLoop(database, 1, 1)) {
            RendererFrameState frameState = frameState(30L, 1280, 720);
            loop.updateFrameState(frameState);
            loop.beginDynamicFrameCollection();
            loop.submitDynamicEnvironmentState(environmentState(1000L, 0.1F, 1.0F));
            loop.submitDynamicWeatherColumn(weatherColumn(0.75F));
            loop.endDynamicFrameCollection();

            RendererFrameUpdate first = loop.drainFrameUpdates();
            require(first.hasDynamicSceneUpdate(), "first collected weather/environment frame should publish RT work");
            require(!first.commitPlan().hasWorldTlasWork(),
                    "MC weather/environment churn must not enter the world TLAS path");

            loop.updateFrameState(frameState(
                    31L,
                    1280,
                    720,
                    new RendererFrameEnvironment(1001L, 0.9F, 1.0F)
            ));
            loop.beginDynamicFrameCollection();
            loop.submitDynamicEnvironmentState(environmentState(1001L, 0.9F, 1.0F));
            loop.submitDynamicWeatherColumn(weatherColumn(0.75F));
            loop.endDynamicFrameCollection();

            RendererFrameUpdate repeated = loop.drainFrameUpdates();
            require(!repeated.hasDynamicSceneUpdate(),
                    "environment gameTime/partialTicks churn must remain frame-uniform work, not dynamic SSBO work");
            require(!repeated.commitPlan().hasWorldTlasWork(),
                    "environment clock animation must not enter the world TLAS path");
            require(repeated.frameState().frameEnvironment().gameTime() == 1001L,
                    "coalesced environment clock must remain owned by the current frame state");
            require(repeated.frameState().frameEnvironment().partialTicks() == 0.9F,
                    "coalesced environment partial ticks must remain owned by the current frame state");
            require(repeated.frameState().frameEnvironment().fogAlpha() == 1.0F,
                    "coalesced environment fog alpha must remain owned by the current frame state");

            loop.updateFrameState(frameState(32L, 1280, 720));
            loop.beginDynamicFrameCollection();
            loop.submitDynamicEnvironmentState(environmentState(1002L, 0.2F, 1.0F));
            loop.submitDynamicWeatherColumn(weatherColumn(0.55F));
            loop.endDynamicFrameCollection();

            RendererFrameUpdate changed = loop.drainFrameUpdates();
            require(changed.hasDynamicSceneUpdate(), "visible weather payload changes must still reach RT");
            require(!changed.commitPlan().hasWorldTlasWork(),
                    "visible weather payload changes must remain a dynamic SSBO update");
        }
    }

    private static void drainsFrameScopedDynamicClearWithoutRetainingOldFacts() {
        SceneDatabase database = new SceneDatabase();
        try (RendererUpdateLoop loop = updateLoop(database, 1, 1)) {
            RendererFrameState frameState = frameState(119L, 1280, 720);
            loop.updateFrameState(frameState);

            loop.beginDynamicFrameCollection();
            loop.submitDynamicPrimitive(new DynamicRenderScene.DynamicPrimitive(
                    34L,
                    DynamicRenderScene.PrimitiveKind.ENTITY,
                    DynamicRenderScene.PrimitiveGeometryKind.IMPOSTOR,
                    1.0D,
                    65.0D,
                    -2.0D,
                    0.0F,
                    0.0F,
                    0.0F,
                    0.45F,
                    0xFFFFCC55,
                    0,
                    0x00F000F0,
                    true,
                    "frame-scoped-entity"
            ));
            loop.endDynamicFrameCollection();

            RendererFrameUpdate content = loop.drainFrameUpdates();
            require(content.hasChanges(), "frame-scoped dynamic content should produce update");
            require(content.dynamicScene().hasRenderContent(), "frame-scoped content should be retained by RT");

            loop.beginDynamicFrameCollection();
            loop.endDynamicFrameCollection();
            RendererFrameUpdate clear = loop.drainFrameUpdates();
            require(clear.hasChanges(), "empty dynamic frame after content should produce clear update");
            require(clear.dynamicScene().hasSceneUpdate(), "clear update should carry positive revision");
            require(!clear.dynamicScene().hasRenderContent(), "clear update must remove old dynamic facts");
            require(clear.dynamicScene().revision() > content.dynamicScene().revision(),
                    "clear update should advance revision after content");

            loop.beginDynamicFrameCollection();
            loop.endDynamicFrameCollection();
            RendererFrameUpdate empty = loop.drainFrameUpdates();
            require(!empty.hasChanges(), "consecutive empty frame should not spam dynamic clears");
        }
    }

    private static void directDynamicSceneDiscardsOlderCollectedFacts() {
        SceneDatabase database = new SceneDatabase();
        try (RendererUpdateLoop loop = updateLoop(database, 1, 1)) {
            RendererFrameState frameState = frameState(20L, 1280, 720);
            DynamicRenderScene directScene = representativeDynamicScene(77L);
            loop.updateFrameState(frameState);
            loop.submitDynamicPrimitive(new DynamicRenderScene.DynamicPrimitive(
                    44L,
                    DynamicRenderScene.PrimitiveKind.ENTITY,
                    DynamicRenderScene.PrimitiveGeometryKind.IMPOSTOR,
                    4.0D,
                    65.0D,
                    -4.0D,
                    0.0F,
                    0.0F,
                    0.0F,
                    0.4F,
                    0xFFFFFFFF,
                    0,
                    0x00F000F0,
                    true,
                    "older-fact"
            ));
            loop.submitDynamicScene(directScene);

            RendererFrameUpdate update = loop.drainFrameUpdates();
            require(update.dynamicScene().equals(directScene),
                    "direct dynamic scene should take priority over older collected facts");
            RendererFrameUpdate empty = loop.drainFrameUpdates();
            require(!empty.hasChanges(), "older collected fact should not reappear after direct scene drain");
        }
    }

    private static void preservesDynamicContentAcrossLightmapOnlyPublication() {
        SceneDatabase database = new SceneDatabase();
        try (RendererUpdateLoop loop = updateLoop(database, 1, 1)) {
            DynamicRenderScene source = representativeModelScene(77L);
            loop.updateFrameState(frameState(120L, 1280, 720));
            loop.submitDynamicScene(source);

            RendererFrameUpdate first = loop.drainFrameUpdates();
            loop.updateLightmapPayload(VanillaLightmapLut.bake(lightmapState(1L, 0.65F)).toPayload());
            RendererFrameUpdate lightmapOnly = loop.drainFrameUpdates();

            require(lightmapOnly.hasDynamicSceneUpdate(),
                    "new lightmap state must publish a dynamic-scene uniform update");
            require(lightmapOnly.dynamicScene().primitives().equals(first.dynamicScene().primitives()),
                    "lightmap-only publication must retain authoritative dynamic primitives");
            require(!first.dynamicScene().modelInstances().isEmpty(),
                    "test setup must contain renderer-owned persistent model geometry");
            require(lightmapOnly.dynamicScene().modelInstances().equals(first.dynamicScene().modelInstances()),
                    "lightmap-only publication must retain persistent model instances");
            require(lightmapOnly.dynamicScene().revision() > first.dynamicScene().revision(),
                    "independent lightmap publication must advance the shared scene generation");
            require(lightmapOnly.dynamicScene().lightmapPayload().revision() == 1L,
                    "lightmap-only publication must expose the newest lightmap revision");
        }
    }

    private static void keepsPublicationRevisionMonotonicAcrossDirectSceneAndCollectedClear() {
        SceneDatabase database = new SceneDatabase();
        try (RendererUpdateLoop loop = updateLoop(database, 1, 1)) {
            loop.updateFrameState(frameState(121L, 1280, 720));
            loop.submitDynamicScene(representativeDynamicScene(500L));
            RendererFrameUpdate direct = loop.drainFrameUpdates();

            loop.beginDynamicFrameCollection();
            loop.endDynamicFrameCollection();
            RendererFrameUpdate clear = loop.drainFrameUpdates();

            require(clear.dynamicScene().hasSceneUpdate(),
                    "an authoritative empty collection must publish a clear snapshot");
            require(!clear.dynamicScene().hasRenderContent(),
                    "an authoritative empty collection must still clear retained content");
            require(clear.dynamicScene().revision() > direct.dynamicScene().revision(),
                    "collector revisions must not move backwards after a direct-scene publication");

            loop.updateLightmapPayload(VanillaLightmapLut.bake(lightmapState(2L, 0.8F)).toPayload());
            RendererFrameUpdate clearedLightmap = loop.drainFrameUpdates();
            require(!clearedLightmap.dynamicScene().hasRenderContent(),
                    "lightmap updates after an explicit clear must not resurrect old dynamic content");
        }
    }

    private static void rejectsConflictingPayloadForOneLightmapRevision() {
        SceneDatabase database = new SceneDatabase();
        try (RendererUpdateLoop loop = updateLoop(database, 1, 1)) {
            loop.updateFrameState(frameState(122L, 1280, 720));
            loop.updateLightmapPayload(VanillaLightmapLut.bake(lightmapState(7L, 0.6F)).toPayload());
            RendererFrameUpdate first = loop.drainFrameUpdates();
            require(first.dynamicScene().lightmapPayload().revision() == 7L,
                    "test setup must publish the first lightmap payload");

            loop.updateLightmapPayload(VanillaLightmapLut.bake(lightmapState(7L, 0.9F)).toPayload());
            RuntimeException failure = expectFailure(loop::drainFrameUpdates);
            require(failure instanceof IllegalArgumentException,
                    "conflicting payloads for one lightmap revision must fail at the publication boundary");
        }
    }

    private static void offloadsLargeChunkSnapshotBatches() {
        SceneDatabase database = new SceneDatabase();
        try (RendererUpdateLoop loop = updateLoop(database, 2, 2)) {
            database.replaceChunkSnapshot(new ChunkSnapshot(
                    new ChunkKey(2, 3),
                    0,
                    List.of(
                            filledSection(new SectionKey(2, 0, 3), 11),
                            filledSection(new SectionKey(2, 1, 3), 12),
                            filledSection(new SectionKey(2, 2, 3), 13),
                            filledSection(new SectionKey(2, 3, 3), 14),
                            filledSection(new SectionKey(2, 4, 3), 15)
                    )
            ));

            RendererFrameUpdate first = loop.drainFrameUpdates();
            require(!first.hasChanges(), "first frame should submit CPU work without doing frame-thread meshing");
            require(loop.summary().contains("submittedSectionBuilds=2"), "first frame should respect submission budget");
            require(loop.summary().contains("pendingSceneSections=3"), "three sections should remain queued after first submission");

            loop.drainFrameUpdates();
            loop.drainFrameUpdates();
            require(loop.summary().contains("submittedSectionBuilds=5"), "all five sections should be submitted after three frames");
            require(loop.summary().contains("pendingSceneSections=0"), "scene submission queue should be empty");

            drainUntil(loop, update -> update.hasChanges()
                    && update.meshResult().builtInBatch() > 0
                    && loop.summary().contains("meshCachedSections=5"), "all off-thread section builds should reach the mesh cache");
        }
    }

    private static void prioritizesPublishedForegroundBeforeCameraDistance() {
        RendererPendingSceneWork work = new RendererPendingSceneWork();
        SectionKey cameraAdjacentStreaming = new SectionKey(0, 4, 0);
        SectionKey publishedButUncompiledForeground = new SectionKey(4, 4, 0);
        work.ingest(batch(
                filledSection(cameraAdjacentStreaming, 69),
                filledSection(publishedButUncompiledForeground, 70)
        ));

        SceneUpdateBatch drained = work.drainFrame(
                1,
                frameStateAt(30L, 1.0D, 65.0D, 1.0D),
                Set.of(publishedButUncompiledForeground)
        );
        require(onlySnapshotKey(drained).equals(publishedButUncompiledForeground),
                "the Minecraft-published foreground must preempt a nearer streaming snapshot before first RT front");
    }

    private static void prioritizesCameraAdjacentSectionsDuringSnapshotDrain() {
        RendererPendingSceneWork work = new RendererPendingSceneWork();
        SectionKey far = new SectionKey(32, 4, 32);
        SectionKey middle = new SectionKey(8, 4, 8);
        SectionKey near = new SectionKey(0, 4, 0);

        work.ingest(batch(
                filledSection(far, 71),
                filledSection(middle, 72),
                filledSection(near, 73)
        ));

        RendererFrameState frameState = frameStateAt(31L, 1.0D, 65.0D, 1.0D);
        SceneUpdateBatch first = work.drainFrame(1, frameState);
        require(onlySnapshotKey(first).equals(near),
                "camera-adjacent section should be submitted before older far snapshots");

        SceneUpdateBatch second = work.drainFrame(1, frameState);
        require(onlySnapshotKey(second).equals(middle),
                "remaining camera-priority work should continue by distance order");
        require(work.pendingSectionSnapshots() == 1, "one far section should remain pending after two priority drains");
    }

    private static void sceneBackedPendingWorkResolvesOnlyLatestResidentGeneration() {
        SceneDatabase database = new SceneDatabase();
        RendererPendingSceneWork work = RendererPendingSceneWork.sceneBacked(database);
        SectionKey key = new SectionKey(4, 3, 2);
        SectionVoxelSnapshot first = filledSection(key, 121);
        database.replaceBlockMutationSectionSnapshot(first);
        work.ingest(database.drainPendingUpdates());

        SectionVoxelSnapshot latest = filledSection(key, 122);
        database.replaceBlockMutationSectionSnapshot(latest);
        SceneUpdateBatch drained = work.drainFrame(1, frameStateAt(45L, 64.0D, 64.0D, 32.0D));
        require(drained.sectionSnapshots().get(key).voxelTypeIdAtLinearIndex(0) == 122,
                "scene-backed pending work must resolve the latest resident generation instead of retaining stale voxels");

        work.ingest(database.drainPendingUpdates());
        database.unloadChunk(key.x(), key.z());
        work.ingest(database.drainPendingUpdates());
        SceneUpdateBatch removed = work.drainFrame(1, frameStateAt(46L, 64.0D, 64.0D, 32.0D));
        require(!removed.sectionSnapshots().containsKey(key),
                "scene-backed pending work must not replay a section after unload");
        require(removed.removedSections().contains(key),
                "scene-backed pending work must preserve the authoritative unload removal");
    }

    private static void periodicallyDrainsOldestSectionToAvoidCameraPriorityStarvation() {
        RendererPendingSceneWork work = new RendererPendingSceneWork();
        SectionKey farOld = new SectionKey(128, 4, 128);
        RendererFrameState frameState = frameStateAt(32L, 1.0D, 65.0D, 1.0D);

        work.ingest(batch(filledSection(farOld, 80)));
        for (int index = 0; index < 7; index++) {
            SectionKey near = new SectionKey(index, 4, 0);
            work.ingest(batch(filledSection(near, 81 + index)));
            SceneUpdateBatch drained = work.drainFrame(1, frameState);
            require(!drained.sectionSnapshots().containsKey(farOld),
                    "old far section should wait while fairness interval has not elapsed");
        }

        work.ingest(batch(filledSection(new SectionKey(7, 4, 0), 88)));
        SceneUpdateBatch fairDrain = work.drainFrame(1, frameState);
        require(onlySnapshotKey(fairDrain).equals(farOld),
                "oldest pending section should be drained at the fairness interval");
    }

    private static void keepsBackpressuredRequeuesEligibleForFairDrain() {
        RendererPendingSceneWork work = new RendererPendingSceneWork();
        SectionKey farOld = new SectionKey(128, 4, 128);
        RendererFrameState frameState = frameStateAt(33L, 1.0D, 65.0D, 1.0D);

        work.ingest(batch(filledSection(farOld, 90)));
        work.requeueFront(List.of(filledSection(farOld, 91)), SceneUpdateBatch.sourceFlagsForRenderDirty());
        for (int index = 0; index < 7; index++) {
            work.ingest(batch(filledSection(new SectionKey(index, 4, 0), 92 + index)));
            SceneUpdateBatch drained = work.drainFrame(1, frameState);
            require(!drained.sectionSnapshots().containsKey(farOld),
                    "requeued far section should still wait until fairness interval");
        }

        work.ingest(batch(filledSection(new SectionKey(7, 4, 0), 99)));
        SceneUpdateBatch fairDrain = work.drainFrame(1, frameState);
        require(onlySnapshotKey(fairDrain).equals(farOld),
                "backpressured requeue should retain oldest fairness eligibility");
        require(fairDrain.sectionSnapshots().get(farOld).voxelTypeIdAtLinearIndex(0) == 91,
                "backpressured requeue should keep the latest snapshot payload");
    }

    private static void preservesStreamingNeighborAgeAcrossBackpressureRequeue() {
        AtomicLong clock = new AtomicLong(1_500_000_000L);
        RendererPendingSceneWork work = new RendererPendingSceneWork(clock::get);
        SectionVoxelSnapshot neighbor = filledSection(new SectionKey(14, 4, 14), 109);
        int sourceFlags = SceneUpdateBatch.sourceFlagsForNeighborDependency(
                SceneUpdateBatch.sourceFlagsForChunkStreaming()
        );
        work.ingest(batchWithSectionSources(Map.of(neighbor, sourceFlags)));

        clock.addAndGet(RendererPendingSceneWork.streamingNeighborQuietNanosForTesting());
        SceneUpdateBatch firstAttempt = work.drainFrame(
                1,
                frameStateAt(40L, 224.0D, 72.0D, 224.0D),
                Set.of(),
                true,
                false,
                false,
                Set.of(),
                Set.of()
        );
        require(firstAttempt.sectionSnapshots().containsKey(neighbor.key()),
                "a quiet streaming neighbor should reach the downstream CPU lane");

        work.requeueFront(List.copyOf(firstAttempt.sectionSnapshots().values()), firstAttempt);
        clock.addAndGet(RendererPendingSceneWork.streamingNeighborMaxDeferNanosForTesting()
                - RendererPendingSceneWork.streamingNeighborQuietNanosForTesting());
        SceneUpdateBatch boundedRetry = work.drainFrame(
                1,
                frameStateAt(41L, 224.0D, 72.0D, 224.0D),
                Set.of(),
                true,
                false,
                false,
                Set.of(new ChunkKey(14, 14)),
                Set.of()
        );
        require(boundedRetry.sectionSnapshots().containsKey(neighbor.key()),
                "downstream backpressure must not reset the neighbor age and permit infinite deferral");
    }

    private static void preservesNewerIngressAcrossOlderBackpressureRequeue() {
        RendererPendingSceneWork work = new RendererPendingSceneWork();
        SectionKey key = new SectionKey(15, 4, 15);
        SectionVoxelSnapshot first = filledSection(key, 201);
        SectionVoxelSnapshot successor = filledSection(key, 202);
        work.ingest(batchWithSectionSources(Map.of(
                first,
                SceneUpdateBatch.sourceFlagsForDirectContent(SceneUpdateBatch.sourceFlagsForChunkStreaming())
        )));
        SceneUpdateBatch drained = work.drainFrame(
                1,
                frameStateAt(42L, 240.0D, 72.0D, 240.0D),
                Set.of(),
                true,
                false,
                true,
                Set.of(),
                Set.of()
        );

        /* A new block/packet generation may arrive while the CPU lane rejects the older ticket. */
        work.ingest(batchWithSectionSources(Map.of(
                successor,
                SceneUpdateBatch.sourceFlagsForDirectContent(SceneUpdateBatch.sourceFlagsForBlockMutation())
        )));
        work.requeueFront(List.copyOf(drained.sectionSnapshots().values()), drained);
        SceneUpdateBatch retry = work.drainFrame(
                1,
                frameStateAt(43L, 240.0D, 72.0D, 240.0D),
                Set.of(),
                true,
                false,
                true,
                Set.of(),
                Set.of()
        );

        require(retry.sectionSnapshots().get(key).voxelTypeIdAtLinearIndex(0) == 202,
                "an older backpressure retry must never overwrite a newer resident generation");
        require(retry.hasBatchBlockMutationSource() && retry.hasBatchChunkStreamingSource(),
                "a coalesced retry must retain provenance from both generations");
    }

    private static void preservesBatchSourceAcrossPendingWorkSplitsAndRequeues() {
        RendererPendingSceneWork work = new RendererPendingSceneWork();
        SectionVoxelSnapshot first = filledSection(new SectionKey(1, 4, 0), 110);
        SectionVoxelSnapshot second = filledSection(new SectionKey(2, 4, 0), 111);

        work.ingest(batchWithSource(SceneUpdateBatch.sourceFlagsForChunkStreaming(), first, second));
        SceneUpdateBatch firstDrain = work.drainFrame(1, frameStateAt(41L, 0.0D, 72.0D, 0.0D));
        require(firstDrain.hasBatchChunkStreamingSource(), "first split chunk batch should keep chunk-streaming source");
        require(!firstDrain.hasBatchBlockMutationSource(), "chunk split must not become a fake block mutation");

        SceneUpdateBatch secondDrain = work.drainFrame(1, frameStateAt(42L, 0.0D, 72.0D, 0.0D));
        require(secondDrain.hasBatchChunkStreamingSource(), "second split chunk batch should keep chunk-streaming source");
        require(!secondDrain.hasBatchBlockMutationSource(), "second chunk split must not become a fake block mutation");

        work.requeueFront(List.copyOf(secondDrain.sectionSnapshots().values()), secondDrain.batchSourceFlags());
        SceneUpdateBatch requeued = work.drainFrame(1, frameStateAt(43L, 0.0D, 72.0D, 0.0D));
        require(requeued.hasBatchChunkStreamingSource(), "requeued chunk work should keep chunk-streaming source");
        require(!requeued.hasBatchBlockMutationSource(), "requeued chunk work must not become a fake block mutation");

        work.ingest(batchWithSource(
                SceneUpdateBatch.sourceFlagsForBlockMutation(),
                filledSection(new SectionKey(3, 4, 0), 112)
        ));
        SceneUpdateBatch blockDrain = work.drainFrame(1, frameStateAt(44L, 0.0D, 72.0D, 0.0D));
        require(blockDrain.hasBatchBlockMutationSource(), "block mutation batch should keep interaction source");
        require(!blockDrain.hasBatchChunkStreamingSource(), "pure block mutation should not be classified as streaming");
    }

    private static void coalescesBootstrapNeighborLaneUntilDirectWorkSettles() {
        AtomicLong clock = new AtomicLong(1_000_000_000L);
        RendererPendingSceneWork work = new RendererPendingSceneWork(clock::get);
        SectionVoxelSnapshot direct = filledSection(new SectionKey(2, 4, 2), 120);
        SectionVoxelSnapshot neighbor = filledSection(new SectionKey(3, 4, 2), 121);
        work.ingest(batchWithSectionSources(Map.of(
                direct, SceneUpdateBatch.sourceFlagsForDirectContent(
                        SceneUpdateBatch.sourceFlagsForChunkStreaming()
                ),
                neighbor, SceneUpdateBatch.sourceFlagsForNeighborDependency(
                        SceneUpdateBatch.sourceFlagsForChunkStreaming()
                )
        )));

        RendererFrameState frame = frameStateAt(47L, 32.0D, 72.0D, 32.0D);
        SceneUpdateBatch directDrain = work.drainFrame(8, frame, Set.of(), true, true);
        require(directDrain.sectionSnapshots().keySet().equals(Set.of(direct.key())),
                "bootstrap direct lane must not submit neighbor-only transitional geometry");
        SceneUpdateBatch blockedNeighbor = work.drainFrame(8, frame, Set.of(), true, true);
        require(blockedNeighbor.sectionSnapshots().isEmpty(),
                "direct CPU backlog must retain the coalesced neighbor slot");
        require(work.pendingSectionSnapshots() == 1,
                "blocked neighbor work must remain in one persistent slot");

        SectionVoxelSnapshot latestNeighbor = filledSection(neighbor.key(), 122);
        work.ingest(batchWithSectionSources(Map.of(
                latestNeighbor, SceneUpdateBatch.sourceFlagsForNeighborDependency(
                        SceneUpdateBatch.sourceFlagsForChunkStreaming()
                )
        )));
        clock.addAndGet(RendererPendingSceneWork.streamingNeighborQuietNanosForTesting());
        SceneUpdateBatch settledNeighbor = work.drainFrame(8, frame, Set.of(), true, false);
        require(settledNeighbor.sectionSnapshots().get(neighbor.key()).voxelTypeIdAtLinearIndex(0) == 122,
                "settled neighbor lane must publish only the latest coalesced source");
        require(work.pendingSectionSnapshots() == 0,
                "settled neighbor lane must make forward progress after direct work clears");
    }

    private static void coalescesSuccessorNeighborLaneWithoutStarvingBackgroundDirectWork() {
        AtomicLong clock = new AtomicLong(2_000_000_000L);
        RendererPendingSceneWork work = new RendererPendingSceneWork(clock::get);
        SectionVoxelSnapshot foregroundDirect = filledSection(new SectionKey(4, 4, 4), 123);
        SectionVoxelSnapshot foregroundNeighbor = filledSection(new SectionKey(5, 4, 4), 124);
        SectionVoxelSnapshot backgroundDirect = filledSection(new SectionKey(20, 4, 20), 125);
        work.ingest(batchWithSectionSources(Map.of(
                foregroundDirect, SceneUpdateBatch.sourceFlagsForDirectContent(
                        SceneUpdateBatch.sourceFlagsForChunkStreaming()
                ),
                foregroundNeighbor, SceneUpdateBatch.sourceFlagsForNeighborDependency(
                        SceneUpdateBatch.sourceFlagsForChunkStreaming()
                ),
                backgroundDirect, SceneUpdateBatch.sourceFlagsForDirectContent(
                        SceneUpdateBatch.sourceFlagsForChunkStreaming()
                )
        )));

        Set<SectionKey> successor = Set.of(foregroundDirect.key(), foregroundNeighbor.key());
        RendererFrameState frame = frameStateAt(48L, 64.0D, 72.0D, 64.0D);
        SceneUpdateBatch direct = work.drainFrame(8, frame, successor, true, false, false);
        require(direct.sectionSnapshots().keySet().equals(Set.of(foregroundDirect.key())),
                "successor scheduling must build direct foreground content before transitional neighbors");

        SceneUpdateBatch held = work.drainFrame(8, frame, successor, true, true, false);
        require(held.sectionSnapshots().isEmpty(),
                "an in-flight direct successor build must retain neighbor-only work for coalescing");
        require(work.pendingSectionSnapshots() == 2,
                "foreground neighbor and unrelated background direct work must remain queued");

        clock.addAndGet(RendererPendingSceneWork.streamingNeighborQuietNanosForTesting());
        SceneUpdateBatch settled = work.drainFrame(8, frame, successor, true, false, false);
        require(settled.sectionSnapshots().containsKey(foregroundNeighbor.key()),
                "successor neighbor work must progress once its direct foreground build settles");
        require(settled.sectionSnapshots().containsKey(backgroundDirect.key()),
                "background direct work must resume in the same settled drain instead of starving");
    }

    private static void coalescesStreamingNeighborAcrossAdjacentBridgeWave() {
        AtomicLong clock = new AtomicLong(3_000_000_000L);
        RendererPendingSceneWork work = new RendererPendingSceneWork(clock::get);
        SectionVoxelSnapshot neighbor = filledSection(new SectionKey(10, 4, 10), 131);
        SectionVoxelSnapshot adjacentDirect = filledSection(new SectionKey(11, 4, 10), 132);
        work.ingest(batchWithSectionSources(Map.of(
                neighbor, SceneUpdateBatch.sourceFlagsForNeighborDependency(
                        SceneUpdateBatch.sourceFlagsForChunkStreaming()
                ),
                adjacentDirect, SceneUpdateBatch.sourceFlagsForDirectContent(
                        SceneUpdateBatch.sourceFlagsForChunkStreaming()
                )
        )));

        RendererFrameState frame = frameStateAt(49L, 160.0D, 72.0D, 160.0D);
        SceneUpdateBatch direct = work.drainFrame(
                8,
                frame,
                Set.of(neighbor.key()),
                true,
                false,
                false,
                Set.of(new ChunkKey(9, 10)),
                Set.of()
        );
        require(direct.sectionSnapshots().keySet().equals(Set.of(adjacentDirect.key())),
                "adjacent direct streaming must progress while its neighbor rebuild remains replaceable");

        SectionVoxelSnapshot latestNeighbor = filledSection(neighbor.key(), 133);
        work.ingest(batchWithSectionSources(Map.of(
                latestNeighbor, SceneUpdateBatch.sourceFlagsForNeighborDependency(
                        SceneUpdateBatch.sourceFlagsForChunkStreaming()
                )
        )));
        SceneUpdateBatch held = work.drainFrame(
                8,
                frame,
                Set.of(neighbor.key()),
                true,
                false,
                false,
                Set.of(new ChunkKey(9, 10)),
                Set.of(adjacentDirect.key())
        );
        require(held.sectionSnapshots().isEmpty() && work.pendingSectionSnapshots() == 1,
                "a streaming neighbor must retain one latest-version slot until bridge and direct work settle");

        SceneUpdateBatch quietWindow = work.drainFrame(
                8,
                frame,
                Set.of(neighbor.key()),
                true,
                false,
                false,
                Set.of(),
                Set.of()
        );
        require(quietWindow.sectionSnapshots().isEmpty(),
                "a just-settled streaming wave must not publish a transitional neighbor generation");
        clock.addAndGet(RendererPendingSceneWork.streamingNeighborQuietNanosForTesting());
        SceneUpdateBatch settled = work.drainFrame(
                8,
                frame,
                Set.of(neighbor.key()),
                true,
                false,
                false,
                Set.of(),
                Set.of()
        );
        require(settled.sectionSnapshots().get(neighbor.key()).voxelTypeIdAtLinearIndex(0) == 133,
                "the settled neighbor build must consume only the latest neighborhood source");

        SectionVoxelSnapshot mutationNeighbor = filledSection(new SectionKey(20, 4, 20), 134);
        work.ingest(batchWithSectionSources(Map.of(
                mutationNeighbor, SceneUpdateBatch.sourceFlagsForNeighborDependency(
                        SceneUpdateBatch.sourceFlagsForBlockMutation()
                )
        )));
        SceneUpdateBatch immediateMutation = work.drainFrame(
                8,
                frame,
                Set.of(mutationNeighbor.key()),
                true,
                false,
                false,
                Set.of(new ChunkKey(20, 20)),
                Set.of()
        );
        require(immediateMutation.sectionSnapshots().containsKey(mutationNeighbor.key()),
                "block-mutation neighbor work must bypass streaming-wave coalescing");

        RendererPendingSceneWork continuous = new RendererPendingSceneWork(clock::get);
        SectionVoxelSnapshot continuouslyUpdated = filledSection(new SectionKey(30, 4, 30), 135);
        continuous.ingest(batchWithSectionSources(Map.of(
                continuouslyUpdated, SceneUpdateBatch.sourceFlagsForNeighborDependency(
                        SceneUpdateBatch.sourceFlagsForChunkStreaming()
                )
        )));
        clock.addAndGet(RendererPendingSceneWork.streamingNeighborMaxDeferNanosForTesting());
        SceneUpdateBatch forcedProgress = continuous.drainFrame(1, frame, Set.of(), true, false);
        require(forcedProgress.sectionSnapshots().containsKey(continuouslyUpdated.key()),
                "continuous streaming must force one neighbor generation through at the bounded age limit");
    }

    private static void backfillAccountsForPendingAndSubmittedTerrainWork() {
        SectionKey nativeOwned = new SectionKey(30, 4, 30);
        SectionKey pending = new SectionKey(31, 4, 30);
        SectionKey submitted = new SectionKey(32, 4, 30);
        SectionKey missing = new SectionKey(33, 4, 30);
        Set<SectionKey> accounted = RendererCore.accountedTerrainSections(
                Set.of(nativeOwned), Set.of(pending), Set.of(submitted)
        );
        require(RendererCore.missingNativeTerrainSections(
                        Set.of(nativeOwned, pending, submitted, missing), accounted
                ).equals(Set.of(missing)),
                "backfill must not requeue work already owned by native, pending in CPU, or submitted to native");

        SectionKey retiredWindowMember = new SectionKey(29, 4, 30);
        require(RendererCore.missingNativeTerrainSections(
                        Set.of(nativeOwned, missing),
                        Set.of(nativeOwned, retiredWindowMember)
                ).equals(Set.of(missing)),
                "equal-cardinality camera windows must reconcile membership instead of treating counts as coverage");
    }

    private static void streamsGeometryBeforePendingChunkNeighborsSettle() {
        SceneDatabase database = new SceneDatabase();
        try (RendererUpdateLoop loop = updateLoop(database, 1, 1)) {
            SectionVoxelSnapshot section = filledSection(new SectionKey(8, 4, 9), 12);
            database.replaceStreamingChunkSnapshot(
                    new ChunkSnapshot(new ChunkKey(8, 9), 4, List.of(section))
            );
            loop.updatePendingBridgeChunkKeys(Set.of(new ChunkKey(9, 9)));
            loop.drainFrameUpdates();
            require(loop.backlogSnapshot().pendingSceneSections() == 0,
                    "an adjacent pending chunk must not retain extracted raw snapshots in the renderer backlog");
            require(loop.backlogSnapshot().pendingCpuBuilds() > 0
                            || loop.backlogSnapshot().completedCpuBuildsWaiting() > 0,
                    "streaming geometry should enter the worker pipeline before neighbor arrival");
        }
    }

    private static void keepsPumpingPendingWorkOnEmptySceneFrames() {
        SceneDatabase database = new SceneDatabase();
        try (RendererUpdateLoop loop = updateLoop(database, 1, 1)) {
            database.replaceChunkSnapshot(new ChunkSnapshot(
                    new ChunkKey(4, 5),
                    0,
                    List.of(
                            filledSection(new SectionKey(4, 0, 5), 21),
                            filledSection(new SectionKey(4, 1, 5), 22)
                    )
            ));

            RendererFrameUpdate first = loop.drainFrameUpdates();
            require(!first.hasChanges(), "first frame should only enqueue the first section build");
            RendererFrameUpdate built = drainUntil(loop, update -> update.hasChanges()
                    && update.meshResult().builtInBatch() == 1, "empty scene frames should poll completed background builds");
            require(built.meshResult().builtInBatch() == 1, "completed background work should be emitted as renderer changes");
            drainUntil(loop, update -> update.hasChanges()
                    && loop.summary().contains("meshCachedSections=2"), "second queued section should also drain");
        }
    }

    private static void pausesSubmissionsWhenCpuPipelineIsBackpressured() {
        SceneDatabase database = new SceneDatabase();
        SceneCacheBudget budget = new SceneCacheBudget(
                1L,
                1L,
                1L,
                1,
                1,
                8,
                1L
        );
        try (RendererUpdateLoop loop = new RendererUpdateLoop(
                database,
                new SectionMaterialCache(budget),
                SectionGeometryCache.transientProductionStaging(),
                new SectionMeshCache(new top.ceroxe.mcvulkanrt.renderer.scene.SectionMeshBuilder(), budget),
                4,
                1,
                1,
                budget,
                false
        )) {
            database.replaceChunkSnapshot(new ChunkSnapshot(
                    new ChunkKey(5, 6),
                    0,
                    List.of(
                            filledSection(new SectionKey(5, 0, 6), 41),
                            filledSection(new SectionKey(5, 1, 6), 42),
                            filledSection(new SectionKey(5, 2, 6), 43)
                    )
            ));

            RendererFrameUpdate first = loop.drainFrameUpdates();
            require(!first.hasChanges(), "backpressure test first frame should only submit work");
            require(loop.summary().contains("submittedSectionBuilds=1"),
                    "CPU in-flight budget should allow only one submitted build");
            require(loop.summary().contains("pendingSceneSections=2"),
                    "backpressured submissions must be requeued instead of dropped");

            drainUntil(loop, update -> loop.summary().contains("submittedSectionBuilds=3")
                    && update.hasChanges(), "requeued sections should eventually submit and complete");
        }
    }

    private static void countsQueuedCpuWorkAsBackpressure() {
        SceneDatabase database = new SceneDatabase();
        SceneCacheBudget budget = new SceneCacheBudget(
                64L * 1024L,
                64L * 1024L,
                64L * 1024L,
                2,
                8,
                8,
                64L * 1024L
        );
        try (RendererUpdateLoop loop = new RendererUpdateLoop(
                database,
                new SectionMaterialCache(budget),
                SectionGeometryCache.transientProductionStaging(),
                new SectionMeshCache(new top.ceroxe.mcvulkanrt.renderer.scene.SectionMeshBuilder(), budget),
                8,
                8,
                1,
                budget,
                false
        )) {
            database.replaceChunkSnapshot(new ChunkSnapshot(
                    new ChunkKey(6, 7),
                    0,
                    List.of(
                            filledSection(new SectionKey(6, 0, 7), 51),
                            filledSection(new SectionKey(6, 1, 7), 52),
                            filledSection(new SectionKey(6, 2, 7), 53),
                            filledSection(new SectionKey(6, 3, 7), 54)
                    )
            ));

            RendererFrameUpdate first = loop.drainFrameUpdates();
            require(!first.hasChanges(), "queued-backpressure first frame should only submit CPU work");
            require(loop.summary().contains("submittedSectionBuilds=2"),
                    "queued CPU work should count against max in-flight submissions");
            require(loop.summary().contains("pendingSceneSections=2"),
                    "queued CPU work must leave excess scene sections pending");
            require(loop.summary().contains("inFlightTasks="),
                    "pipeline summary should expose queue-aware in-flight work");
        }
    }

    private static void drainsCompletedBuildsWithinFrameBudget() {
        SceneDatabase database = new SceneDatabase();
        SceneCacheBudget budget = new SceneCacheBudget(
                64L * 1024L,
                64L * 1024L,
                64L * 1024L,
                64,
                4,
                8,
                64L * 1024L
        );
        try (RendererUpdateLoop loop = new RendererUpdateLoop(
                database,
                new SectionMaterialCache(budget),
                SectionGeometryCache.transientProductionStaging(),
                new SectionMeshCache(new top.ceroxe.mcvulkanrt.renderer.scene.SectionMeshBuilder(), budget),
                16,
                2,
                4,
                budget,
                false
        )) {
            database.replaceChunkSnapshot(new ChunkSnapshot(
                    new ChunkKey(8, 9),
                    0,
                    List.of(
                            filledSection(new SectionKey(8, 0, 9), 61),
                            filledSection(new SectionKey(8, 1, 9), 62),
                            filledSection(new SectionKey(8, 2, 9), 63),
                            filledSection(new SectionKey(8, 3, 9), 64),
                            filledSection(new SectionKey(8, 4, 9), 65),
                            filledSection(new SectionKey(8, 5, 9), 66),
                            filledSection(new SectionKey(8, 6, 9), 67),
                            filledSection(new SectionKey(8, 7, 9), 68)
                    )
            ));

            RendererFrameUpdate first = loop.drainFrameUpdates();
            require(!first.hasChanges(), "first burst frame should only submit CPU work");
            require(loop.summary().contains("submittedSectionBuilds=8"),
                    "large initial capacity should submit all available sections");

            waitUntilSummary(
                    loop,
                    summary -> summaryValue(summary, "completedWaiting") == 8,
                    "all background completions should be ready before testing deterministic burst drainage"
            );
            RendererFrameUpdate built = loop.drainFrameUpdates();
            require(built.hasChanges(), "backlogged completions should produce a changed frame");
            require(built.meshResult().builtInBatch() == 2,
                    "completed backlog should drain only the configured per-frame budget");
            require(summaryValue(loop.summary(), "completedWaiting") == 6,
                    "completed backlog should remain queued for later frames instead of stalling one interaction frame");
        }
    }

    private static void drainsCompletedBuildsWithinMeshByteBudget() {
        String property = "mcvulkanrt.renderer.maxCompletedSectionBuildMeshBytesPerFrame";
        String previousProperty = System.getProperty(property);
        System.setProperty(property, "1");
        try {
            SceneDatabase database = new SceneDatabase();
            SceneCacheBudget budget = new SceneCacheBudget(
                    64L * 1024L,
                    64L * 1024L,
                    64L * 1024L,
                    64,
                    16,
                    8,
                    64L * 1024L
            );
            try (RendererUpdateLoop loop = new RendererUpdateLoop(
                    database,
                    new SectionMaterialCache(budget),
                    SectionGeometryCache.transientProductionStaging(),
                    new SectionMeshCache(new top.ceroxe.mcvulkanrt.renderer.scene.SectionMeshBuilder(), budget),
                    16,
                    8,
                    4,
                    budget,
                    false
            )) {
                database.replaceChunkSnapshot(new ChunkSnapshot(
                        new ChunkKey(18, 19),
                        0,
                        List.of(
                                filledSection(new SectionKey(18, 0, 19), 71),
                                filledSection(new SectionKey(18, 1, 19), 72),
                                filledSection(new SectionKey(18, 2, 19), 73),
                                filledSection(new SectionKey(18, 3, 19), 74)
                        )
                ));

                RendererFrameUpdate first = loop.drainFrameUpdates();
                require(!first.hasChanges(), "first byte-budget frame should only submit CPU work");

                waitUntilSummary(
                        loop,
                        summary -> summaryValue(summary, "completedWaiting") == 4,
                        "all byte-budget test completions should be ready"
                );
                RendererFrameUpdate built = loop.drainFrameUpdates();
                require(built.hasChanges(), "byte-budgeted completions should produce a changed frame");
                require(built.meshResult().builtInBatch() == 1,
                        "mesh byte budget must prevent one frame from applying a whole completed burst");
                require(summaryValue(loop.summary(), "completedWaiting") == 3,
                        "byte-budgeted drain must leave the rest queued for later frames");
            }
        } finally {
            if (previousProperty == null) {
                System.clearProperty(property);
            } else {
                System.setProperty(property, previousProperty);
            }
        }
    }

    private static void adaptsCompletedBuildCommitBudgetToRenderThreadCost() {
        int reduced = RendererUpdateLoop.nextCompletedBuildCommitBudget(32, 32, 32, 18_000_000L);
        require(reduced == 16,
                "slow completed-build cache commits must halve the next render-frame work set");
        reduced = RendererUpdateLoop.nextCompletedBuildCommitBudget(reduced, 32, 16, 9_000_000L);
        require(reduced == 8,
                "repeated slow cache commits must keep converging toward an interactive budget");
        require(RendererUpdateLoop.nextCompletedBuildCommitBudget(1, 32, 1, 9_000_000L) == 1,
                "completed-build commit budget must retain one-item forward progress");
        require(RendererUpdateLoop.nextCompletedBuildCommitBudget(8, 32, 8, 200_000L) == 9,
                "cheap cache commits must recover throughput gradually rather than in one burst");
        require(RendererUpdateLoop.nextCompletedBuildCommitBudget(8, 32, 0, 20_000_000L) == 8,
                "frames without completed cache work must not distort the learned budget");
    }

    private static void replacesStalePendingSectionWork() {
        SceneDatabase database = new SceneDatabase();
        SectionMaterialCache materialCache = new SectionMaterialCache();
        SectionGeometryCache geometryCache = SectionGeometryCache.transientProductionStaging();
        SectionMeshCache meshCache = new SectionMeshCache();
        try (RendererUpdateLoop loop = new RendererUpdateLoop(
                database,
                materialCache,
                geometryCache,
                meshCache,
                1,
                1,
                1,
                false
        )) {
            SectionKey first = new SectionKey(7, 0, 8);
            SectionKey second = new SectionKey(7, 1, 8);
            database.replaceChunkSnapshot(new ChunkSnapshot(
                    new ChunkKey(7, 8),
                    0,
                    List.of(filledSection(first, 31), filledSection(second, 32))
            ));

            RendererFrameUpdate firstDrain = loop.drainFrameUpdates();
            require(!firstDrain.hasChanges(), "first drain should submit the first section off-thread");

            database.replaceChunkSnapshot(new ChunkSnapshot(
                    new ChunkKey(7, 8),
                    0,
                    List.of(filledSection(second, 99))
            ));
            loop.drainFrameUpdates();

            SectionVoxelSnapshot cached = database.snapshotPendingUpdates().sectionSnapshots().get(second);
            require(cached == null, "scene database should not keep already drained pending work");

            RendererFrameUpdate built = drainUntil(loop, update -> update.hasChanges()
                    && update.materialResult().updatedSections().contains(second), "newest replacement should be built");
            require(built.batch().sectionSnapshots().get(second).voxelTypeIdAtLinearIndex(0) == 99,
                    "queued renderer work should use the newest section snapshot");
            require(meshCache.snapshot(first) == null, "removed stale section must not be resurrected by an old build");
        }
    }

    private static void fastPathsEmptyAirSections() {
        SceneDatabase database = new SceneDatabase();
        SectionMeshCache meshCache = new SectionMeshCache();
        try (RendererUpdateLoop loop = new RendererUpdateLoop(
                database,
                new SectionMaterialCache(),
                SectionGeometryCache.transientProductionStaging(),
                meshCache,
                1,
                1,
                1,
                false
        )) {
            SectionKey air = new SectionKey(9, 0, 10);
            database.replaceChunkSnapshot(new ChunkSnapshot(
                    new ChunkKey(9, 10),
                    0,
                    List.of(airSection(air))
            ));

            RendererFrameUpdate first = loop.drainFrameUpdates();
            require(!first.hasChanges(), "first air-section frame should only enqueue CPU work");
            RendererFrameUpdate built = drainUntil(loop, update -> update.hasChanges()
                    && update.meshResult().builtMeshes().containsKey(air), "air section should complete through fast path");

            require(built.meshResult().builtMeshes().get(air).triangleCount() == 0,
                    "air section fast path should produce an empty mesh");
            require(meshCache.snapshot(air).triangleCount() == 0,
                    "empty air mesh should still update renderer cache coherently");
            require(loop.summary().contains("fastEmptySections=1"),
                    "section build pipeline should report the air-section fast path");
        }
    }

    private static void emitsCommitPlanForSectionRemoval() {
        SceneDatabase database = new SceneDatabase();
        try (RendererUpdateLoop loop = updateLoop(database, 1, 1)) {
            ChunkKey chunkKey = new ChunkKey(10, 11);
            SectionKey sectionKey = new SectionKey(10, 0, 11);
            database.replaceChunkSnapshot(new ChunkSnapshot(
                    chunkKey,
                    0,
                    List.of(filledSection(sectionKey, 81))
            ));
            drainUntil(loop, update -> update.hasTerrainChanges()
                    && update.commitPlan().sectionMeshCount() == 1, "loaded section should first reach RT commit plan");

            database.unloadChunk(chunkKey.x(), chunkKey.z());
            RendererFrameUpdate removal = loop.drainFrameUpdates();
            require(removal.hasTerrainChanges(), "section unload should produce a terrain update");
            require(removal.commitPlan().hasTerrainWork(), "section unload should publish RT terrain work");
            require(removal.commitPlan().removedSections().contains(sectionKey),
                    "section unload should publish the removed stable section slot");
            require(removal.commitPlan().sectionMeshCount() == 0,
                    "section unload must not publish replacement mesh payload");
            require(removal.commitPlan().hasSectionAccelerationWork(),
                    "section unload must invalidate BLAS/TLAS inputs");
            require(removal.commitPlan().hasMaterialWork(),
                    "section unload must invalidate material slots");
        }
    }

    private static void emitsCommitPlanForFullResync() {
        SceneDatabase database = new SceneDatabase();
        try (RendererUpdateLoop loop = updateLoop(database, 1, 1)) {
            database.requestFullResync();

            RendererFrameUpdate update = loop.drainFrameUpdates();
            require(update.hasTerrainChanges(), "full resync should produce a terrain update");
            require(update.commitPlan().fullResyncRequested(),
                    "full resync should publish a reset in the RT commit plan");
            require(update.commitPlan().hasTerrainWork(), "full resync should be visible as RT terrain work");
            require(update.commitPlan().hasSectionAccelerationWork(),
                    "full resync must reset acceleration structures");
            require(update.commitPlan().hasMaterialWork(), "full resync must reset material slots");
            require(update.commitPlan().sectionMeshCount() == 0,
                    "empty full resync should not invent section meshes");
        }
    }

    private static RendererUpdateLoop updateLoop(
            SceneDatabase database,
            int maxSectionsPerFrame,
            int maxCompletedSectionsPerFrame
    ) {
        return new RendererUpdateLoop(
                database,
                new SectionMaterialCache(),
                SectionGeometryCache.transientProductionStaging(),
                new SectionMeshCache(),
                maxSectionsPerFrame,
                maxCompletedSectionsPerFrame,
                1,
                false
        );
    }

    private static RendererFrameUpdate drainUntil(
            RendererUpdateLoop loop,
            java.util.function.Predicate<RendererFrameUpdate> predicate,
            String message
    ) {
        long deadline = System.nanoTime() + WAIT_TIMEOUT_NANOS;
        RendererFrameUpdate last = null;
        while (System.nanoTime() < deadline) {
            last = loop.drainFrameUpdates();
            if (predicate.test(last)) {
                return last;
            }
            sleepBriefly();
        }
        throw new AssertionError(message + "; lastUpdate=" + describe(last) + "; summary=" + loop.summary());
    }

    private static void waitUntilSummary(
            RendererUpdateLoop loop,
            java.util.function.Predicate<String> predicate,
            String message
    ) {
        long deadline = System.nanoTime() + WAIT_TIMEOUT_NANOS;
        String last = loop.summary();
        while (System.nanoTime() < deadline) {
            last = loop.summary();
            if (predicate.test(last)) {
                return;
            }
            sleepBriefly();
        }
        throw new AssertionError(message + "; summary=" + last);
    }

    private static int summaryValue(String summary, String key) {
        String prefix = key + "=";
        int start = summary.indexOf(prefix);
        if (start < 0) {
            throw new AssertionError("summary key not found: " + key + "; summary=" + summary);
        }
        start += prefix.length();
        int end = start;
        while (end < summary.length() && Character.isDigit(summary.charAt(end))) {
            end++;
        }
        if (end == start) {
            throw new AssertionError("summary key has no numeric value: " + key + "; summary=" + summary);
        }
        return Integer.parseInt(summary.substring(start, end));
    }

    private static String describe(RendererFrameUpdate update) {
        if (update == null) {
            return "none";
        }
        if (!update.hasChanges()) {
            return "empty";
        }
        if (!update.hasTerrainChanges()) {
            return update.dynamicScene().asLogFragment();
        }
        return "builtMeshes=" + update.meshResult().builtInBatch()
                + ", removedMeshes=" + update.meshResult().removedInBatch()
                + ", " + update.dynamicScene().asLogFragment();
    }

    private static void sleepBriefly() {
        try {
            Thread.sleep(2L);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new AssertionError("interrupted while waiting for renderer update worker", ex);
        }
    }

    private static RuntimeException expectFailure(Runnable action) {
        try {
            action.run();
        } catch (RuntimeException ex) {
            return ex;
        }
        throw new AssertionError("expected action to fail");
    }

    private static SectionVoxelSnapshot filledSection(SectionKey key, int voxelTypeId) {
        int[] ids = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] fluids = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        java.util.Arrays.fill(ids, voxelTypeId);
        return new SectionVoxelSnapshot(key, ids, fluids, false, false);
    }

    private static SectionVoxelSnapshot recoloredSection(SectionKey key, int voxelTypeId, int rgb) {
        int[] ids = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        int[] fluidBlockStateIds = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] fluids = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        int[] mapColors = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        int[] fluidMapColors = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] lightEmissions = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] flags = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] shadeBrightnesses = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        java.util.Arrays.fill(ids, voxelTypeId);
        java.util.Arrays.fill(mapColors, SectionVoxelSnapshot.packMapColorAndLight(rgb, 15, 0));
        java.util.Arrays.fill(flags, (byte) (SectionVoxelSnapshot.FLAG_RENDER_SHAPE_VISIBLE
                | SectionVoxelSnapshot.FLAG_OCCLUDES_NEIGHBORS
                | SectionVoxelSnapshot.FLAG_FLUID_HEIGHT_SOLID));
        java.util.Arrays.fill(shadeBrightnesses, (byte) 255);
        return new SectionVoxelSnapshot(
                key,
                ids,
                fluidBlockStateIds,
                fluids,
                mapColors,
                fluidMapColors,
                lightEmissions,
                flags,
                shadeBrightnesses,
                false,
                false
        );
    }

    private static DynamicRenderScene representativeDynamicScene(long revision) {
        return new DynamicRenderScene(
                revision,
                List.of(new DynamicRenderScene.DynamicPrimitive(
                        1L,
                        DynamicRenderScene.PrimitiveKind.ENTITY,
                        DynamicRenderScene.PrimitiveGeometryKind.MODEL,
                        3.0D,
                        65.0D,
                        -2.0D,
                        45.0F,
                        0.0F,
                        0.0F,
                        0.75F,
                        17,
                        23,
                        0x00F000F0,
                        true,
                        "entity"
                )),
                List.of(new DynamicRenderScene.BillboardParticle(
                        2L,
                        DynamicRenderScene.ParticleKind.TRANSLUCENT_BILLBOARD,
                        3.25D,
                        65.5D,
                        -2.25D,
                        0.2F,
                        0x88FFFFFF,
                        24,
                        0x00F000F0,
                        0.5F
                )),
                List.of(),
                List.of(),
                List.of()
        );
    }

    private static DynamicRenderScene representativeModelScene(long revision) {
        DynamicMeshAsset asset = new DynamicMeshAsset(
                91L,
                1L,
                new float[]{
                        0.0F, 0.0F, 0.0F,
                        1.0F, 0.0F, 0.0F,
                        1.0F, 1.0F, 0.0F,
                        0.0F, 1.0F, 0.0F
                },
                new int[]{0, 1, 2, 0, 2, 3},
                List.of(new DynamicMeshAsset.Face(2, true))
        );
        DynamicMeshInstance.FaceMaterial material = new DynamicMeshInstance.FaceMaterial(
                0,
                0,
                0,
                0,
                0,
                0xFFFF_FFFF,
                false,
                false,
                RtBlendMode.OPAQUE,
                0,
                0,
                0,
                false,
                false,
                DynamicMeshInstance.FaceMaterial.NO_OVERLAY_COORDS
        );
        DynamicRenderScene.DynamicModelInstance instance = new DynamicRenderScene.DynamicModelInstance(
                0x0400_0000_0100_0000L,
                DynamicRenderScene.PrimitiveKind.ENTITY,
                asset,
                DynamicMeshInstance.AffineTransform.identity(),
                List.of(material),
                0x00F0_00F0,
                "persistent-model"
        );
        return new DynamicRenderScene(
                revision,
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                DynamicRenderScene.EnvironmentState.unknown(),
                VanillaLightmapLut.bake(VanillaLightmapState.unknown()).toPayload(),
                List.of(instance)
        );
    }

    private static VanillaLightmapState lightmapState(long revision, float blockFactor) {
        return new VanillaLightmapState(
                revision,
                1.0F,
                blockFactor,
                0.0F,
                0.0F,
                0.0F,
                0.5F,
                1.0F,
                0.84F,
                0.55F,
                1.0F,
                1.0F,
                1.0F,
                0.04F,
                0.04F,
                0.04F,
                0.6F,
                0.6F,
                0.6F
        );
    }

    private static DynamicRenderScene.EnvironmentState environmentState(
            long gameTime,
            float partialTicks,
            float fogAlpha
    ) {
        return new DynamicRenderScene.EnvironmentState(
                true,
                0.2F,
                0.3F,
                0.4F,
                fogAlpha,
                8.0F,
                96.0F,
                112.0F,
                128.0F,
                160.0F,
                192.0F,
                true,
                0xCC8899AA,
                128.0F,
                12,
                2,
                gameTime,
                partialTicks,
                true
        );
    }

    private static DynamicRenderScene.WeatherColumn weatherColumn(float alpha) {
        return new DynamicRenderScene.WeatherColumn(
                DynamicRenderScene.WeatherKind.RAIN,
                0.0D,
                1.0D,
                62.0F,
                72.0F,
                0.0F,
                0.5F,
                0x00F000F0,
                alpha
        );
    }

    private static SceneUpdateBatch batch(SectionVoxelSnapshot... snapshots) {
        return batchWithSource(SceneUpdateBatch.sourceFlagsForRenderDirty(), snapshots);
    }

    private static SceneUpdateBatch batchWithSource(int sourceFlags, SectionVoxelSnapshot... snapshots) {
        Map<SectionKey, SectionVoxelSnapshot> snapshotMap = new LinkedHashMap<>();
        java.util.Set<SectionKey> dirtySections = new java.util.LinkedHashSet<>();
        java.util.Set<ChunkKey> dirtyChunks = new java.util.LinkedHashSet<>();
        for (SectionVoxelSnapshot snapshot : snapshots) {
            snapshotMap.put(snapshot.key(), snapshot);
            dirtySections.add(snapshot.key());
            dirtyChunks.add(snapshot.key().chunkKey());
        }
        return new SceneUpdateBatch(
                dirtySections,
                dirtyChunks,
                Set.of(),
                Set.of(),
                snapshotMap,
                false,
                dirtySections.size(),
                (sourceFlags & SceneUpdateBatch.SOURCE_BLOCK_MUTATION) == 0 ? 0L : 1L,
                (sourceFlags & SceneUpdateBatch.SOURCE_CHUNK_STREAMING) == 0 ? 0L : 1L,
                (sourceFlags & SceneUpdateBatch.SOURCE_CHUNK_STREAMING) == 0 ? 0L : 1L,
                0L,
                0L,
                0L,
                sourceFlags
        );
    }

    private static SceneUpdateBatch batchWithSectionSources(Map<SectionVoxelSnapshot, Integer> sources) {
        Map<SectionKey, SectionVoxelSnapshot> snapshotMap = new LinkedHashMap<>();
        Map<SectionKey, Integer> sourceFlags = new LinkedHashMap<>();
        Set<SectionKey> dirtySections = new java.util.LinkedHashSet<>();
        Set<ChunkKey> dirtyChunks = new java.util.LinkedHashSet<>();
        int batchFlags = 0;
        for (Map.Entry<SectionVoxelSnapshot, Integer> entry : sources.entrySet()) {
            SectionVoxelSnapshot snapshot = entry.getKey();
            snapshotMap.put(snapshot.key(), snapshot);
            sourceFlags.put(snapshot.key(), entry.getValue());
            dirtySections.add(snapshot.key());
            dirtyChunks.add(snapshot.key().chunkKey());
            batchFlags |= entry.getValue();
        }
        return new SceneUpdateBatch(
                dirtySections, dirtyChunks, Set.of(), Set.of(), snapshotMap, false,
                dirtySections.size(), 0L, 1L, 1L, 0L, 0L, 0L, batchFlags, sourceFlags
        );
    }

    private static SectionKey onlySnapshotKey(SceneUpdateBatch batch) {
        require(batch.sectionSnapshotCount() == 1, "expected exactly one selected snapshot, got " + batch.summary());
        return batch.sectionSnapshots().keySet().iterator().next();
    }

    private static SectionVoxelSnapshot airSection(SectionKey key) {
        return new SectionVoxelSnapshot(
                key,
                new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION],
                new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION],
                true,
                false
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

    private static RendererFrameState frameState(long sequence, int width, int height) {
        return frameState(sequence, width, height, RendererFrameEnvironment.unknown());
    }

    private static RendererFrameState frameState(
            long sequence,
            int width,
            int height,
            RendererFrameEnvironment frameEnvironment
    ) {
        return new RendererFrameState(
                sequence,
                true,
                width,
                height,
                10.0D,
                64.0D,
                -4.0D,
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
                CameraMedium.air(),
                frameEnvironment,
                true,
                true
        );
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

}
