package top.ceroxe.mcvulkanrt.integration.asset;

import net.minecraft.core.SectionPos;
import top.ceroxe.mcvulkanrt.integration.snapshot.RtSectionSnapshot;
import top.ceroxe.mcvulkanrt.integration.snapshot.RtSnapshotTaskStamp;
import top.ceroxe.rt.renderer.api.AffineTransform;
import top.ceroxe.rt.renderer.api.MeshAsset;
import top.ceroxe.rt.renderer.api.SceneInstance;

/** Two-pass Section compiler: exact preflight before any variable-size output allocation. */
final class RtSectionAssetBuilder {
    private final RtSectionQuadWalker walker = new RtSectionQuadWalker();

    RtSectionAssetPlan preflight(RtSectionSnapshot snapshot) {
        RtSnapshotTaskStamp stamp = snapshot.stamp();
        RtAssetResourceGeneration resources = stamp.resources().assetResources();
        if (!resources.available()
                || resources.generation() != stamp.dependencyStamp().assetResourceGeneration()) {
            return blocked(RtAssetBuildStatus.BLOCKED_RESOURCE_GENERATION, snapshot, resources);
        }
        long sectionKey = stamp.key();
        long blockX = Math.multiplyExact((long) SectionPos.x(sectionKey), 16L);
        long blockY = Math.multiplyExact((long) SectionPos.y(sectionKey), 16L);
        long blockZ = Math.multiplyExact((long) SectionPos.z(sectionKey), 16L);
        float translationX = exactFloat(blockX);
        float translationY = exactFloat(blockY);
        float translationZ = exactFloat(blockZ);
        if ((long) translationX != blockX || (long) translationY != blockY
                || (long) translationZ != blockZ) {
            return blocked(RtAssetBuildStatus.BLOCKED_ORIGIN_PRECISION, snapshot, resources);
        }
        if (snapshot.emptyCenter()) {
            return new RtSectionAssetPlan(
                    null, snapshot, resources, 0,
                    translationX, translationY, translationZ, 0L
            );
        }
        RtSectionQuadWalker.WalkResult result = walker.walk(snapshot, resources, null);
        if (!result.passed()) return blocked(result.status(), snapshot, resources);
        long reserved = result.quadCount() == 0 ? 0L
                : RtSectionMeshEmitter.reservationBytes(result.quadCount());
        return new RtSectionAssetPlan(
                null, snapshot, resources, result.quadCount(),
                translationX, translationY, translationZ, reserved
        );
    }

    RtBuiltSectionAssets build(
            RtSectionAssetPlan plan,
            RtSectionAssetIdLedger.Reservation ids
    ) {
        if (!plan.buildable()) throw new IllegalArgumentException("plan is blocked");
        if (plan.quadCount() == 0) return new RtBuiltSectionAssets(null, null, 0, 0L);
        RtSectionMeshEmitter emitter = new RtSectionMeshEmitter(plan.snapshot(), plan.quadCount());
        RtSectionQuadWalker.WalkResult emitted = walker.walk(plan.snapshot(), plan.resources(), emitter);
        if (!emitted.passed() || emitted.quadCount() != plan.quadCount()) {
            throw new IllegalStateException("immutable preflight diverged during emission");
        }
        MeshAsset mesh = emitter.build(ids.meshId, plan.quadCount());
        SceneInstance instance = SceneInstance.builder(ids.instanceId, ids.meshId)
                .transform(new AffineTransform(new float[]{
                        1.0F, 0.0F, 0.0F, plan.translationX(),
                        0.0F, 1.0F, 0.0F, plan.translationY(),
                        0.0F, 0.0F, 1.0F, plan.translationZ()
                }))
                .build();
        return new RtBuiltSectionAssets(
                mesh, instance, plan.quadCount(),
                RtDirectMeshStorage.retainedBytes(plan.quadCount())
        );
    }

    private static float exactFloat(long value) {
        return (float) value;
    }

    private static RtSectionAssetPlan blocked(
            RtAssetBuildStatus status,
            RtSectionSnapshot snapshot,
            RtAssetResourceGeneration resources
    ) {
        return new RtSectionAssetPlan(status, snapshot, resources, 0, 0, 0, 0, 0);
    }
}
