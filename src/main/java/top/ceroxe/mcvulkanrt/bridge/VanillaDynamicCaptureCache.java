package top.ceroxe.mcvulkanrt.bridge;

import net.minecraft.client.model.Model;
import top.ceroxe.mcvulkanrt.bridge.material.VanillaMaterialPass;
import top.ceroxe.mcvulkanrt.renderer.DynamicMeshAsset;
import top.ceroxe.mcvulkanrt.renderer.DynamicMeshAssetIdAllocator;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;

/**
 * Owns world-lifetime stable identities used by vanilla dynamic capture.
 *
 * <p>Submit sessions are frame-local, but their stable model slots and
 * procedural geometry assets deliberately span frames so transform/material
 * changes do not churn dynamic BLAS identities. They must not span a world
 * boundary: their keys retain Minecraft model/classifier identities and owner
 * IDs may be reused in the next level.</p>
 */
final class VanillaDynamicCaptureCache {
    private static final int MAX_OWNER_SCOPED_CUSTOM_ASSETS = 16_384;
    private static final int MAX_OWNER_MODEL_SLOT_TABLES = 16_384;

    private final LinkedHashMap<CustomGeometrySlotKey, VersionedCustomAsset> customAssets =
            new LinkedHashMap<>(256, 0.75F, true);
    private final VanillaOwnerSubmissionSlots submissionSlots =
            new VanillaOwnerSubmissionSlots(MAX_OWNER_MODEL_SLOT_TABLES);

    int stableModelOrdinal(
            VanillaCaptureSession.Owner owner,
            int submitOrder,
            Model<?> model,
            VanillaMaterialPass material,
            int occurrence,
            long epoch
    ) {
        return submissionSlots.claim(owner, submitOrder, model, material, occurrence, epoch);
    }

    int stableFeatureOrdinal(
            VanillaCaptureSession.Owner owner,
            int featureKind,
            int submitOrder,
            Object classifier,
            int occurrence,
            int partOrdinal,
            long epoch
    ) {
        return submissionSlots.claimFeature(owner, featureKind, submitOrder, classifier, occurrence, partOrdinal, epoch);
    }

    DynamicMeshAsset customGeometryAsset(
            VanillaCaptureSession.OwnerKind ownerKind,
            long ownerStableId,
            int ordinal,
            float[] positions,
            int[] indices,
            List<DynamicMeshAsset.Face> faces
    ) {
        return customGeometryAsset(
                new CustomGeometrySlotKey(ownerKind, ownerStableId, ordinal),
                new VanillaFeatureGeometryExtractor.GeometryKey(positions, indices, faces)
        );
    }

    DynamicMeshAsset customGeometryAsset(
            VanillaCaptureSession.Owner owner,
            int ordinal,
            VanillaFeatureGeometryExtractor.GeometryKey geometry
    ) {
        Objects.requireNonNull(owner, "owner");
        return customGeometryAsset(new CustomGeometrySlotKey(owner.kind(), owner.stableId(), ordinal), geometry);
    }

    void resetWorld() {
        customAssets.clear();
        submissionSlots.reset();
    }

    int customAssetCount() {
        return customAssets.size();
    }

    private DynamicMeshAsset customGeometryAsset(
            CustomGeometrySlotKey slot,
            VanillaFeatureGeometryExtractor.GeometryKey geometry
    ) {
        VersionedCustomAsset current = customAssets.get(slot);
        if (current != null && current.geometry().equals(geometry)) {
            return current.asset();
        }
        long assetId = current == null
                ? DynamicMeshAssetIdAllocator.next(DynamicMeshAssetIdAllocator.Domain.PROCEDURAL_MODEL)
                : current.asset().id();
        long revision = current == null ? 1L : Math.addExact(current.asset().revision(), 1L);
        DynamicMeshAsset asset = Objects.requireNonNull(geometry, "geometry").createAsset(assetId, revision);
        customAssets.put(slot, new VersionedCustomAsset(geometry, asset));
        while (customAssets.size() > MAX_OWNER_SCOPED_CUSTOM_ASSETS) {
            customAssets.remove(customAssets.keySet().iterator().next());
        }
        return asset;
    }

    private record CustomGeometrySlotKey(
            VanillaCaptureSession.OwnerKind ownerKind,
            long ownerStableId,
            int ordinal
    ) {
        private CustomGeometrySlotKey {
            ownerKind = Objects.requireNonNull(ownerKind, "ownerKind");
            if (ownerStableId < 0L) {
                throw new IllegalArgumentException("custom geometry owner id must not be negative");
            }
            VanillaCaptureSession.requireFeatureOrdinal(ordinal);
        }
    }

    private record VersionedCustomAsset(
            VanillaFeatureGeometryExtractor.GeometryKey geometry,
            DynamicMeshAsset asset
    ) {
        private VersionedCustomAsset {
            geometry = Objects.requireNonNull(geometry, "geometry");
            asset = Objects.requireNonNull(asset, "asset");
        }
    }
}
