package top.ceroxe.mcvulkanrt.integration.asset;

import top.ceroxe.mcvulkanrt.integration.snapshot.RtSnapshotTaskStamp;
import top.ceroxe.rt.renderer.api.MaterialAsset;
import top.ceroxe.rt.renderer.api.MeshAsset;
import top.ceroxe.rt.renderer.api.SceneInstance;
import top.ceroxe.rt.renderer.api.TextureAsset;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;

/** Explicit result lease retaining the resource generation and its bounded byte reservation. */
public final class RtAssetBuildResult implements AutoCloseable {
    private final RtAssetCompiler owner;
    private final long leaseToken;
    private final AtomicLong openToken;
    private final RtSnapshotTaskStamp stamp;
    private final RtAssetResourceGeneration resources;
    private final RtSectionAssetIds ids;
    private final RtSectionAssetIdLedger.Reservation idReservation;
    private final MeshAsset mesh;
    private final SceneInstance instance;
    private final int quadCount;
    private final long retainedMeshBytes;
    private final long reservedBytes;
    private volatile boolean published;

    RtAssetBuildResult(
            RtAssetCompiler owner,
            long leaseToken,
            RtSnapshotTaskStamp stamp,
            RtAssetResourceGeneration resources,
            RtSectionAssetIds ids,
            RtSectionAssetIdLedger.Reservation idReservation,
            RtBuiltSectionAssets built,
            long reservedBytes
    ) {
        this.owner = Objects.requireNonNull(owner, "owner");
        if (leaseToken <= 0L || reservedBytes < 0L) {
            throw new IllegalArgumentException("result lease identity is invalid");
        }
        this.leaseToken = leaseToken;
        openToken = new AtomicLong(leaseToken);
        this.stamp = Objects.requireNonNull(stamp, "stamp");
        this.resources = Objects.requireNonNull(resources, "resources");
        if (built.quadCount() != 0 && ids == null) {
            throw new IllegalArgumentException("non-empty assets require a stable asset identity");
        }
        this.ids = ids;
        this.idReservation = idReservation;
        this.mesh = built.mesh();
        this.instance = built.instance();
        this.quadCount = built.quadCount();
        this.retainedMeshBytes = built.retainedMeshBytes();
        this.reservedBytes = reservedBytes;
    }

    public RtSnapshotTaskStamp stamp() {
        requireOpen();
        return stamp;
    }

    public RtSectionAssetIds ids() {
        requireOpen();
        if (ids == null) throw new IllegalStateException("empty result has no prior asset identity");
        return ids;
    }

    /** Empty Sections only carry IDs when they must remove assets published by an earlier build. */
    public boolean hasAssetIdentity() {
        requireOpen();
        return ids != null;
    }

    public boolean empty() {
        requireOpen();
        return mesh == null;
    }

    public MeshAsset mesh() {
        requireOpen();
        return mesh;
    }

    public SceneInstance instance() {
        requireOpen();
        return instance;
    }

    public int quadCount() {
        requireOpen();
        return quadCount;
    }

    public int textureCount() {
        requireOpen();
        return resources.textureCount();
    }

    public TextureAsset texture(int index) {
        requireOpen();
        return resources.texture(index);
    }

    public int materialCount() {
        requireOpen();
        return resources.materialCount();
    }

    public MaterialAsset material(int index) {
        requireOpen();
        return resources.material(index);
    }

    public long reservedBytes() {
        requireOpen();
        return reservedBytes;
    }

    /** Exact immutable direct payload retained by this Section mesh generation. */
    public long retainedMeshBytes() {
        requireOpen();
        return retainedMeshBytes;
    }

    public boolean isOpen() {
        return openToken.getAcquire() == leaseToken;
    }

    boolean publish() {
        if (!isOpen() || !owner.publishResult(idReservation, ids)) return false;
        published = true;
        return true;
    }

    void discardUnpublished() {
        if (openToken.compareAndSet(leaseToken, 0L)) {
            owner.discardResult(idReservation, reservedBytes);
        } else {
            owner.duplicateResultRelease();
        }
    }

    @Override
    public void close() {
        if (!published) {
            owner.duplicateResultRelease();
            return;
        }
        if (openToken.compareAndSet(leaseToken, 0L)) {
            owner.releaseResult(leaseToken, reservedBytes);
        } else {
            owner.duplicateResultRelease();
        }
    }

    private void requireOpen() {
        if (!isOpen()) throw new IllegalStateException("asset result lease is closed");
    }
}
