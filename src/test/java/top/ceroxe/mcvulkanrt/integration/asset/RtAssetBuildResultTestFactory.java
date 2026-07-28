package top.ceroxe.mcvulkanrt.integration.asset;

import top.ceroxe.mcvulkanrt.integration.snapshot.RtSnapshotTaskStamp;
import top.ceroxe.rt.renderer.api.MeshAsset;
import top.ceroxe.rt.renderer.api.SceneInstance;

import java.util.concurrent.atomic.AtomicLong;

/** Creates already-published synthetic G7 leases for isolated G8 transaction tests. */
public final class RtAssetBuildResultTestFactory {
    private static final AtomicLong NEXT_LEASE = new AtomicLong(1L);

    private RtAssetBuildResultTestFactory() {
    }

    public static RtAssetBuildResult built(
            RtAssetCompiler owner,
            RtSnapshotTaskStamp stamp,
            RtAssetResourceGeneration resources,
            RtSectionAssetIds ids
    ) {
        return built(owner, stamp, resources, ids, 1L);
    }

    public static RtAssetBuildResult built(
            RtAssetCompiler owner,
            RtSnapshotTaskStamp stamp,
            RtAssetResourceGeneration resources,
            RtSectionAssetIds ids,
            long retainedMeshBytes
    ) {
        MeshAsset mesh = MeshAsset.triangles(
                ids.meshId(),
                new float[]{0.0f, 0.0f, 0.0f, 1.0f, 0.0f, 0.0f, 0.0f, 1.0f, 0.0f},
                new int[]{0, 1, 2},
                resources.material(0).id()
        );
        SceneInstance instance = SceneInstance.builder(ids.instanceId(), ids.meshId()).build();
        return publish(new RtAssetBuildResult(
                owner, NEXT_LEASE.getAndIncrement(), stamp, resources, ids, null,
                new RtBuiltSectionAssets(mesh, instance, 1, retainedMeshBytes), 0L
        ));
    }

    public static RtAssetBuildResult empty(
            RtAssetCompiler owner,
            RtSnapshotTaskStamp stamp,
            RtAssetResourceGeneration resources,
            RtSectionAssetIds ids
    ) {
        return publish(new RtAssetBuildResult(
                owner, NEXT_LEASE.getAndIncrement(), stamp, resources, ids, null,
                new RtBuiltSectionAssets(null, null, 0, 0L), 0L
        ));
    }

    private static RtAssetBuildResult publish(RtAssetBuildResult result) {
        if (!result.publish()) throw new AssertionError("synthetic G7 result did not publish");
        return result;
    }
}
