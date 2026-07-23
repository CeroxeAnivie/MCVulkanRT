package top.ceroxe.mcvulkanrt.renderer;

import org.joml.Matrix4f;
import top.ceroxe.mcvulkanrt.renderer.rt.material.RtBlendMode;

import java.util.List;

public final class DynamicRenderSceneCollectorSelfTest {
    private static final int STRESS_FRAMES = intProperty("mcvulkanrt.dynamicCollector.stressFrames", 4096);
    private static final int FACTS_PER_FRAME = intProperty("mcvulkanrt.dynamicCollector.factsPerFrame", 384);

    private DynamicRenderSceneCollectorSelfTest() {
    }

    public static void main(String[] args) {
        coalescesRepeatedMinecraftFactsByStableId();
        canonicalizesFrustumTraversalOrderByStablePrimitiveId();
        canonicalizesBlockDecalsByStablePosition();
        preservesFullVanillaBlockPosIdentityForDecals();
        emitsExplicitPositiveRevisionClearScene();
        frameScopedCollectionClearsRetainedDynamicContent();
        frameScopedModelInstancesCoalesceAndRetireWhenAbsent();
        captureSlotsReuseStableValuesAndAdvanceIndependentLaneRevisions();
        rejectsCapturedModelObservationFromRetiredWorld();
        explicitRenderLanePreservesHashAndRevisionContracts();
        doesNotPublishPartialPersistentFrame();
        retiresMissingTransientLanesWhileModelSlotRemains();
        classifiesPersistentModelDirtyLanesIndependently();
        boundsPersistentModelSlotsWithoutEvictingSeenOwners();
        repeatedFrameBeginPreservesAlreadyExtractedFacts();
        clipsToGpuCapacityAndKeepsNearestFacts();
        keepsTlasModelsBeyondAnalyticCapacity();
        drainsWeatherAndEnvironmentAsFrameScopedRenderFacts();
        coalescesAndClipsBlockDecalsByStablePosition();
        publishesAnimatedEnvironmentClockAndCoalescesExactDuplicates();
        rejectsInvalidLimits();
        sustainsHighPressureMcLikeFactChurn();
        System.out.println("DynamicRenderSceneCollectorSelfTest passed: stressFrames=" + STRESS_FRAMES
                + ", factsPerFrame=" + FACTS_PER_FRAME);
    }

    private static void coalescesRepeatedMinecraftFactsByStableId() {
        DynamicRenderSceneCollector collector = new DynamicRenderSceneCollector();
        RendererFrameState frameState = frameState(1L, 0.0D, 64.0D, 0.0D);

        collector.submitPrimitive(primitive(7L, 2.0D, 64.0D, -3.0D, 0xFFFF0000, "old-entity"));
        collector.submitPrimitive(primitive(7L, 4.0D, 65.0D, -5.0D, 0xFF00FF00, "new-entity"));
        collector.submitParticle(particle(9L, 0.5D, 64.2D, -1.0D, 0xAAFFFFFF));
        collector.submitBeam(beam(11L, -1.0D, 64.0D, -4.0D, 1.0D, 70.0D, -4.0D, 0xFFFFAA00));
        collector.submitCelestialBody(sun(1.0F));
        collector.submitLight(light(13L, 0.0D, 68.0D, 0.0D));

        DynamicRenderScene scene = collector.drain(frameState);
        require(scene.revision() == 1L, "first collected scene should use revision 1");
        require(scene.primitives().size() == 1, "same entity id should be coalesced");
        require(scene.primitives().get(0).x() == 4.0D, "latest entity payload should win");
        require(scene.particles().size() == 1, "particle should be present");
        require(scene.beams().size() == 1, "beam should be present");
        require(scene.celestialBodies().size() == 1, "celestial body should be present");
        require(scene.lights().size() == 1, "light should be present");
        require(collector.drain(frameState).equals(DynamicRenderScene.empty()), "collector should drain once");
    }

    private static void coalescesAndClipsBlockDecalsByStablePosition() {
        DynamicRenderSceneCollector collector = new DynamicRenderSceneCollector();
        collector.submitBlockDecal(new DynamicRenderScene.BlockDecal(
                2, 64, 3, 0.0F, 0.0F, 0.0F, 11, 2
        ));
        collector.submitBlockDecal(new DynamicRenderScene.BlockDecal(
                2, 64, 3, 0.125F, 0.0F, -0.125F, 12, 3
        ));
        for (int index = 0; index < DynamicRenderScene.MAX_GPU_BLOCK_DECALS + 8; index++) {
            collector.submitBlockDecal(new DynamicRenderScene.BlockDecal(
                    100 + index,
                    70,
                    100 + index,
                    0.0F,
                    0.0F,
                    0.0F,
                    20 + index,
                    index % 10
            ));
        }
        DynamicRenderScene scene = collector.drain(frameState(1L, 0.0D, 64.0D, 0.0D));
        require(scene.blockDecals().size() == DynamicRenderScene.MAX_GPU_BLOCK_DECALS,
                "block decals must remain bounded by the shader ABI capacity");
        DynamicRenderScene.BlockDecal nearest = scene.blockDecals().stream()
                .filter(decal -> decal.blockX() == 2 && decal.blockY() == 64 && decal.blockZ() == 3)
                .findFirst()
                .orElseThrow(() -> new AssertionError("nearest stable block decal was clipped"));
        require(nearest.textureId() == 12 && nearest.progress() == 3,
                "latest break stage for one BlockPos must replace the previous decal fact");
        require(nearest.offsetX() == 0.125F && nearest.offsetZ() == -0.125F,
                "block-state model offset must remain part of the decal payload");
    }

    private static void canonicalizesFrustumTraversalOrderByStablePrimitiveId() {
        RendererFrameState frameState = frameState(2L, 0.0D, 64.0D, 0.0D);
        DynamicRenderSceneCollector firstTraversal = new DynamicRenderSceneCollector();
        DynamicRenderSceneCollector rotatedTraversal = new DynamicRenderSceneCollector();

        firstTraversal.submitPrimitive(primitive(31L, 3.0D, 64.0D, -2.0D, 0xFFAA0000, "entity-31"));
        firstTraversal.submitPrimitive(primitive(7L, 7.0D, 64.0D, -3.0D, 0xFF00AA00, "entity-7"));
        firstTraversal.submitPrimitive(primitive(19L, 5.0D, 64.0D, -1.0D, 0xFF0000AA, "entity-19"));

        rotatedTraversal.submitPrimitive(primitive(19L, 5.0D, 64.0D, -1.0D, 0xFF0000AA, "entity-19"));
        rotatedTraversal.submitPrimitive(primitive(31L, 3.0D, 64.0D, -2.0D, 0xFFAA0000, "entity-31"));
        rotatedTraversal.submitPrimitive(primitive(7L, 7.0D, 64.0D, -3.0D, 0xFF00AA00, "entity-7"));

        DynamicRenderScene first = firstTraversal.drain(frameState);
        DynamicRenderScene rotated = rotatedTraversal.drain(frameState);
        require(first.primitives().equals(rotated.primitives()),
                "identical stable entity facts must not retain raster traversal order");
        require(first.primitives().stream().map(DynamicRenderScene.DynamicPrimitive::id).toList()
                        .equals(java.util.List.of(7L, 19L, 31L)),
                "TLAS primitive handoff must be sorted by persistent identity");
    }

    private static void canonicalizesBlockDecalsByStablePosition() {
        RendererFrameState frameState = frameState(3L, 0.0D, 64.0D, 0.0D);
        DynamicRenderScene.BlockDecal lowPosition = new DynamicRenderScene.BlockDecal(
                -2, 63, 4, 0.0F, 0.0F, 0.0F, 11, 1
        );
        DynamicRenderScene.BlockDecal highPosition = new DynamicRenderScene.BlockDecal(
                8, 70, -5, 0.125F, 0.0F, -0.125F, 12, 7
        );
        DynamicRenderSceneCollector forwardTraversal = new DynamicRenderSceneCollector();
        forwardTraversal.submitBlockDecal(highPosition);
        forwardTraversal.submitBlockDecal(lowPosition);
        DynamicRenderSceneCollector reverseTraversal = new DynamicRenderSceneCollector();
        reverseTraversal.submitBlockDecal(lowPosition);
        reverseTraversal.submitBlockDecal(highPosition);

        DynamicRenderScene forward = forwardTraversal.drain(frameState);
        DynamicRenderScene reverse = reverseTraversal.drain(frameState);
        require(forward.blockDecals().equals(reverse.blockDecals()),
                "identical block decal sets must not retain vanilla traversal order");
        require(forward.hasSameRenderPayload(reverse),
                "canonical block decal ordering must suppress hash-table and SSBO churn");
    }

    private static void preservesFullVanillaBlockPosIdentityForDecals() {
        DynamicRenderScene.BlockDecal origin = new DynamicRenderScene.BlockDecal(
                0, 0, 0, 0.0F, 0.0F, 0.0F, 11, 0
        );
        DynamicRenderScene.BlockDecal distantX = new DynamicRenderScene.BlockDecal(
                1 << 22, 0, 0, 0.0F, 0.0F, 0.0F, 12, 1
        );
        DynamicRenderScene.BlockDecal distantZ = new DynamicRenderScene.BlockDecal(
                0, 0, 1 << 22, 0.0F, 0.0F, 0.0F, 13, 2
        );
        require(origin.stableId() != distantX.stableId(),
                "block decal identity must retain all 26 vanilla BlockPos X bits");
        require(origin.stableId() != distantZ.stableId(),
                "block decal identity must retain all 26 vanilla BlockPos Z bits");
        require(new DynamicRenderScene.BlockDecal(
                        -33_554_432, -2_048, -33_554_432, 0.0F, 0.0F, 0.0F, 14, 3
                ).stableId() != new DynamicRenderScene.BlockDecal(
                        33_554_431, 2_047, 33_554_431, 0.0F, 0.0F, 0.0F, 15, 4
                ).stableId(),
                "opposite vanilla BlockPos boundaries must remain distinct decal identities");
    }

    private static void emitsExplicitPositiveRevisionClearScene() {
        DynamicRenderSceneCollector collector = new DynamicRenderSceneCollector();

        collector.submitPrimitive(primitive(1L, 1.0D, 64.0D, -1.0D, 0xFFFFFFFF, "entity"));
        DynamicRenderScene first = collector.drain(frameState(2L, 0.0D, 64.0D, 0.0D));
        require(first.hasRenderContent(), "first scene should carry content before clear");

        collector.requestClear();
        DynamicRenderScene clear = collector.drain(frameState(3L, 0.0D, 64.0D, 0.0D));
        require(clear.revision() == first.revision() + 1L, "clear should advance revision");
        require(clear.hasSceneUpdate(), "clear scene should still be a dynamic update");
        require(!clear.hasRenderContent(), "clear scene must carry no render content");
        require(collector.lastDrainSummary().clear(), "clear should be visible in summary");
    }

    private static void frameScopedCollectionClearsRetainedDynamicContent() {
        DynamicRenderSceneCollector collector = new DynamicRenderSceneCollector();
        RendererFrameState frameState = frameState(4L, 0.0D, 64.0D, 0.0D);

        collector.beginFrameCollection();
        collector.submitPrimitive(primitive(1L, 1.0D, 64.0D, -1.0D, 0xFFFFFFFF, "frame-entity"));
        collector.endFrameCollection();
        DynamicRenderScene content = collector.drain(frameState);
        require(content.hasRenderContent(), "frame-scoped content should drain normally");

        collector.beginFrameCollection();
        collector.endFrameCollection();
        DynamicRenderScene clear = collector.drain(frameState);
        require(clear.revision() == content.revision() + 1L, "empty frame after content should advance revision");
        require(clear.hasSceneUpdate(), "empty frame after content should be an explicit scene update");
        require(!clear.hasRenderContent(), "empty frame after content must clear retained dynamic objects");
        require(collector.lastDrainSummary().clear(), "frame-scoped empty drain should be summarized as clear");

        collector.beginFrameCollection();
        collector.endFrameCollection();
        require(collector.drain(frameState).equals(DynamicRenderScene.empty()),
                "consecutive empty frame should not spam clear revisions");
    }

    private static void repeatedFrameBeginPreservesAlreadyExtractedFacts() {
        DynamicRenderSceneCollector collector = new DynamicRenderSceneCollector();
        RendererFrameState frameState = frameState(5L, 0.0D, 64.0D, 0.0D);

        collector.beginFrameCollection();
        collector.submitPrimitive(primitive(17L, 2.0D, 65.0D, -4.0D, 0xFFFFFFFF, "extracted-entity"));
        collector.beginFrameCollection();
        collector.submitEnvironmentState(environmentState(6000L, 0.25F, 1.0F));
        collector.endFrameCollection();

        DynamicRenderScene scene = collector.drain(frameState);
        require(scene.primitives().size() == 1,
                "LevelRenderer fallback begin must preserve facts already captured by LevelExtractor");
        require(scene.environmentState().hasRenderContent(),
                "LevelRenderer fallback begin must still allow final frame environment facts");
    }

    private static void frameScopedModelInstancesCoalesceAndRetireWhenAbsent() {
        DynamicRenderSceneCollector collector = new DynamicRenderSceneCollector();
        RendererFrameState frameState = frameState(5L, 0.0D, 64.0D, 0.0D);
        DynamicRenderScene.DynamicModelInstance instance = modelInstance(0x0400_0000_0100_0000L);

        collector.beginFrameCollection();
        collector.submitModelInstance(instance);
        collector.endFrameCollection();
        DynamicRenderScene first = collector.drain(frameState);
        require(first.modelInstances().size() == 1,
                "frame-scoped model instance should be published into the persistent-slot lane");
        require(first.modelInstances().getFirst() == instance,
                "collector must hand the already retained model instance through without rebuilding it");
        DynamicRenderScene.DynamicModelFrameDelta firstDelta = first.modelFrameDelta();
        require(firstDelta.updateCount() == 1
                        && firstDelta.slotAt(0) == 0
                        && (firstDelta.dirtyMaskAt(0)
                        & DynamicRenderScene.DynamicModelFrameDelta.ADDED) != 0
                        && firstDelta.publicationAt(0) == instance,
                "first model publication must allocate one authoritative physical slot");

        collector.beginFrameCollection();
        collector.submitModelInstance(instance);
        collector.endFrameCollection();
        require(collector.drain(frameState).equals(DynamicRenderScene.empty()),
                "unchanged retained model instance must not publish a duplicate full dynamic scene");
        require(collector.modelLaneSummary().reusedSlots() == 1
                        && collector.modelLaneSummary().transformDirtySlots() == 0
                        && collector.modelLaneSummary().materialDirtySlots() == 0
                        && collector.modelLaneSummary().lightDirtySlots() == 0
                        && collector.modelLaneSummary().topologyDirtySlots() == 0,
                "stable model slot must record reuse without dirtying any GPU lane");

        collector.beginFrameCollection();
        collector.endFrameCollection();
        DynamicRenderScene clear = collector.drain(frameState);
        require(clear.hasSceneUpdate() && !clear.hasRenderContent(),
                "a model instance absent from the next collected frame must retire through an explicit clear");
        require(clear.revision() == first.revision() + 1L,
                "model retirement clear must advance the dynamic-scene revision exactly once");
    }

    private static void classifiesPersistentModelDirtyLanesIndependently() {
        DynamicRenderSceneCollector collector = new DynamicRenderSceneCollector();
        RendererFrameState frameState = frameState(6L, 0.0D, 64.0D, 0.0D);
        DynamicRenderScene.DynamicModelInstance base = modelInstance(0x0400_0000_0200_0000L);
        publishModelFrame(collector, frameState, base);

        DynamicRenderScene.DynamicModelInstance transformed = new DynamicRenderScene.DynamicModelInstance(
                base.id(), base.kind(), base.asset(),
                new DynamicMeshInstance.AffineTransform(
                        1.0F, 0.0F, 0.0F, 0.25F,
                        0.0F, 1.0F, 0.0F, 0.0F,
                        0.0F, 0.0F, 1.0F, 0.0F
                ),
                base.faceMaterials(), base.packedLight(), base.debugName()
        );
        publishModelFrame(collector, frameState, transformed);
        requireOnlyDirtyLane(collector.modelLaneSummary(), "transform");

        DynamicRenderScene.DynamicModelInstance relit = new DynamicRenderScene.DynamicModelInstance(
                base.id(), base.kind(), base.asset(), transformed.transform(),
                base.faceMaterials(), 0x00E0_00D0, base.debugName()
        );
        publishModelFrame(collector, frameState, relit);
        requireOnlyDirtyLane(collector.modelLaneSummary(), "light");

        DynamicMeshInstance.FaceMaterial previousMaterial = base.faceMaterials().getFirst();
        DynamicMeshInstance.FaceMaterial changedMaterial = new DynamicMeshInstance.FaceMaterial(
                previousMaterial.textureId(),
                previousMaterial.uv0(), previousMaterial.uv1(), previousMaterial.uv2(), previousMaterial.uv3(),
                0xFF80_FFFF,
                true,
                previousMaterial.alphaCutout(),
                previousMaterial.blendMode(),
                previousMaterial.lightEmission(),
                previousMaterial.foilMode(),
                previousMaterial.outlineRgba8(),
                previousMaterial.outlineOnly(),
                previousMaterial.alwaysOnTop(),
                previousMaterial.overlayCoords(),
                previousMaterial.decal()
        );
        DynamicRenderScene.DynamicModelInstance rematerialed = new DynamicRenderScene.DynamicModelInstance(
                base.id(), base.kind(), base.asset(), transformed.transform(),
                List.of(changedMaterial), relit.packedLight(), base.debugName()
        );
        publishModelFrame(collector, frameState, rematerialed);
        requireOnlyDirtyLane(collector.modelLaneSummary(), "material");

        DynamicMeshAsset replacementAsset = new DynamicMeshAsset(
                base.asset().id(),
                base.asset().revision() + 1L,
                new float[]{
                        0.0F, 0.0F, 0.0F,
                        1.0F, 0.0F, 0.0F,
                        1.0F, 1.0F, 0.0F,
                        0.0F, 1.0F, 0.0F
                },
                new int[]{0, 1, 2, 0, 2, 3},
                List.of(new DynamicMeshAsset.Face(2, true))
        );
        DynamicRenderScene.DynamicModelInstance retopologized = new DynamicRenderScene.DynamicModelInstance(
                base.id(), base.kind(), replacementAsset, transformed.transform(),
                rematerialed.faceMaterials(), relit.packedLight(), base.debugName()
        );
        publishModelFrame(collector, frameState, retopologized);
        requireOnlyDirtyLane(collector.modelLaneSummary(), "topology");
    }

    private static void captureSlotsReuseStableValuesAndAdvanceIndependentLaneRevisions() {
        DynamicRenderScene.DynamicModelInstance seed = modelInstance(0x0400_0000_0220_0000L);
        Matrix4f identity = new Matrix4f();
        DynamicRenderSceneCollector.beginCapturedModelFrame(0L);
        DynamicRenderSceneCollector.beginCapturedModelFrame(1L);

        DynamicRenderScene.DynamicModelInstance first =
                DynamicRenderSceneCollector.retainCapturedModelInstance(
                        seed.id(), seed.kind(), seed.asset(), identity, seed.faceMaterials(),
                        seed.packedLight(), seed.debugName(), 1L
                );
        DynamicMeshInstance.AffineTransform stableTransform = first.transform();
        DynamicRenderScene.DynamicModelInstance stable =
                DynamicRenderSceneCollector.retainCapturedModelInstance(
                        seed.id(), seed.kind(), seed.asset(), identity, seed.faceMaterials(),
                        seed.packedLight(), seed.debugName(), 1L
                );
        require(stable == first && stable.transform() == stableTransform,
                "stable captured pose must allocate neither a model publication nor an affine transform");

        Matrix4f animatedMatrix = new Matrix4f().translation(0.25F, 0.0F, 0.0F);
        DynamicRenderScene.DynamicModelInstance animated =
                DynamicRenderSceneCollector.retainCapturedModelInstance(
                        seed.id(), seed.kind(), seed.asset(), animatedMatrix, seed.faceMaterials(),
                        seed.packedLight(), seed.debugName(), 1L
                );
        require(animated != stable && animated.faceMaterials() == stable.faceMaterials(),
                "transform-only animation must preserve the retained material lane");
        require(animated.transformRevision() == stable.transformRevision() + 1L
                        && animated.topologyRevision() == stable.topologyRevision()
                        && animated.materialRevision() == stable.materialRevision()
                        && animated.lightRevision() == stable.lightRevision(),
                "transform-only animation advanced a non-transform revision");

        DynamicRenderSceneCollector collector = new DynamicRenderSceneCollector();
        RendererFrameState frameState = frameState(31L, 0.0D, 64.0D, 0.0D);
        publishModelFrame(collector, frameState, stable);
        collector.beginFrameCollection();
        collector.submitModelInstance(animated);
        collector.endFrameCollection();
        DynamicRenderScene transformScene = collector.drain(frameState);
        DynamicRenderScene.DynamicModelFrameDelta transformDelta = transformScene.modelFrameDelta();
        require(transformDelta.publicationAt(0) == null,
                "transform-only scatter must not materialize a complete model publication");
        for (int component = 0; component < 12; component++) {
            require(Float.floatToIntBits(transformDelta.transformAt(0, component))
                            == Float.floatToIntBits(animated.transformValue(component)),
                    "transform scatter diverged from the producer observation at component " + component);
        }
        require(transformDelta.membershipSnapshot().instanceAt(0) == stable,
                "transform animation must preserve the membership/topology publication identity");

        DynamicMeshInstance.AffineTransform animatedTransform = animated.transform();
        DynamicRenderScene.DynamicModelInstance relit =
                DynamicRenderSceneCollector.retainCapturedModelInstance(
                        seed.id(), seed.kind(), seed.asset(), animatedMatrix, seed.faceMaterials(),
                        0x00E0_00D0, seed.debugName(), 1L
                );
        require(relit.transform() == animatedTransform
                        && relit.lightRevision() == animated.lightRevision() + 1L
                        && relit.transformRevision() == animated.transformRevision()
                        && relit.materialRevision() == animated.materialRevision()
                        && relit.topologyRevision() == animated.topologyRevision(),
                "light-only update must reuse the transform and preserve other lane revisions");

        DynamicMeshInstance.FaceMaterial oldMaterial = seed.faceMaterials().getFirst();
        DynamicMeshInstance.FaceMaterial tintedMaterial = new DynamicMeshInstance.FaceMaterial(
                oldMaterial.textureId(),
                oldMaterial.uv0(), oldMaterial.uv1(), oldMaterial.uv2(), oldMaterial.uv3(),
                0xFF80_FFFF,
                true,
                oldMaterial.alphaCutout(),
                oldMaterial.blendMode(),
                oldMaterial.lightEmission(),
                oldMaterial.foilMode(),
                oldMaterial.outlineRgba8(),
                oldMaterial.outlineOnly(),
                oldMaterial.alwaysOnTop(),
                oldMaterial.overlayCoords(),
                oldMaterial.decal()
        );
        DynamicRenderScene.DynamicModelInstance rematerialed =
                DynamicRenderSceneCollector.retainCapturedModelInstance(
                        seed.id(), seed.kind(), seed.asset(), animatedMatrix, List.of(tintedMaterial),
                        relit.packedLight(), seed.debugName(), 1L
                );
        require(rematerialed.transform() == animatedTransform
                        && rematerialed.materialRevision() == relit.materialRevision() + 1L
                        && rematerialed.transformRevision() == relit.transformRevision()
                        && rematerialed.lightRevision() == relit.lightRevision()
                        && rematerialed.topologyRevision() == relit.topologyRevision(),
                "material-only update must preserve transform/light/topology revisions");

        DynamicMeshAsset revisedAsset = new DynamicMeshAsset(
                seed.asset().id(),
                seed.asset().revision() + 1L,
                seed.asset().vertexPositions(),
                seed.asset().indices(),
                seed.asset().faces()
        );
        DynamicRenderScene.DynamicModelInstance retopologized =
                DynamicRenderSceneCollector.retainCapturedModelInstance(
                        seed.id(), seed.kind(), revisedAsset, animatedMatrix, rematerialed.faceMaterials(),
                        rematerialed.packedLight(), seed.debugName(), 1L
                );
        require(retopologized.transform() == animatedTransform
                        && retopologized.topologyRevision() == rematerialed.topologyRevision() + 1L
                        && retopologized.transformRevision() == rematerialed.transformRevision()
                        && retopologized.materialRevision() == rematerialed.materialRevision()
                        && retopologized.lightRevision() == rematerialed.lightRevision(),
                "topology-only update must preserve transform/material/light revisions");
        require(DynamicRenderSceneCollector.retainedCapturedModelInstanceCount() == 1,
                "capture slot owner must retain exactly one slot for one primitive identity");
    }

    /**
     * A producer slot is not world state. A late capture from a retired world
     * must be rejected even when Minecraft immediately reuses its stable ID.
     */
    private static void rejectsCapturedModelObservationFromRetiredWorld() {
        DynamicRenderScene.DynamicModelInstance worldAModel = modelInstance(0x0400_0000_0220_0001L);
        DynamicRenderSceneCollector.beginCapturedModelFrame(100L);
        DynamicRenderScene.DynamicModelObservation stale =
                DynamicRenderSceneCollector.retainCapturedModelObservation(
                        worldAModel.id(), worldAModel.kind(), worldAModel.asset(), worldAModel.transform(),
                        worldAModel.faceMaterials(), worldAModel.packedLight(), "world-a",
                        worldAModel.renderLane(), 100L
                );
        DynamicRenderSceneCollector.commitCapturedModelObservation(stale);
        require(DynamicRenderSceneCollector.retainedCapturedModelInstanceCount() == 1,
                "world A capture must be retained before its lifecycle boundary");

        DynamicRenderSceneCollector.resetCapturedModelObservationsForWorld();
        require(DynamicRenderSceneCollector.retainedCapturedModelInstanceCount() == 0,
                "world reset must retire producer capture slots, not only collector slots");

        DynamicRenderSceneCollector collector = new DynamicRenderSceneCollector();
        collector.submitModelObservation(stale);
        require(!collector.drain(frameState(100L, 0.0D, 64.0D, 0.0D)).hasSceneUpdate(),
                "late model capture from a retired world must be rejected before publication");

        DynamicRenderScene.DynamicModelInstance worldBModel = modelInstance(worldAModel.id());
        DynamicRenderSceneCollector.beginCapturedModelFrame(101L);
        DynamicRenderScene.DynamicModelObservation current =
                DynamicRenderSceneCollector.retainCapturedModelObservation(
                        worldBModel.id(), worldBModel.kind(), worldBModel.asset(), worldBModel.transform(),
                        worldBModel.faceMaterials(), worldBModel.packedLight(), "world-b",
                        worldBModel.renderLane(), 101L
                );
        DynamicRenderSceneCollector.commitCapturedModelObservation(current);
        collector.beginFrameCollection();
        collector.submitModelObservation(current);
        collector.endFrameCollection();
        DynamicRenderScene currentScene = collector.drain(frameState(101L, 0.0D, 64.0D, 0.0D));
        require(currentScene.modelInstances().size() == 1
                        && currentScene.modelInstances().getFirst().debugName().equals("world-b"),
                "new-world capture with a reused stable ID must be independently admitted");
        DynamicRenderSceneCollector.resetCapturedModelObservationsForWorld();
    }

    private static void doesNotPublishPartialPersistentFrame() {
        DynamicRenderSceneCollector collector = new DynamicRenderSceneCollector();
        RendererFrameState frameState = frameState(6L, 0.0D, 64.0D, 0.0D);
        DynamicRenderScene.DynamicModelInstance model = modelInstance(0x0400_0000_0240_0000L);

        collector.beginFrameCollection();
        collector.submitModelInstance(model);
        require(!collector.requiresImmediateDrain(),
                "an active collection transaction must not expose a partial model membership");
        require(collector.drain(frameState).equals(DynamicRenderScene.empty()),
                "drain during active collection must defer publication until endFrameCollection");
        collector.endFrameCollection();
        require(collector.drain(frameState).modelInstances().equals(List.of(model)),
                "completed collection must publish the deferred persistent model membership");
    }

    private static void explicitRenderLanePreservesHashAndRevisionContracts() {
        DynamicRenderScene.DynamicModelInstance inferred = modelInstance(0x0400_0000_0230_0000L);
        DynamicRenderScene.DynamicModelInstance explicitWorld = new DynamicRenderScene.DynamicModelInstance(
                inferred.id(), inferred.kind(), inferred.asset(), inferred.transform(),
                inferred.faceMaterials(), inferred.packedLight(), inferred.debugName(), DynamicRenderLane.WORLD
        );
        require(explicitWorld.equals(inferred) && explicitWorld.hashCode() == inferred.hashCode(),
                "an explicit render lane must preserve the material contribution to the value hash");

        DynamicRenderScene.DynamicModelInstance stable = explicitWorld.withObservation(
                explicitWorld.kind(), explicitWorld.asset(), explicitWorld.transform(),
                explicitWorld.faceMaterials(), explicitWorld.packedLight(), explicitWorld.debugName(),
                DynamicRenderLane.WORLD
        );
        require(stable == explicitWorld,
                "a stable explicit render-lane observation must reuse the immutable publication");

        DynamicRenderScene.DynamicModelInstance overlay = explicitWorld.withObservation(
                explicitWorld.kind(), explicitWorld.asset(), explicitWorld.transform(),
                explicitWorld.faceMaterials(), explicitWorld.packedLight(), explicitWorld.debugName(),
                DynamicRenderLane.ALWAYS_ON_TOP
        );
        require(overlay.transformRevision() == explicitWorld.transformRevision() + 1L
                        && overlay.materialRevision() == explicitWorld.materialRevision(),
                "a lane-only update must dirty the TLAS transform lane without dirtying material state");
    }

    private static void retiresMissingTransientLanesWhileModelSlotRemains() {
        DynamicRenderSceneCollector collector = new DynamicRenderSceneCollector();
        RendererFrameState frameState = frameState(6L, 0.0D, 64.0D, 0.0D);
        DynamicRenderScene.DynamicModelInstance model = modelInstance(0x0400_0000_0250_0000L);

        collector.beginFrameCollection();
        collector.submitModelInstance(model);
        collector.submitParticle(particle(91L, 1.0D, 65.0D, -1.0D, 0xCCFF_FFFF));
        collector.endFrameCollection();
        DynamicRenderScene withParticle = collector.drain(frameState);
        require(withParticle.modelInstances().size() == 1 && withParticle.particles().size() == 1,
                "first mixed frame must publish both persistent and transient lanes");

        collector.beginFrameCollection();
        collector.submitModelInstance(model);
        collector.endFrameCollection();
        DynamicRenderScene retiredParticle = collector.drain(frameState);
        require(retiredParticle.hasSceneUpdate()
                        && retiredParticle.modelInstances().equals(List.of(model))
                        && retiredParticle.particles().isEmpty(),
                "missing transient lane must retire even while an unchanged model slot remains active");
    }

    private static void boundsPersistentModelSlotsWithoutEvictingSeenOwners() {
        DynamicRenderSceneCollector collector = new DynamicRenderSceneCollector(
                new DynamicRenderSceneCollector.Limits(4, 2, 8, 8, 4, 8, 8)
        );
        RendererFrameState frameState = frameState(7L, 0.0D, 64.0D, 0.0D);
        DynamicRenderScene.DynamicModelInstance first = modelInstance(0x0400_0000_0300_0000L);
        DynamicRenderScene.DynamicModelInstance second = modelInstance(0x0400_0000_0300_0001L);
        DynamicRenderScene.DynamicModelInstance overflow = modelInstance(0x0400_0000_0300_0002L);

        collector.beginFrameCollection();
        collector.submitModelInstance(first);
        collector.submitModelInstance(second);
        collector.submitModelInstance(overflow);
        collector.endFrameCollection();
        DynamicRenderScene bounded = collector.drain(frameState);
        require(bounded.modelInstances().equals(List.of(first, second)),
                "persistent model capacity must retain the first admitted stable slots");
        require(collector.modelLaneSummary().activeSlots() == 2
                        && collector.modelLaneSummary().droppedSlots() == 1,
                "persistent model slot table must remain bounded and report overflow");

        DynamicRenderScene.DynamicModelInstance replacement = modelInstance(0x0400_0000_0300_0003L);
        collector.beginFrameCollection();
        collector.submitModelInstance(second);
        collector.submitModelInstance(replacement);
        collector.endFrameCollection();
        DynamicRenderScene replaced = collector.drain(frameState);
        require(replaced.modelInstances().equals(List.of(second, replacement)),
                "an unseen prior owner may be retired to admit a current-frame replacement");
        require(collector.modelLaneSummary().retiredSlots() == 1
                        && collector.modelLaneSummary().droppedSlots() == 0,
                "seen owners must survive capacity replacement without eviction churn");
    }

    private static void publishModelFrame(
            DynamicRenderSceneCollector collector,
            RendererFrameState frameState,
            DynamicRenderScene.DynamicModelInstance instance
    ) {
        collector.beginFrameCollection();
        collector.submitModelInstance(instance);
        collector.endFrameCollection();
        require(collector.drain(frameState).hasSceneUpdate(), "dirty model lane must publish a scene update");
    }

    private static void requireOnlyDirtyLane(
            DynamicRenderSceneCollector.ModelLaneSummary summary,
            String lane
    ) {
        require(summary.addedSlots() == 0 && summary.reusedSlots() == 1 && summary.retiredSlots() == 0,
                lane + " update must reuse exactly one persistent slot");
        require(summary.transformDirtySlots() == (lane.equals("transform") ? 1 : 0),
                lane + " update dirtied the wrong transform lane count");
        require(summary.materialDirtySlots() == (lane.equals("material") ? 1 : 0),
                lane + " update dirtied the wrong material lane count");
        require(summary.lightDirtySlots() == (lane.equals("light") ? 1 : 0),
                lane + " update dirtied the wrong light lane count");
        require(summary.topologyDirtySlots() == (lane.equals("topology") ? 1 : 0),
                lane + " update dirtied the wrong topology lane count");
    }

    private static void clipsToGpuCapacityAndKeepsNearestFacts() {
        DynamicRenderSceneCollector collector = new DynamicRenderSceneCollector();
        RendererFrameState frameState = frameState(5L, 0.0D, 64.0D, 0.0D);

        for (int index = 0; index < DynamicRenderScene.MAX_GPU_PRIMITIVES + 8; index++) {
            double distance = index < 8 ? 500.0D + index : index - 8.0D;
            collector.submitPrimitive(primitive(index, distance, 64.0D, 0.0D, 0xFF0000FF, "entity-" + index));
        }
        for (int index = 0; index < DynamicRenderScene.MAX_GPU_PARTICLES + 8; index++) {
            double distance = index < 8 ? 500.0D + index : index - 8.0D;
            collector.submitParticle(particle(index, 0.0D, 64.0D, distance, 0x88FFFFFF));
        }
        for (int index = 0; index < DynamicRenderScene.MAX_GPU_BEAMS + 8; index++) {
            double distance = index < 8 ? 500.0D + index : index - 8.0D;
            collector.submitBeam(beam(index, distance, 64.0D, 0.0D, distance, 70.0D, 0.0D, 0xFFFFAA00));
        }

        DynamicRenderScene scene = collector.drain(frameState);
        require(scene.primitives().size() == DynamicRenderScene.MAX_GPU_PRIMITIVES,
                "primitive count should be clipped to SSBO capacity");
        require(scene.particles().size() == DynamicRenderScene.MAX_GPU_PARTICLES,
                "particle count should be clipped to SSBO capacity");
        require(scene.beams().size() == DynamicRenderScene.MAX_GPU_BEAMS,
                "beam count should be clipped to SSBO capacity");
        require(scene.primitives().stream().noneMatch(primitive -> primitive.x() >= 500.0D),
                "far primitive overflow should be clipped before near MC-visible objects");
        require(scene.particles().stream().noneMatch(particle -> particle.z() >= 500.0D),
                "far particle overflow should be clipped before near MC-visible particles");
        require(scene.beams().stream().noneMatch(beam -> beam.startX() >= 500.0D),
                "far beam overflow should be clipped before near MC-visible beams");
        require(collector.lastDrainSummary().droppedPrimitives() == 8, "summary should report dropped primitives");
        require(collector.lastDrainSummary().droppedParticles() == 8, "summary should report dropped particles");
        require(collector.lastDrainSummary().droppedBeams() == 8, "summary should report dropped beams");
    }

    private static void rejectsInvalidLimits() {
        RuntimeException invalid = expectFailure(() ->
                new DynamicRenderSceneCollector.Limits(0, 1, 1, 1, 1, 1, 1));
        require(invalid.getMessage().contains("maxAnalyticPrimitives"),
                "invalid limits should name the bad field");
    }

    private static void keepsTlasModelsBeyondAnalyticCapacity() {
        DynamicRenderSceneCollector collector = new DynamicRenderSceneCollector(
                new DynamicRenderSceneCollector.Limits(4, 128, 8, 8, 4, 8, 8)
        );
        RendererFrameState frameState = frameState(6L, 0.0D, 64.0D, 0.0D);
        for (int index = 0; index < 8; index++) {
            collector.submitPrimitive(primitive(
                    index,
                    index,
                    64.0D,
                    0.0D,
                    0xFFFF_FFFF,
                    "analytic-" + index
            ));
        }
        for (int index = 0; index < 96; index++) {
            collector.submitPrimitive(modelPrimitive(
                    1_000L + index,
                    index * 0.25D,
                    64.0D,
                    -4.0D,
                    "model-" + index
            ));
        }

        DynamicRenderScene scene = collector.drain(frameState);
        long analyticCount = scene.primitives().stream().filter(
                DynamicRenderScene.DynamicPrimitive::usesAnalyticFastPath
        ).count();
        long tlasCount = scene.primitives().stream().filter(
                DynamicRenderScene.DynamicPrimitive::usesTlasGeometry
        ).count();
        require(analyticCount == 4L, "analytic primitives must respect their SSBO limit");
        require(tlasCount == 96L, "TLAS model primitives must use the independent model limit");
        require(collector.lastDrainSummary().analyticPrimitives() == 4,
                "summary must report selected analytic primitives");
        require(collector.lastDrainSummary().tlasPrimitives() == 96,
                "summary must report selected TLAS primitives");
        require(collector.lastDrainSummary().droppedAnalyticPrimitives() == 4,
                "summary must report only analytic overflow");
        require(collector.lastDrainSummary().droppedTlasPrimitives() == 0,
                "TLAS primitives must not be clipped by the analytic budget");
    }

    private static void drainsWeatherAndEnvironmentAsFrameScopedRenderFacts() {
        DynamicRenderSceneCollector collector = new DynamicRenderSceneCollector();
        RendererFrameState frameState = frameState(6L, 0.0D, 64.0D, 0.0D);

        collector.beginFrameCollection();
        collector.submitEnvironmentState(new DynamicRenderScene.EnvironmentState(
                true,
                0.25F,
                0.35F,
                0.45F,
                1.0F,
                16.0F,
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
                1234L,
                0.5F,
                true
        ));
        collector.submitWeatherColumn(new DynamicRenderScene.WeatherColumn(
                DynamicRenderScene.WeatherKind.RAIN,
                0,
                1,
                62.0F,
                72.0F,
                0.0F,
                0.25F,
                0x00F000F0,
                0.75F
        ));
        collector.endFrameCollection();

        DynamicRenderScene scene = collector.drain(frameState);
        require(scene.hasRenderContent(), "weather and environment should make the dynamic scene renderable");
        require(scene.weatherColumns().size() == 1, "weather column should drain as its own bounded stream");
        require(scene.environmentState().fogKnown(), "fog state should survive collector drain");
        require(scene.environmentState().cloudKnown(), "cloud state should survive collector drain");
        require(collector.lastDrainSummary().weatherColumns() == 1, "summary should count weather columns");
        require(collector.lastDrainSummary().environmentStates() == 1, "summary should count environment state");

        collector.beginFrameCollection();
        collector.endFrameCollection();
        DynamicRenderScene clear = collector.drain(frameState);
        require(clear.hasSceneUpdate() && !clear.hasRenderContent(),
                "empty frame after weather should clear retained environment facts");
    }

    private static void publishesAnimatedEnvironmentClockAndCoalescesExactDuplicates() {
        DynamicRenderSceneCollector collector = new DynamicRenderSceneCollector();
        RendererFrameState frameState = frameState(7L, 0.0D, 64.0D, 0.0D);

        collector.beginFrameCollection();
        collector.submitEnvironmentState(environmentState(1200L, 0.1F, 1.0F));
        submitWeatherGrid(collector, 0.75F);
        collector.endFrameCollection();
        DynamicRenderScene first = collector.drain(frameState);
        require(first.hasSceneUpdate(), "first MC-like weather frame should publish dynamic content");
        require(first.weatherColumns().size() == DynamicRenderScene.MAX_GPU_WEATHER_COLUMNS,
                "first MC-like weather frame should fill the weather SSBO budget");

        int duplicateFrames = 256;
        long startNanos = System.nanoTime();
        for (int frame = 0; frame < duplicateFrames; frame++) {
            collector.beginFrameCollection();
            collector.submitEnvironmentState(environmentState(1200L, 0.1F, 1.0F));
            submitWeatherGrid(collector, 0.75F);
            collector.endFrameCollection();
            DynamicRenderScene repeated = collector.drain(frameState(8L + frame, 0.0D, 64.0D, 0.0D));
            require(repeated.equals(DynamicRenderScene.empty()),
                    "exact duplicate weather/environment payload must coalesce at frame " + frame);
        }
        long elapsedNanos = Math.max(1L, System.nanoTime() - startNanos);
        long simulatedFps = (duplicateFrames * 1_000_000_000L) / elapsedNanos;
        require(simulatedFps >= 500L,
                "MC-like exact duplicate weather/environment collector gate below 500 FPS: fps=" + simulatedFps);

        int animatedFrames = 64;
        for (int frame = 0; frame < animatedFrames; frame++) {
            collector.beginFrameCollection();
            collector.submitEnvironmentState(environmentState(1201L + frame, (frame & 31) / 31.0F, 1.0F));
            submitWeatherGrid(collector, 0.75F);
            collector.endFrameCollection();
            DynamicRenderScene animated = collector.drain(frameState(2048L + frame, 0.0D, 64.0D, 0.0D));
            require(animated.equals(DynamicRenderScene.empty()),
                    "environment clock must remain frame-uniform work at frame " + frame);
        }

        collector.beginFrameCollection();
        collector.submitEnvironmentState(environmentState(4096L, 0.5F, 1.0F));
        submitWeatherGrid(collector, 0.55F);
        collector.endFrameCollection();
        DynamicRenderScene changedWeather = collector.drain(frameState(9000L, 0.0D, 64.0D, 0.0D));
        require(changedWeather.hasSceneUpdate(), "visible weather alpha change must still publish a dynamic update");
        require(changedWeather.revision() == first.revision() + 1L,
                "weather alpha change must advance from the retained dynamic-scene revision");
    }

    private static void sustainsHighPressureMcLikeFactChurn() {
        DynamicRenderSceneCollector collector = new DynamicRenderSceneCollector();
        long lastRevision = 0L;
        long totalDropped = 0L;
        for (int frame = 0; frame < STRESS_FRAMES; frame++) {
            RendererFrameState frameState = frameState(
                    1000L + frame,
                    Math.sin(frame * 0.031D) * 24.0D,
                    65.0D + Math.cos(frame * 0.017D) * 2.0D,
                    Math.cos(frame * 0.029D) * 24.0D
            );
            for (int index = 0; index < FACTS_PER_FRAME; index++) {
                long stableId = (frame * 31L + index) & 0x3FFL;
                double phase = frame * 0.013D + index * 0.071D;
                double x = Math.sin(phase) * 96.0D;
                double y = 62.0D + (index % 16);
                double z = Math.cos(phase) * 96.0D;
                int color = rgba8((index * 37) & 0xFF, (index * 67) & 0xFF, (index * 97) & 0xFF, 0xFF);

                switch (index & 3) {
                    case 0 -> collector.submitPrimitive(primitive(stableId, x, y, z, color, "entity-or-drop"));
                    case 1 -> collector.submitParticle(particle(stableId, x, y, z, color));
                    case 2 -> collector.submitBeam(beam(stableId, x, y, z, x, y + 6.0D, z, color));
                    default -> collector.submitLight(light(stableId, x, y, z));
                }
            }
            collector.submitCelestialBody((frame & 1) == 0 ? sun(1.0F) : moon(0.35F));

            DynamicRenderScene scene = collector.drain(frameState);
            require(scene.hasRenderContent(), "stress frame should produce dynamic content");
            require(scene.revision() > lastRevision, "stress revisions must monotonically advance");
            require(scene.primitives().size() <= DynamicRenderScene.MAX_GPU_PRIMITIVES,
                    "stress primitives must respect GPU capacity");
            require(scene.particles().size() <= DynamicRenderScene.MAX_GPU_PARTICLES,
                    "stress particles must respect GPU capacity");
            require(scene.beams().size() <= DynamicRenderScene.MAX_GPU_BEAMS,
                    "stress beams must respect GPU capacity");
            require(scene.celestialBodies().size() <= DynamicRenderScene.MAX_GPU_CELESTIAL_BODIES,
                    "stress celestial bodies must respect GPU capacity");
            totalDropped += collector.lastDrainSummary().droppedElements();
            lastRevision = scene.revision();

            if ((frame & 511) == 511) {
                collector.requestClear();
                DynamicRenderScene clear = collector.drain(frameState);
                require(clear.hasSceneUpdate() && !clear.hasRenderContent(),
                        "periodic stress clear should produce positive-revision empty scene");
                lastRevision = clear.revision();
            }
        }
        require(totalDropped > 0L, "stress should overflow capacity so clipping is actually exercised");
    }

    private static DynamicRenderScene.DynamicPrimitive primitive(
            long id,
            double x,
            double y,
            double z,
            int rgba8,
            String debugName
    ) {
        return new DynamicRenderScene.DynamicPrimitive(
                id,
                DynamicRenderScene.PrimitiveKind.ENTITY,
                DynamicRenderScene.PrimitiveGeometryKind.IMPOSTOR,
                x,
                y,
                z,
                0.0F,
                0.0F,
                0.0F,
                0.5F,
                rgba8,
                0,
                0x00F000F0,
                true,
                debugName
        );
    }

    private static DynamicRenderScene.DynamicModelInstance modelInstance(long id) {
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
        return new DynamicRenderScene.DynamicModelInstance(
                id,
                DynamicRenderScene.PrimitiveKind.ENTITY,
                asset,
                DynamicMeshInstance.AffineTransform.identity(),
                List.of(material),
                0x00F0_00F0,
                "persistent-model"
        );
    }

    private static DynamicRenderScene.DynamicPrimitive modelPrimitive(
            long id,
            double x,
            double y,
            double z,
            String debugName
    ) {
        return new DynamicRenderScene.DynamicPrimitive(
                id,
                DynamicRenderScene.PrimitiveKind.ENTITY,
                DynamicRenderScene.PrimitiveGeometryKind.MODEL,
                x,
                y,
                z,
                0.0F,
                0.0F,
                0.0F,
                0.25F,
                0xFFFF_FFFF,
                0,
                0x00F0_00F0,
                true,
                debugName
        );
    }

    private static DynamicRenderScene.BillboardParticle particle(long id, double x, double y, double z, int rgba8) {
        return new DynamicRenderScene.BillboardParticle(
                id,
                DynamicRenderScene.ParticleKind.CUTOUT_BILLBOARD,
                x,
                y,
                z,
                0.25F,
                rgba8,
                0,
                0x00F000F0,
                0.5F
        );
    }

    private static DynamicRenderScene.Beam beam(
            long id,
            double startX,
            double startY,
            double startZ,
            double endX,
            double endY,
            double endZ,
            int rgba8
    ) {
        return new DynamicRenderScene.Beam(
                id,
                DynamicRenderScene.BeamKind.BEACON,
                startX,
                startY,
                startZ,
                endX,
                endY,
                endZ,
                0.08F,
                rgba8,
                0,
                0x00F0_00F0,
                true
        );
    }

    private static DynamicRenderScene.CelestialBody sun(float brightness) {
        return new DynamicRenderScene.CelestialBody(
                DynamicRenderScene.CelestialKind.SUN,
                0.0F,
                1.0F,
                0.0F,
                0.08F,
                0xFFFFEEAA,
                0,
                brightness
        );
    }

    private static DynamicRenderScene.CelestialBody moon(float brightness) {
        return new DynamicRenderScene.CelestialBody(
                DynamicRenderScene.CelestialKind.MOON,
                0.0F,
                -1.0F,
                0.0F,
                0.06F,
                0xFFCCCCFF,
                0,
                brightness
        );
    }

    private static DynamicRenderScene.SceneLight light(long id, double x, double y, double z) {
        return new DynamicRenderScene.SceneLight(
                id,
                DynamicRenderScene.LightKind.ENTITY_EMISSION,
                x,
                y,
                z,
                0.0F,
                -1.0F,
                0.0F,
                8.0F,
                1.0F,
                0xFFFFFF,
                true
        );
    }

    private static void submitWeatherGrid(DynamicRenderSceneCollector collector, float alpha) {
        for (int z = 0; z < 16; z++) {
            for (int x = 0; x < 16; x++) {
                collector.submitWeatherColumn(new DynamicRenderScene.WeatherColumn(
                        DynamicRenderScene.WeatherKind.RAIN,
                        x - 8,
                        z - 8,
                        62.0F,
                        86.0F,
                        (x & 3) * 0.125F,
                        (z & 3) * 0.125F,
                        0x00F000F0,
                        alpha
                ));
            }
        }
    }

    private static DynamicRenderScene.EnvironmentState environmentState(
            long gameTime,
            float partialTicks,
            float fogAlpha
    ) {
        return new DynamicRenderScene.EnvironmentState(
                true,
                0.25F,
                0.35F,
                0.45F,
                fogAlpha,
                16.0F,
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

    private static RendererFrameState frameState(long sequence, double cameraX, double cameraY, double cameraZ) {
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

    private static int rgba8(int red, int green, int blue, int alpha) {
        return (red & 0xFF)
                | ((green & 0xFF) << 8)
                | ((blue & 0xFF) << 16)
                | ((alpha & 0xFF) << 24);
    }

    private static RuntimeException expectFailure(Runnable runnable) {
        try {
            runnable.run();
        } catch (RuntimeException ex) {
            return ex;
        }
        throw new AssertionError("expected failure did not occur");
    }

    private static int intProperty(String name, int defaultValue) {
        String raw = System.getProperty(name);
        if (raw == null || raw.isBlank()) {
            return defaultValue;
        }
        try {
            int parsed = Integer.parseInt(raw.trim());
            return parsed > 0 ? parsed : defaultValue;
        } catch (NumberFormatException ignored) {
            return defaultValue;
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
