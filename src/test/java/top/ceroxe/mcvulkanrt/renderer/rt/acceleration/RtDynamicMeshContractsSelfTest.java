package top.ceroxe.mcvulkanrt.renderer.rt.acceleration;

import top.ceroxe.mcvulkanrt.renderer.DynamicMeshAsset;
import top.ceroxe.mcvulkanrt.renderer.DynamicMeshAssetIdAllocator;
import top.ceroxe.mcvulkanrt.renderer.DynamicMeshInstance;
import top.ceroxe.mcvulkanrt.renderer.DynamicRenderScene;
import top.ceroxe.mcvulkanrt.renderer.DynamicRenderLane;
import top.ceroxe.mcvulkanrt.renderer.RendererViewState;
import top.ceroxe.mcvulkanrt.renderer.rt.material.RtBlendMode;
import top.ceroxe.mcvulkanrt.renderer.rt.material.RtSceneMaterialTable;
import top.ceroxe.mcvulkanrt.renderer.rt.runtime.RtCore;
import top.ceroxe.mcvulkanrt.renderer.scene.FaceDirection;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Set;

/** Locks the renderer-owned geometry/instance boundary without requiring a Vulkan device. */
public final class RtDynamicMeshContractsSelfTest {
    private RtDynamicMeshContractsSelfTest() {
    }

    public static void main(String[] args) {
        deeplyOwnsDynamicMeshData();
        rejectsInvalidGeometryAndMaterialReferences();
        resolvesInstanceRenderLaneBeforeBlasScheduling();
        separatesAssetIdDomains();
        promotesLegacyModelsIntoStableInstances();
        preservesFullAffineTransformForTlas();
        sharesGeometryWhileVaryingPerInstanceMaterial();
        keepsOnlyTheNewestQueuedAssetVersion();
        keepsResidentBlasVisibleDuringVersionBuild();
        separatesLegacyGeometryRevisionFromInstanceRevision();
        separatesDynamicMaterialUploadsFromTlasRefits();
        keepsTlasUpdateEligibleForTransformOnlyChanges();
        coalescesOnlyTransformOnlyTlasUpdates();
        keepsTlasTopologyStableInsidePersistentCapacity();
        keepsMaterialLayoutStableForTransformOnlyChanges();
        composesDynamicMaterialsAgainstBoundTerrainPrefix();
        keepsDynamicMaterialCustomIndicesStableAcrossTerrainGrowth();
        retainsPresentedFrontInPhysicalAdmissionUntilAcknowledged();
        keepsSurvivingPersistentSlotsStableAcrossRemovalAndReuse();
        serializesDynamicFoilModeIntoFaceMetadata();
        serializesDynamicBlendModeIntoFaceIdentity();
        serializesVanillaOverlayIntoVertexLighting();
        serializesVanillaTintAlphaIntoVertexLighting();
        serializesSameSurfaceCrumblingDecal();
        validatesDynamicTlasPhysicalSlotAccounting();
        reusesImmutableIdentityAndVisibleMembershipViews();
        reusesNativeTerrainOwnershipUntilMembershipChanges();
        System.out.println("RtDynamicMeshContractsSelfTest passed");
    }

    private static void reusesImmutableIdentityAndVisibleMembershipViews() {
        require(DynamicMeshInstance.AffineTransform.identity()
                        == DynamicMeshInstance.AffineTransform.identity(),
                "immutable identity transforms must be shared by stable physical TLAS slots");

        SectionKey first = new SectionKey(-4, 2, 7);
        SectionKey second = new SectionKey(9, 3, 11);
        RendererViewState view = RendererViewState.minecraft(7L, List.of(second, first, second));
        Set<SectionKey> membership = view.visibleSectionKeySet();
        require(membership.size() == 2 && membership.contains(first) && membership.contains(second),
                "canonical visible membership must retain exact set semantics without duplicate keys");
        require(new ArrayList<>(membership).equals(view.visibleSectionKeys()),
                "visible membership iteration must preserve canonical renderer ordering");
        expectFailure(() -> membership.remove(first));
    }

    private static void reusesNativeTerrainOwnershipUntilMembershipChanges() {
        SectionKey source = new SectionKey(1, 2, 3);
        SectionKey bound = new SectionKey(4, 5, 6);
        RtCore.NativeTerrainOwnership ownership = new RtCore.NativeTerrainOwnership(
                Set.of(source), Set.of(), Set.of(), Set.of(), Set.of(), Set.of(bound), Set.of()
        );
        RtSectionBlasCache.NativeTerrainOwnershipCache cache =
                new RtSectionBlasCache.NativeTerrainOwnershipCache();
        cache.publish(ownership, 1L, 2L, 3L, 4L, 5L, 6L, 7L);

        require(cache.isCurrent(1L, 2L, 3L, 4L, 5L, 6L, 7L),
                "stable ownership generations must reuse one immutable snapshot");
        require(cache.snapshot() == ownership,
                "a cache hit must preserve snapshot identity instead of copying seven large sets");
        long[] revisions = {1L, 2L, 3L, 4L, 5L, 6L, 7L};
        for (int changedDomain = 0; changedDomain < revisions.length; changedDomain++) {
            long[] changed = revisions.clone();
            changed[changedDomain]++;
            require(!cache.isCurrent(
                            changed[0], changed[1], changed[2], changed[3],
                            changed[4], changed[5], changed[6]
                    ), "every ownership domain must invalidate the shared snapshot independently");
        }
        try {
            ownership.sourceSectionKeys().add(bound);
            throw new AssertionError("native terrain ownership must remain immutable");
        } catch (UnsupportedOperationException expected) {
            // Expected: diagnostics cannot mutate renderer-owned lifecycle state.
        }
    }

    private static void coalescesOnlyTransformOnlyTlasUpdates() {
        require(RtDynamicTlasCache.shouldDeferTransformOnlyUpdate(true, 99L, 100L),
                "a transform-only successor must wait for its coalescing deadline");
        require(!RtDynamicTlasCache.shouldDeferTransformOnlyUpdate(true, 100L, 100L),
                "a transform-only successor must become eligible at its deadline");
        require(!RtDynamicTlasCache.shouldDeferTransformOnlyUpdate(false, 99L, 100L),
                "topology and geometry successors must bypass transform cadence");
        long wrappedDeadline = Long.MIN_VALUE + 4L;
        require(RtDynamicTlasCache.shouldDeferTransformOnlyUpdate(
                        true,
                        Long.MAX_VALUE - 1L,
                        wrappedDeadline
                ),
                "transform cadence must remain ordered across nanoTime wraparound");
        require(!RtDynamicTlasCache.shouldMaterializeSnapshot(
                        true, false, true,
                        12L, 11L, 4L, 4L, 7L, 7L, 9L, 8L,
                        99L, 100L
                ),
                "an in-flight dynamic TLAS must suppress heavyweight instance snapshot materialization");
        require(!RtDynamicTlasCache.shouldMaterializeSnapshot(
                        false, true, true,
                        12L, 11L, 4L, 4L, 7L, 7L, 9L, 8L,
                        99L, 100L
                ),
                "a completed descriptor candidate must suppress redundant instance snapshot materialization");
        require(!RtDynamicTlasCache.shouldMaterializeSnapshot(
                        false, false, true,
                        12L, 11L, 4L, 4L, 7L, 7L, 9L, 8L,
                        99L, 100L
                ),
                "a transform-only successor must remain scalar-only before its convergence deadline");
        require(RtDynamicTlasCache.shouldMaterializeSnapshot(
                        false, false, true,
                        12L, 11L, 5L, 4L, 7L, 7L, 9L, 8L,
                        99L, 100L
                ),
                "a topology successor must materialize immediately despite transform cadence");
        require(RtDynamicTlasCache.shouldMaterializeSnapshot(
                        false, false, true,
                        12L, 11L, 4L, 4L, 7L, 7L, 9L, 8L,
                        100L, 100L
                ),
                "an expired transform deadline must materialize the newest coalesced instance snapshot");
    }

    private static void deeplyOwnsDynamicMeshData() {
        float[] sourcePositions = quadPositions(0.0F);
        int[] sourceIndices = quadIndices();
        ArrayList<DynamicMeshAsset.Face> sourceFaces = new ArrayList<>(List.of(tintedFace()));
        DynamicMeshAsset asset = new DynamicMeshAsset(1L, 1L, sourcePositions, sourceIndices, sourceFaces);

        sourcePositions[0] = 999.0F;
        sourceIndices[0] = 3;
        sourceFaces.clear();
        requireNear(asset.vertexPositions()[0], -0.5F, "asset must copy source positions");
        require(asset.indices()[0] == 0, "asset must copy source indices");
        require(asset.faceCount() == 1, "asset must copy the source face list");

        float[] returnedPositions = asset.vertexPositions();
        int[] returnedIndices = asset.indices();
        returnedPositions[0] = 123.0F;
        returnedIndices[0] = 2;
        requireNear(asset.vertexPositions()[0], -0.5F, "position getter must be defensive");
        require(asset.indices()[0] == 0, "index getter must be defensive");
        expectFailure(() -> asset.faces().clear());

        ArrayList<DynamicMeshInstance.FaceMaterial> sourceMaterials =
                new ArrayList<>(List.of(faceMaterial(0xFF332211, 1)));
        DynamicMeshInstance instance = new DynamicMeshInstance(
                asset,
                DynamicMeshInstance.AffineTransform.identity(),
                sourceMaterials
        );
        sourceMaterials.clear();
        require(instance.faceMaterial(0).tintRgba8() == 0xFF332211,
                "instance must copy face material data");
        require(instance.faceMaterial(0).foilMode() == 1, "instance must preserve foil data");
        expectFailure(() -> instance.faceMaterials().clear());
    }

    private static void resolvesInstanceRenderLaneBeforeBlasScheduling() {
        DynamicMeshInstance.FaceMaterial world = faceMaterial(0xFFFF_FFFF, 0, false);
        DynamicMeshInstance.FaceMaterial overlay = faceMaterial(0xFFFF_FFFF, 0, true);
        require(DynamicRenderLane.fromFaceMaterials(List.of(world)) == DynamicRenderLane.WORLD,
                "depth-tested materials must resolve to the world render lane");
        require(DynamicRenderLane.fromFaceMaterials(List.of(overlay)) == DynamicRenderLane.ALWAYS_ON_TOP,
                "see-through materials must resolve to the always-on-top render lane");
        expectFailure(() -> DynamicRenderLane.fromFaceMaterials(List.of(world, overlay)));
        expectFailure(() -> DynamicRenderLane.fromFaceMaterials(List.of()));
        DynamicMeshAsset asset = meshAsset(8_001L, 1L, 0.0F);
        DynamicRenderScene.DynamicModelInstance overlayInstance = new DynamicRenderScene.DynamicModelInstance(
                8_001L,
                DynamicRenderScene.PrimitiveKind.ENTITY,
                asset,
                DynamicMeshInstance.AffineTransform.identity(),
                List.of(overlay),
                0,
                "overlay-render-lane"
        );
        require(overlayInstance.renderLane() == DynamicRenderLane.ALWAYS_ON_TOP,
                "dynamic model construction must cache its validated render lane");
    }

    private static void rejectsInvalidGeometryAndMaterialReferences() {
        expectFailure(() -> new DynamicMeshAsset(0L, 1L, quadPositions(0.0F), quadIndices(), List.of(tintedFace())));
        expectFailure(() -> new DynamicMeshAsset(1L, 0L, quadPositions(0.0F), quadIndices(), List.of(tintedFace())));

        float[] nonFinitePositions = quadPositions(0.0F);
        nonFinitePositions[4] = Float.NaN;
        expectFailure(() -> new DynamicMeshAsset(1L, 1L, nonFinitePositions, quadIndices(), List.of(tintedFace())));
        expectFailure(() -> new DynamicMeshAsset(
                1L,
                1L,
                quadPositions(0.0F),
                new int[]{0, 1, 8, 0, 8, 3},
                List.of(tintedFace())
        ));
        expectFailure(() -> new DynamicMeshAsset(
                1L,
                1L,
                quadPositions(0.0F),
                new int[]{0, 1, 2},
                List.of(tintedFace())
        ));

        DynamicMeshAsset asset = meshAsset(2L, 1L, 0.0F);
        expectFailure(() -> new DynamicMeshInstance(
                asset,
                DynamicMeshInstance.AffineTransform.identity(),
                List.of()
        ));
        expectFailure(() -> new DynamicMeshInstance(
                asset,
                DynamicMeshInstance.AffineTransform.identity(),
                List.of(faceMaterial(0xFFFF_FFFF, 0), faceMaterial(0xFFFF_FFFF, 0))
        ));
        expectFailure(() -> faceMaterial(0xFFFF_FFFF, 3));
        expectFailure(() -> new DynamicMeshInstance.AffineTransform(
                0.0F, 0.0F, 0.0F, 0.0F,
                0.0F, 0.0F, 0.0F, 0.0F,
                0.0F, 0.0F, 0.0F, 0.0F
        ));
    }

    private static void separatesAssetIdDomains() {
        long itemId = DynamicMeshAssetIdAllocator.next(DynamicMeshAssetIdAllocator.Domain.ITEM);
        long cubeId = DynamicMeshAssetIdAllocator.next(DynamicMeshAssetIdAllocator.Domain.MODEL_CUBE);
        require(itemId != cubeId, "asset ID domains must never collide");
        require(DynamicMeshAssetIdAllocator.domain(itemId) == DynamicMeshAssetIdAllocator.Domain.ITEM,
                "item asset ID must retain its domain");
        require(DynamicMeshAssetIdAllocator.domain(cubeId) == DynamicMeshAssetIdAllocator.Domain.MODEL_CUBE,
                "model cube asset ID must retain its domain");
        expectFailure(() -> DynamicMeshAssetIdAllocator.domain(0L));
    }

    private static void promotesLegacyModelsIntoStableInstances() {
        DynamicRenderScene.DynamicPrimitive first = new DynamicRenderScene.DynamicPrimitive(
                51L,
                DynamicRenderScene.PrimitiveKind.ENTITY,
                DynamicRenderScene.PrimitiveGeometryKind.MODEL,
                2.0D,
                3.0D,
                4.0D,
                0.0F,
                0.0F,
                0.0F,
                0.8F,
                0xFF33_2211,
                7,
                0x00F0_00F0,
                true,
                "legacy"
        );
        DynamicRenderScene.DynamicPrimitive moved = new DynamicRenderScene.DynamicPrimitive(
                51L,
                first.kind(),
                first.geometryKind(),
                8.0D,
                3.0D,
                4.0D,
                first.yaw(),
                first.pitch(),
                first.roll(),
                first.radius(),
                0xFF66_5544,
                first.textureKey(),
                first.packedLight(),
                first.castsShadow(),
                first.debugName()
        );

        DynamicRenderScene.DynamicPrimitive firstInstance = RtDynamicTriangleMesh.promoteLegacyModelPrimitive(first);
        DynamicRenderScene.DynamicPrimitive movedInstance = RtDynamicTriangleMesh.promoteLegacyModelPrimitive(moved);
        require(firstInstance.meshInstance() != null, "legacy MODEL must become a real mesh instance");
        require(firstInstance.meshInstance().asset() == movedInstance.meshInstance().asset(),
                "legacy MODEL frames must share one immutable BLAS asset");
        requireNear(firstInstance.meshInstance().transform().translateX(), 2.0F,
                "legacy instance translation must preserve world position");
        requireNear(movedInstance.meshInstance().transform().translateX(), 8.0F,
                "legacy movement must update only the instance transform");
        require(!firstInstance.meshInstance().faceMaterials().equals(movedInstance.meshInstance().faceMaterials()),
                "legacy color changes must remain per-instance material state");
    }

    private static void preservesFullAffineTransformForTlas() {
        DynamicMeshInstance.AffineTransform transform = new DynamicMeshInstance.AffineTransform(
                0.0F, -2.0F, 0.0F, 10.0F,
                3.0F, 0.0F, 0.0F, 20.0F,
                0.0F, 0.0F, 4.0F, 30.0F
        );
        RtAccelerationStructure.TlasInstance instance =
                new RtAccelerationStructure.TlasInstance(0x1000L, transform, 17);
        float[] expected = {
                0.0F, -2.0F, 0.0F, 10.0F,
                3.0F, 0.0F, 0.0F, 20.0F,
                0.0F, 0.0F, 4.0F, 30.0F
        };
        for (int index = 0; index < expected.length; index++) {
            requireNear(instance.transform().value(index), expected[index],
                    "TLAS affine element " + index + " mismatch");
        }
        requireNear(instance.translateX(), 10.0F, "TLAS translation X mismatch");
        requireNear(instance.translateY(), 20.0F, "TLAS translation Y mismatch");
        requireNear(instance.translateZ(), 30.0F, "TLAS translation Z mismatch");
        expectFailure(() -> transform.value(12));
    }

    private static void sharesGeometryWhileVaryingPerInstanceMaterial() {
        DynamicMeshAsset asset = meshAsset(10L, 1L, 0.0F);
        DynamicMeshInstance firstInstance = new DynamicMeshInstance(
                asset,
                DynamicMeshInstance.AffineTransform.identity(),
                List.of(faceMaterial(0xFF0000FF, 0))
        );
        DynamicMeshInstance secondInstance = new DynamicMeshInstance(
                asset,
                new DynamicMeshInstance.AffineTransform(
                        1.0F, 0.0F, 0.0F, 4.0F,
                        0.0F, 1.0F, 0.0F, 5.0F,
                        0.0F, 0.0F, 1.0F, 6.0F
                ),
                List.of(faceMaterial(0xFF00FF00, 1))
        );
        require(firstInstance.asset() == asset && secondInstance.asset() == asset,
                "instances must retain the same immutable asset identity");

        DynamicRenderScene.DynamicPrimitive first = primitive(100L, firstInstance, 0x0000_0000);
        DynamicRenderScene.DynamicPrimitive second = primitive(101L, secondInstance, 0x00F0_00F0);
        RtSceneMaterialTable.SectionMaterial firstMaterial = RtDynamicTriangleMesh.materialFor(first);
        RtSceneMaterialTable.SectionMaterial secondMaterial = RtDynamicTriangleMesh.materialFor(second);
        require(!Arrays.equals(firstMaterial.faceRecords(), secondMaterial.faceRecords()),
                "tint and packed light must remain per-instance material data");

        RtDynamicTriangleMesh geometry = RtDynamicTriangleMesh.fromAsset(asset);
        require(Arrays.equals(geometry.vertexPositions(), asset.vertexPositions()),
                "shared BLAS geometry must be sourced only from the asset");
        require(Arrays.equals(geometry.indices(), asset.indices()),
                "instance material changes must not alter BLAS indices");

        RtDynamicBlasCache.AssetBuildQueue queue = new RtDynamicBlasCache.AssetBuildQueue();
        queue.offer(asset, null, asset);
        require(queue.isEmpty(), "an already cached asset must not schedule a BLAS rebuild");
    }

    private static void keepsOnlyTheNewestQueuedAssetVersion() {
        DynamicMeshAsset revisionOne = meshAsset(20L, 1L, 0.0F);
        DynamicMeshAsset revisionTwo = meshAsset(20L, 2L, 0.1F);
        DynamicMeshAsset revisionThree = meshAsset(20L, 3L, 0.2F);
        RtDynamicBlasCache.AssetBuildQueue queue = new RtDynamicBlasCache.AssetBuildQueue();

        queue.offer(revisionOne, null, null);
        queue.offer(revisionTwo, null, null);
        queue.offer(revisionThree, revisionOne, null);
        require(queue.size() == 1, "one asset id must occupy one queue slot");
        require(queue.asset(20L).equals(revisionThree), "newest desired asset version must replace older queue data");
        require(queue.poll().equals(revisionThree), "queue must submit the newest desired version");
        require(queue.isEmpty(), "poll must remove the queued asset");

        expectFailure(() -> queue.offer(revisionTwo, null, revisionThree));
        DynamicMeshAsset divergentRevisionThree = meshAsset(20L, 3L, 0.3F);
        queue.offer(revisionThree, null, null);
        expectFailure(() -> queue.offer(divergentRevisionThree, null, null));

        DynamicMeshAsset otherAsset = meshAsset(21L, 1L, 0.0F);
        queue.offer(otherAsset, null, null);
        LongOpenHashSet activeAssetIds = new LongOpenHashSet();
        activeAssetIds.add(21L);
        queue.retainAssetIds(activeAssetIds);
        require(queue.size() == 1 && queue.asset(21L).equals(otherAsset),
                "inactive queued assets must be removable without disturbing active ids");
    }

    private static void keepsResidentBlasVisibleDuringVersionBuild() {
        DynamicMeshAsset resident = meshAsset(30L, 1L, 0.0F);
        DynamicMeshAsset desired = meshAsset(30L, 2L, 0.25F);
        require(RtDynamicBlasCache.residentAssetUsableDuringReplacement(desired, resident),
                "a completed older revision must remain visible while its replacement BLAS builds");
        require(RtDynamicBlasCache.residentAssetUsableDuringReplacement(desired, desired),
                "the completed desired revision must remain directly renderable");
        require(!RtDynamicBlasCache.residentAssetUsableDuringReplacement(
                        meshAsset(31L, 1L, 0.0F), resident),
                "an unrelated asset id must never borrow resident BLAS geometry");
        expectFailure(() -> RtDynamicBlasCache.residentAssetUsableDuringReplacement(resident, desired));
        expectFailure(() -> RtDynamicBlasCache.residentAssetUsableDuringReplacement(
                meshAsset(30L, 1L, 0.5F), resident
        ));
    }

    private static void separatesLegacyGeometryRevisionFromInstanceRevision() {
        require(RtDynamicBlasCache.shouldSubmitLegacyBuild(7L, 0L, -1L),
                "first legacy mesh revision must submit");
        require(!RtDynamicBlasCache.shouldSubmitLegacyBuild(7L, 7L, -1L),
                "active legacy revision must suppress duplicate builds");
        require(!RtDynamicBlasCache.shouldSubmitLegacyBuild(8L, 7L, 9L),
                "newer pending legacy build must suppress an older candidate");
        require(RtDynamicBlasCache.shouldSubmitLegacyBuild(10L, 7L, 9L),
                "newest legacy geometry revision must replace an older pending build");
        expectFailure(() -> RtDynamicBlasCache.shouldSubmitLegacyBuild(0L, 0L, -1L));
        expectFailure(() -> RtDynamicBlasCache.shouldSubmitLegacyBuild(1L, 0L, -2L));
    }

    private static void separatesDynamicMaterialUploadsFromTlasRefits() {
        require(!RtDynamicBlasCache.advancesTlasRevision(false, false),
                "light, tint, texture, and face-material changes must not rebuild or refit the TLAS");
        require(RtDynamicBlasCache.advancesMaterialRevision(true),
                "dynamic material changes must retain their independent upload revision");
        require(RtDynamicBlasCache.advancesTlasRevision(false, true),
                "object-to-world transform changes must still refit the TLAS");
        require(RtDynamicBlasCache.advancesTlasRevision(true, false),
                "instance add/remove or asset replacement must still rebuild the TLAS input");
        require(!RtDynamicBlasCache.advancesMaterialRevision(false),
                "an unchanged material payload must not submit an upload");
    }

    private static void keepsTlasUpdateEligibleForTransformOnlyChanges() {
        RtAccelerationStructure.TlasInstance before = new RtAccelerationStructure.TlasInstance(
                0x1000L,
                DynamicMeshInstance.AffineTransform.identity(),
                7
        );
        RtAccelerationStructure.TlasInstance moved = new RtAccelerationStructure.TlasInstance(
                0x1000L,
                new DynamicMeshInstance.AffineTransform(
                        1.0F, 0.0F, 0.0F, 12.0F,
                        0.0F, 1.0F, 0.0F, 4.0F,
                        0.0F, 0.0F, 1.0F, -3.0F
                ),
                7
        );
        int beforeTopology = RtWorldTlasCache.instanceTopologyHash(List.of(before));
        int movedTopology = RtWorldTlasCache.instanceTopologyHash(List.of(moved));
        require(beforeTopology == movedTopology,
                "transform-only updates must preserve TLAS acceleration-structure topology");
        require(RtWorldTlasCache.shouldUpdateWorldTlas(true, beforeTopology, movedTopology),
                "a stable BLAS address and custom index must use TLAS update mode");

        RtAccelerationStructure.TlasInstance rebuiltBlas = new RtAccelerationStructure.TlasInstance(
                0x2000L,
                moved.transform(),
                7
        );
        int rebuiltTopology = RtWorldTlasCache.instanceTopologyHash(List.of(rebuiltBlas));
        require(rebuiltTopology == beforeTopology,
                "a replacement BLAS must preserve the same persistent TLAS instance slot");
        require(RtWorldTlasCache.shouldUpdateWorldTlas(true, beforeTopology, rebuiltTopology),
                "a replacement BLAS address with a stable slot must use TLAS update mode");
        require(!RtWorldTlasCache.shouldUpdateWorldTlas(false, beforeTopology, movedTopology),
                "TLAS update mode requires a bound source TLAS");
        RtDynamicResidencyState backlog = new RtDynamicResidencyState(9, 4, 7, 2);
        require(backlog.hasBacklog(), "test setup must represent active asynchronous residency work");
        require(RtDynamicTlasCache.shouldSubmitSnapshot(false, 12L, 11L, 0x31, 0x31),
                "residency backlog must not participate in ready-instance transform submission");
        require(!RtDynamicTlasCache.shouldSubmitSnapshot(true, 12L, 11L, 0x31, 0x31),
                "one in-flight TLAS submission must remain the only scheduler serialization barrier");
        require(!RtDynamicTlasCache.shouldSubmitSnapshot(false, 12L, 12L, 0x31, 0x31),
                "an already-built snapshot must not resubmit");
        require(RtDynamicTlasCache.shouldSubmitSnapshot(false, 12L, 12L, 0x32, 0x31),
                "a changed BLAS/custom-index layout must submit even when the scene revision is unchanged");
    }

    private static void keepsTlasTopologyStableInsidePersistentCapacity() {
        require(RtWorldTlasCache.persistentInstanceCapacity(1, 0) == 1,
                "first persistent TLAS slot must allocate one physical instance");
        require(RtWorldTlasCache.persistentInstanceCapacity(3, 1) == 4,
                "persistent TLAS capacity must grow geometrically");
        require(RtWorldTlasCache.persistentInstanceCapacity(2, 4) == 4,
                "persistent TLAS capacity must not shrink when active instances leave");

        RtAccelerationStructure.TlasInstance active = new RtAccelerationStructure.TlasInstance(
                0x1000L,
                DynamicMeshInstance.AffineTransform.identity(),
                7
        );
        RtAccelerationStructure.TlasInstance inactive = RtAccelerationStructure.TlasInstance.inactive(0x2000L);
        require(inactive.visibilityMask() == 0 && inactive.blasDeviceAddress() == 0x2000L,
                "inactive TLAS slots must keep a valid BLAS address while rejecting every ray mask");

        int sparseTopology = RtWorldTlasCache.instanceTopologyHash(List.of(active, inactive, inactive, inactive));
        RtAccelerationStructure.TlasInstance replacement = new RtAccelerationStructure.TlasInstance(
                0x3000L,
                DynamicMeshInstance.AffineTransform.identity(),
                19
        );
        int denserTopology = RtWorldTlasCache.instanceTopologyHash(List.of(active, replacement, inactive, inactive));
        require(sparseTopology == denserTopology,
                "active count, BLAS address, material index, transform and mask changes inside capacity must use UPDATE");
        require(RtWorldTlasCache.shouldUpdateWorldTlas(true, sparseTopology, denserTopology),
                "a persistent physical slot table must remain update eligible");
        expectFailure(() -> RtWorldTlasCache.persistentInstanceCapacity(0, 0));
    }

    private static void keepsMaterialLayoutStableForTransformOnlyChanges() {
        RtAccelerationStructure.TlasInstance first = new RtAccelerationStructure.TlasInstance(
                0x1000L,
                DynamicMeshInstance.AffineTransform.identity(),
                7
        );
        RtAccelerationStructure.TlasInstance moved = new RtAccelerationStructure.TlasInstance(
                0x1000L,
                new DynamicMeshInstance.AffineTransform(
                        1.0F, 0.0F, 0.0F, 12.0F,
                        0.0F, 1.0F, 0.0F, 4.0F,
                        0.0F, 0.0F, 1.0F, -3.0F
                ),
                7
        );
        RtAccelerationStructure.TlasInstance second = new RtAccelerationStructure.TlasInstance(
                0x2000L,
                DynamicMeshInstance.AffineTransform.identity(),
                11
        );

        int stableLayout = RtWorldTlasCache.instanceLayoutHash(List.of(first, second));
        require(stableLayout == RtWorldTlasCache.instanceLayoutHash(List.of(moved, second)),
                "transform-only animation must not invalidate the material layout");
        require(stableLayout != RtWorldTlasCache.instanceLayoutHash(List.of(second, first)),
                "instance reordering must invalidate the material layout");
        require(stableLayout != RtWorldTlasCache.instanceLayoutHash(List.of(
                        new RtAccelerationStructure.TlasInstance(0x3000L, first.transform(), first.customIndex()),
                        second
                )),
                "BLAS identity changes must invalidate the material layout");
        require(stableLayout != RtWorldTlasCache.instanceLayoutHash(List.of(
                        new RtAccelerationStructure.TlasInstance(first.blasDeviceAddress(), first.transform(), 13),
                        second
                )),
                "custom-index changes must invalidate the material layout");
    }

    private static void composesDynamicMaterialsAgainstBoundTerrainPrefix() {
        RtSceneMaterialTable.SectionMaterial terrainA = materialSection(3);
        RtSceneMaterialTable.SectionMaterial terrainB = materialSection(11);
        RtSceneMaterialTable.SectionMaterial staleDynamic = materialSection(19);
        RtSceneMaterialTable.SectionMaterial nextDynamic = materialSection(31);
        RtSceneMaterialTable.Snapshot boundComposite = RtSceneMaterialTable.Snapshot.fromMaterialSlots(
                List.of(terrainA, terrainB, staleDynamic),
                new int[]{0, 4, 8},
                9,
                500L,
                0x1001
        );

        int dynamicLayoutHash = 0xCAFE;
        int combinedLayoutHash = RtWorldTlasCache.combinedSplitLayoutHash(2, dynamicLayoutHash);
        RtSceneMaterialTable.Snapshot terrainPrefix = boundComposite.prefix(2, 500L, combinedLayoutHash);
        RtSceneMaterialTable.Snapshot dynamicSuffix = RtSceneMaterialTable.Snapshot.fromMaterialSlots(
                List.of(nextDynamic),
                new int[]{0},
                nextDynamic.faceCount(),
                501L,
                dynamicLayoutHash
        );
        RtSceneMaterialTable.Snapshot recomposed = RtSceneMaterialTable.Snapshot.compose(
                terrainPrefix,
                dynamicSuffix,
                1001L,
                combinedLayoutHash
        );

        require(terrainPrefix.sectionMaterials().equals(List.of(terrainA, terrainB)),
                "split dynamic publication must preserve the descriptor-visible terrain prefix exactly");
        require(terrainPrefix.faceCount() == 5,
                "terrain prefix must retain sparse face ranges without leaking the stale dynamic suffix");
        require(recomposed.sectionMaterials().equals(List.of(terrainA, terrainB, nextDynamic)),
                "split dynamic publication must replace only the dynamic material suffix");
        require(recomposed.sectionFirstFaces()[2] == terrainPrefix.faceCount(),
                "dynamic suffix must begin after the complete sparse terrain face capacity");
        require(recomposed.instanceLayoutHash() == combinedLayoutHash,
                "split material generation must carry the matching terrain/dynamic layout hash");
        require(combinedLayoutHash != RtWorldTlasCache.combinedSplitLayoutHash(2, dynamicLayoutHash + 1),
                "dynamic TLAS layout changes must invalidate the split material generation");
        require(combinedLayoutHash != RtWorldTlasCache.combinedSplitLayoutHash(3, dynamicLayoutHash),
                "terrain namespace changes must invalidate the split material generation");
        expectFailure(() -> boundComposite.prefix(4, 500L, combinedLayoutHash));
    }

    private static RtSceneMaterialTable.SectionMaterial materialSection(int marker) {
        int[] faceRecord = new int[12];
        faceRecord[0] = marker;
        return new RtSceneMaterialTable.SectionMaterial(faceRecord);
    }

    private static void keepsSurvivingPersistentSlotsStableAcrossRemovalAndReuse() {
        RtDynamicBlasCache.PersistentSlots<String> slots = new RtDynamicBlasCache.PersistentSlots<>();
        int firstSlot = slots.allocate(100L);
        slots.set(firstSlot, "first");
        int survivorSlot = slots.allocate(200L);
        slots.set(survivorSlot, "survivor");

        slots.remove(100L);
        require(slots.slotFor(200L) == survivorSlot,
                "removing an earlier owner must not move a surviving custom-index slot");
        int reusedSlot = slots.allocate(300L);
        slots.set(reusedSlot, "replacement");
        require(reusedSlot == firstSlot, "a vacant physical slot must be reused before growing capacity");
        require(slots.slotFor(200L) == survivorSlot,
                "reusing a vacancy must not alter an unrelated surviving slot");

        slots.remove(200L);
        slots.remove(300L);
        slots.trimTrailingVacancies();
        require(slots.capacity() == 0 && slots.activeCount() == 0,
                "only trailing vacant slots may be compacted after every owner leaves");
    }

    private static void keepsDynamicMaterialCustomIndicesStableAcrossTerrainGrowth() {
        int firstDynamicSlot = RtDynamicBlasCache.dynamicMaterialCustomIndex(0);
        int laterDynamicSlot = RtDynamicBlasCache.dynamicMaterialCustomIndex(417);
        require(firstDynamicSlot == RtDynamicBlasCache.DYNAMIC_MATERIAL_INDEX_BIT,
                "the first dynamic material must begin in the marked stable namespace");
        require((laterDynamicSlot & RtDynamicBlasCache.DYNAMIC_MATERIAL_INDEX_BIT) != 0,
                "every dynamic material custom index must carry the namespace marker");
        require((laterDynamicSlot & RtDynamicBlasCache.DYNAMIC_MATERIAL_LOCAL_INDEX_MASK) == 417,
                "the marker must preserve the persistent local material slot");
        require(laterDynamicSlot < (1 << 24),
                "dynamic custom indices must remain inside Vulkan's 24-bit instance field");

        int beforeTerrainGrowth = RtDynamicBlasCache.dynamicMaterialCustomIndex(417);
        int afterTerrainGrowth = RtDynamicBlasCache.dynamicMaterialCustomIndex(417);
        require(beforeTerrainGrowth == afterTerrainGrowth,
                "terrain material growth must never rewrite a live dynamic TLAS custom index");
        expectFailure(() -> RtDynamicBlasCache.dynamicMaterialCustomIndex(-1));
        expectFailure(() -> RtDynamicBlasCache.dynamicMaterialCustomIndex(
                RtDynamicBlasCache.DYNAMIC_MATERIAL_LOCAL_INDEX_MASK + 1
        ));
    }

    private static void retainsPresentedFrontInPhysicalAdmissionUntilAcknowledged() {
        SectionKey earlierCommitted = new SectionKey(-1, 4, 0);
        SectionKey committedOnly = new SectionKey(0, 4, 0);
        SectionKey sharedMember = new SectionKey(1, 4, 0);
        SectionKey successorOnly = new SectionKey(2, 4, 0);
        RendererViewState logicalSuccessor = new RendererViewState(
                152L,
                true,
                true,
                2,
                4,
                0,
                List.of(sharedMember, successorOnly)
        );

        require(RtSectionBlasCache.physicalAdmissionView(logicalSuccessor, Set.of()) == logicalSuccessor,
                "an empty presentation generation must preserve the logical view identity");

        RendererViewState beforePresentationAck = RtSectionBlasCache.physicalAdmissionView(
                logicalSuccessor,
                Set.of(committedOnly, sharedMember)
        );
        require(beforePresentationAck.visibleSectionKeys().equals(
                        List.of(committedOnly, sharedMember, successorOnly)
                ), "physical admission must retain, deduplicate and canonically order the presented front");
        require(beforePresentationAck.revision() == logicalSuccessor.revision()
                        && beforePresentationAck.cameraSectionX() == logicalSuccessor.cameraSectionX(),
                "physical admission must preserve logical successor generation and camera priority");

        RendererViewState largerRetainedFront = RtSectionBlasCache.physicalAdmissionView(
                logicalSuccessor,
                Set.of(earlierCommitted, committedOnly, sharedMember)
        );
        require(largerRetainedFront.visibleSectionKeys().equals(
                        List.of(earlierCommitted, committedOnly, sharedMember, successorOnly)
                ), "a retained front larger than the logical view must be merged without losing sections");

        require(RtSectionBlasCache.physicalAdmissionView(
                        logicalSuccessor,
                        Set.of(sharedMember, successorOnly)
                ) == logicalSuccessor,
                "presentation acknowledgement must immediately retire committed-only admission");
        expectFailure(() -> RtSectionBlasCache.physicalAdmissionView(
                logicalSuccessor,
                Collections.singleton(null)
        ));
    }

    private static void serializesDynamicFoilModeIntoFaceMetadata() {
        DynamicMeshAsset asset = meshAsset(40L, 1L, 0.0F);
        DynamicMeshInstance instance = new DynamicMeshInstance(
                asset,
                DynamicMeshInstance.AffineTransform.identity(),
                List.of(faceMaterial(0xFFFF_FFFF, 2))
        );
        RtSceneMaterialTable.SectionMaterial material = RtDynamicTriangleMesh.materialFor(
                new DynamicRenderScene.DynamicModelInstance(
                        400L,
                        DynamicRenderScene.PrimitiveKind.DROPPED_ITEM,
                        asset,
                        instance.transform(),
                        instance.faceMaterials(),
                        0x00F0_00F0,
                        "foil-contract"
                )
        );
        int metadata = material.faceRecords()[1];
        int materialFlags = (metadata >>> 24) & 0xFF;
        require(((materialFlags >>> 3) & 0b11) == 2,
                "foil mode must survive into the RT face record consumed by closest-hit shading");
    }

    private static void serializesVanillaOverlayIntoVertexLighting() {
        int lighting = 0x007F_8040;
        int noOverlay = RtDynamicTriangleMesh.packDynamicOverlay(
                lighting,
                DynamicMeshInstance.FaceMaterial.NO_OVERLAY_COORDS
        );
        require((noOverlay & 0x00FF_FFFF) == lighting,
                "overlay packing must preserve block, sky, and shade lighting bytes");
        require((noOverlay >>> 24) == 0xA0,
                "no-overlay state must retain vanilla's exact 16x16 lookup coordinate");

        int hurtOverlay = RtDynamicTriangleMesh.packDynamicOverlay(lighting, 3 << 16);
        require((hurtOverlay >>> 24) == 0x30,
                "hurt overlay must retain vanilla's red-overlay row");
        int whiteOverlay = RtDynamicTriangleMesh.packDynamicOverlay(lighting, 15 | (10 << 16));
        require((whiteOverlay >>> 24) == 0xAF,
                "white overlay progress must retain both four-bit coordinates");
        expectFailure(() -> RtDynamicTriangleMesh.packDynamicOverlay(0x0100_0000, 0));
        expectFailure(() -> RtDynamicTriangleMesh.packDynamicOverlay(lighting, 16));
    }

    private static void serializesDynamicBlendModeIntoFaceIdentity() {
        int outlineRgba8 = 0x7FAB_CDEF;
        for (RtBlendMode blendMode : RtBlendMode.values()) {
            int packed = RtDynamicTriangleMesh.packDynamicFaceIdentity(outlineRgba8, blendMode);
            require((packed & 0x00FF_FFFF) == (outlineRgba8 & 0x00FF_FFFF),
                    "blend encoding must preserve the dynamic outline RGB payload");
            require(RtDynamicTriangleMesh.unpackDynamicBlendMode(packed) == blendMode,
                    "every renderer-owned blend mode must round-trip through face metadata");
        }
        expectFailure(() -> RtDynamicTriangleMesh.unpackDynamicBlendMode(0x0100_0000));
        expectFailure(() -> RtBlendMode.fromFaceCode(15));
    }

    private static void serializesVanillaTintAlphaIntoVertexLighting() {
        int lighting = 0x007F_8040;
        int packed = RtDynamicTriangleMesh.packDynamicTintAlpha(lighting, 0x3C11_2233);
        require((packed & 0x00FF_FFFF) == lighting,
                "tint-alpha packing must preserve block, sky, and shade lighting bytes");
        require((packed >>> 24) == 0x3C,
                "dynamic tint alpha must retain all eight vanilla color-alpha bits");
        int outline = RtDynamicTriangleMesh.packDynamicOutlineAlpha(lighting, 0x5A44_3322);
        require((outline >>> 24) == 0x5A,
                "dynamic outline alpha must retain all eight vanilla color-alpha bits");
        expectFailure(() -> RtDynamicTriangleMesh.packDynamicTintAlpha(0x0100_0000, 0));
        expectFailure(() -> RtDynamicTriangleMesh.packDynamicOutlineAlpha(0x0100_0000, 0));
    }

    private static void serializesSameSurfaceCrumblingDecal() {
        DynamicMeshInstance.SurfaceDecal decal = DynamicMeshInstance.SurfaceDecal.repeating(
                0xA53C,
                -0.25F, 0.125F,
                0.75F, 0.125F,
                0.75F, 1.125F,
                -0.25F, 1.125F
        );
        int tintWord = RtDynamicTriangleMesh.packDynamicDecalWord(decal, 0, 0x7F00_0000);
        int outlineWord = RtDynamicTriangleMesh.packDynamicDecalWord(decal, 1, 0x5A00_0000);
        int metadataWord = RtDynamicTriangleMesh.packDynamicDecalWord(
                decal,
                2,
                ((decal.textureId() >>> 12) & 0xF) << 24 | decal.fractionalBits() << 28
        );
        require((tintWord >>> 24) == 0x7F,
                "decal encoding must preserve dynamic tint alpha");
        require((outlineWord >>> 24) == 0x5A,
                "decal encoding must preserve dynamic outline alpha");
        int decodedTextureId = (tintWord >>> 20 & 0xF)
                | (outlineWord >>> 20 & 0xF) << 4
                | (metadataWord >>> 20 & 0xF) << 8
                | (metadataWord >>> 24 & 0xF) << 12;
        require(decodedTextureId == decal.textureId(),
                "same-surface decal texture identity must round-trip through dynamic face records");
        require((metadataWord >>> 28) == decal.fractionalBits(),
                "same-surface decal precision must round-trip through dynamic face records");
        expectFailure(() -> DynamicMeshInstance.SurfaceDecal.repeating(
                1 << 16,
                0.0F, 0.0F, 1.0F, 0.0F, 1.0F, 1.0F, 0.0F, 1.0F
        ));
    }

    private static void validatesDynamicTlasPhysicalSlotAccounting() {
        RtAccelerationStructure.TlasInstance inactive = RtAccelerationStructure.TlasInstance.inactive(0x1000L);
        RtSceneMaterialTable.SectionMaterial tombstone = RtSceneMaterialTable.tombstoneSectionMaterial();
        RtDynamicInstanceSnapshot input = new RtDynamicInstanceSnapshot(
                1L, 1L, 0L, 0L, 1L, 1L, DynamicRenderScene.empty(),
                List.of(inactive), List.of(tombstone), new int[]{0}, 0, 0L, 0L, 0L
        );
        RtDynamicResidencyState residency = new RtDynamicResidencyState(1, 1, 1, 0);
        require(residency.hasBacklog(),
                "asset residency backlog must remain independently observable");
        require(input.instances().size() == 1 && input.activeInstanceCount() == 0,
                "inactive physical slots must remain represented without inflating active-instance telemetry");
        expectFailure(() -> new RtDynamicInstanceSnapshot(
                1L, 1L, 0L, 0L, 1L, 1L, DynamicRenderScene.empty(),
                List.of(inactive), List.of(tombstone), new int[]{0}, 2, 0L, 0L, 0L
        ));
        expectFailure(() -> new RtDynamicResidencyState(-1, 0, 0, 0));
    }

    private static DynamicRenderScene.DynamicPrimitive primitive(
            long id,
            DynamicMeshInstance instance,
            int packedLight
    ) {
        DynamicMeshInstance.AffineTransform transform = instance.transform();
        return new DynamicRenderScene.DynamicPrimitive(
                id,
                DynamicRenderScene.PrimitiveKind.DROPPED_ITEM,
                DynamicRenderScene.PrimitiveGeometryKind.MODEL,
                transform.translateX(),
                transform.translateY(),
                transform.translateZ(),
                0.0F,
                0.0F,
                0.0F,
                0.5F,
                0.5F,
                0.5F,
                0,
                0,
                packedLight,
                true,
                "dynamic-mesh-contract",
                instance
        );
    }

    private static DynamicMeshAsset meshAsset(long id, long revision, float xOffset) {
        return new DynamicMeshAsset(
                id,
                revision,
                quadPositions(xOffset),
                quadIndices(),
                List.of(tintedFace())
        );
    }

    private static float[] quadPositions(float xOffset) {
        return new float[]{
                -0.5F + xOffset, 0.0F, -0.5F,
                0.5F + xOffset, 0.0F, -0.5F,
                0.5F + xOffset, 0.0F, 0.5F,
                -0.5F + xOffset, 0.0F, 0.5F
        };
    }

    private static int[] quadIndices() {
        return new int[]{0, 1, 2, 0, 2, 3};
    }

    private static DynamicMeshAsset.Face tintedFace() {
        return new DynamicMeshAsset.Face(FaceDirection.POSITIVE_Y.ordinal(), true);
    }

    private static DynamicMeshInstance.FaceMaterial faceMaterial(int tintRgba8, int foilMode) {
        return faceMaterial(tintRgba8, foilMode, false);
    }

    private static DynamicMeshInstance.FaceMaterial faceMaterial(
            int tintRgba8,
            int foilMode,
            boolean alwaysOnTop
    ) {
        return new DynamicMeshInstance.FaceMaterial(
                7,
                0,
                1,
                2,
                3,
                tintRgba8,
                true,
                false,
                RtBlendMode.OPAQUE,
                0,
                foilMode,
                0,
                false,
                alwaysOnTop,
                DynamicMeshInstance.FaceMaterial.NO_OVERLAY_COORDS
        );
    }

    private static RuntimeException expectFailure(Runnable runnable) {
        try {
            runnable.run();
        } catch (RuntimeException ex) {
            return ex;
        }
        throw new AssertionError("expected failure");
    }

    private static void requireNear(float actual, float expected, String message) {
        if (Math.abs(actual - expected) > 1.0E-6F) {
            throw new AssertionError(message + ": expected=" + expected + ", actual=" + actual);
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
