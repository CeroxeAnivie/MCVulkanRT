package top.ceroxe.mcvulkanrt.semantic;

import java.nio.ByteBuffer;

/** Read-only view of the payload leases owned or revision-pinned by a package. */
public final class CapturedAssetView {
    private final NativeReadLease[] leases;
    private final OwnershipProof proof;

    CapturedAssetView(NativeReadLease[] leases, OwnershipProof proof) {
        this.leases = leases.clone();
        this.proof = proof;
    }

    public OwnershipProof ownershipProof() {
        return proof;
    }

    public int size() {
        return leases.length;
    }

    public ByteBuffer open(int index) {
        if (index < 0 || index >= leases.length) throw new IndexOutOfBoundsException(index);
        return leases[index].openReadOnly();
    }

    public boolean readable() {
        for (NativeReadLease lease : leases) if (!lease.readable()) return false;
        return true;
    }
}
