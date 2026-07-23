package top.ceroxe.mcvulkanrt.bridge;

import top.ceroxe.mcvulkanrt.renderer.scene.ChunkKey;
import top.ceroxe.mcvulkanrt.renderer.scene.TerrainResidencySnapshot;

import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Owns the server-authoritative client chunk window and its derived bridge
 * telemetry. This is deliberately distinct from {@link TerrainResidencyCoordinator}:
 * the coordinator owns actual loaded/resident membership, while this owner
 * records the cache boundary that constrains which membership may be observed.
 */
final class MinecraftResidentWindowState {
    private final AtomicReference<ResidentWindowSnapshot> snapshot =
            new AtomicReference<>(ResidentWindowSnapshot.empty());
    private final AtomicReference<ResidentOnlyChunkCountCache> residentOnlyCount = new AtomicReference<>();
    private final AtomicReference<ClientChunkCacheWindow> clientCacheWindow =
            new AtomicReference<>(ClientChunkCacheWindow.empty());

    void reset() {
        snapshot.set(ResidentWindowSnapshot.empty());
        residentOnlyCount.set(null);
        clientCacheWindow.set(ClientChunkCacheWindow.empty());
    }

    void publish(ResidentWindowSnapshot next) {
        snapshot.set(Objects.requireNonNull(next, "next"));
    }

    ResidentWindowSnapshot snapshot() {
        return snapshot.get();
    }

    void updateClientCacheCenter(ChunkKey center) {
        clientCacheWindow.updateAndGet(previous -> previous.withCenter(Objects.requireNonNull(center, "center")));
    }

    void updateClientCacheRadius(int radius) {
        clientCacheWindow.updateAndGet(previous -> previous.withRadius(radius));
    }

    ClientChunkCacheWindow clientCacheWindow() {
        return clientCacheWindow.get();
    }

    int residentOnlyChunkCount(TerrainResidencySnapshot terrainResidency, Set<ChunkKey> visibleChunkKeys) {
        Objects.requireNonNull(terrainResidency, "terrainResidency");
        Objects.requireNonNull(visibleChunkKeys, "visibleChunkKeys");
        ResidentOnlyChunkCountCache cached = residentOnlyCount.get();
        if (cached != null
                && cached.terrainResidency() == terrainResidency
                && cached.visibleChunkKeys() == visibleChunkKeys) {
            return cached.count();
        }
        int overlap = 0;
        for (ChunkKey key : visibleChunkKeys) {
            if (terrainResidency.containsResidentChunk(key.x(), key.z())) {
                overlap++;
            }
        }
        int count = terrainResidency.residentChunks().size() - overlap;
        residentOnlyCount.set(new ResidentOnlyChunkCountCache(terrainResidency, visibleChunkKeys, count));
        return count;
    }

    record ResidentWindowSnapshot(
            int scannedLoadedChunks,
            int visibleChunks,
            int residentOnlyChunks,
            int enteredChunks,
            int leftChunks,
            int newlyQueuedResidentChunks,
            int requestedRadius,
            boolean cacheWindowKnown,
            int cacheRadius,
            int cacheCenterDeltaX,
            int cacheCenterDeltaZ
    ) {
        ResidentWindowSnapshot {
            if (scannedLoadedChunks < 0 || visibleChunks < 0 || residentOnlyChunks < 0
                    || enteredChunks < 0 || leftChunks < 0 || newlyQueuedResidentChunks < 0
                    || requestedRadius < 0 || cacheRadius < -1) {
                throw new IllegalArgumentException("resident window counts must not be negative");
            }
        }

        static ResidentWindowSnapshot empty() {
            return new ResidentWindowSnapshot(0, 0, 0, 0, 0, 0, 0, false, -1, 0, 0);
        }
    }

    /** Immutable cache facts delivered by ClientChunkCache packet handlers. */
    record ClientChunkCacheWindow(ChunkKey center, int radius) {
        ClientChunkCacheWindow {
            if (radius < -1) {
                throw new IllegalArgumentException("client chunk cache radius must be >= -1");
            }
        }

        static ClientChunkCacheWindow empty() {
            return new ClientChunkCacheWindow(null, -1);
        }

        boolean known() {
            return center != null && radius >= 1;
        }

        ClientChunkCacheWindow withCenter(ChunkKey nextCenter) {
            return new ClientChunkCacheWindow(Objects.requireNonNull(nextCenter, "nextCenter"), radius);
        }

        ClientChunkCacheWindow withRadius(int nextRadius) {
            if (nextRadius < 1) {
                throw new IllegalArgumentException("client chunk cache radius must be positive");
            }
            return new ClientChunkCacheWindow(center, nextRadius);
        }

        int effectiveResidentRadius(int requestedRadius) {
            if (requestedRadius < 1) {
                throw new IllegalArgumentException("requested resident radius must be positive");
            }
            return radius >= 1 ? Math.min(requestedRadius, radius) : requestedRadius;
        }

        int cameraOffsetX(ChunkKey cameraChunk) {
            return center == null ? 0 : Math.toIntExact((long) cameraChunk.x() - center.x());
        }

        int cameraOffsetZ(ChunkKey cameraChunk) {
            return center == null ? 0 : Math.toIntExact((long) cameraChunk.z() - center.z());
        }
    }

    private record ResidentOnlyChunkCountCache(
            TerrainResidencySnapshot terrainResidency,
            Set<ChunkKey> visibleChunkKeys,
            int count
    ) {
        private ResidentOnlyChunkCountCache {
            Objects.requireNonNull(terrainResidency, "terrainResidency");
            Objects.requireNonNull(visibleChunkKeys, "visibleChunkKeys");
            if (count < 0) {
                throw new IllegalArgumentException("resident-only chunk count must not be negative");
            }
        }
    }
}
