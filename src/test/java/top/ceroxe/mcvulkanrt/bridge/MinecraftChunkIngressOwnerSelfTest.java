package top.ceroxe.mcvulkanrt.bridge;

import top.ceroxe.mcvulkanrt.renderer.scene.ChunkKey;

/** Adversarial cache-retirement and packet-generation checks for chunk ingress. */
public final class MinecraftChunkIngressOwnerSelfTest {
    private MinecraftChunkIngressOwnerSelfTest() {
    }

    public static void main(String[] args) {
        cacheRetirementDropsEveryDeferredIngressRoute();
        packetGenerationCannotBecomeFreshTwice();
        System.out.println("MinecraftChunkIngressOwnerSelfTest passed");
    }

    private static void cacheRetirementDropsEveryDeferredIngressRoute() {
        MinecraftChunkIngressOwner<String> owner = new MinecraftChunkIngressOwner<>();
        ChunkKey key = new ChunkKey(7, -3);
        owner.foreground().enqueue(key, "foreground", true, TerrainIngressSource.PACKET);
        owner.resident().enqueue(key, "resident", false, TerrainIngressSource.FRUSTUM_DISCOVERY);
        owner.unclassified().enqueue(key, "deferred", true, TerrainIngressSource.PACKET);
        owner.markSnapshotted(key);
        owner.markBackgroundInvalidation(key);
        owner.recordPacket(key);
        owner.recordForegroundPacketAdmission(key);

        owner.retireChunk(key);
        MinecraftChunkIngressOwner.Snapshot snapshot = owner.snapshot();
        require(!owner.hasPendingSnapshot(key), "dropped chunk must leave every pending route");
        require(snapshot.foregroundPending() == 0 && snapshot.residentPending() == 0
                        && snapshot.unclassifiedPending() == 0,
                "drop must remove foreground, resident and pre-camera queues together");
        require(snapshot.snapshottedChunks() == 0 && snapshot.backgroundInvalidations() == 0,
                "drop must remove stale source and background ownership indices");
        require(snapshot.latestPacketGenerations() == 0 && snapshot.admittedPacketGenerations() == 0,
                "drop must remove packet provenance so re-entry is a new generation");
    }

    private static void packetGenerationCannotBecomeFreshTwice() {
        MinecraftChunkIngressOwner<String> owner = new MinecraftChunkIngressOwner<>();
        ChunkKey key = new ChunkKey(1, 2);
        require(owner.recordForegroundPacketAdmission(key) == MinecraftChunkIngressOwner.PacketAdmissionKind.MISSING,
                "admission without packet provenance must be reported as missing");
        owner.recordPacket(key);
        require(owner.recordForegroundPacketAdmission(key) == MinecraftChunkIngressOwner.PacketAdmissionKind.FRESH,
                "a new packet generation must be fresh exactly once");
        require(owner.recordForegroundPacketAdmission(key) == MinecraftChunkIngressOwner.PacketAdmissionKind.DUPLICATE,
                "repeating one packet generation must not be counted as new content");
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
