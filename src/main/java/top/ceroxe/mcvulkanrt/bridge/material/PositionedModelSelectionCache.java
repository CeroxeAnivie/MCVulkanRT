package top.ceroxe.mcvulkanrt.bridge.material;

import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import net.minecraft.core.SectionPos;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.LongAdder;

/**
 * Publishes position-dependent vanilla model selections in section-owned pages.
 *
 * <p>A vanilla position seed is a deterministic input, not a reusable renderer identity. Storing
 * every raw seed in one global LRU made an ordinary world an endless eviction workload. This
 * cache instead mirrors GPUScene-style persistent slots: a section page owns one optional value
 * per local block, while each value points at a separately canonicalized finite model
 * permutation. Stable section rebuilds therefore reuse the selected permutation without calling
 * {@code BlockStateModel.collectParts}; a changed block state dirties only its local slot.</p>
 *
 * <p>Pages are bounded as a last-resort residency guard, but capacity applies to sections rather
 * than positions. Eviction is page-granular and counter-only. No key, diagnostic string, future,
 * or lookup wrapper is allocated on a hit.</p>
 */
final class PositionedModelSelectionCache<V> {
    private static final int BLOCKS_PER_SECTION = 16 * 16 * 16;
    private static final int SLOTS_PER_TILE = 64;
    private static final int TILES_PER_SECTION = BLOCKS_PER_SECTION / SLOTS_PER_TILE;
    private static final int LARGE_CACHE_STRIPES = 16;
    private static final int STRIPING_THRESHOLD = 1_024;
    private static final Object RESOLVING = new Object();

    private final int sectionCapacity;
    private final LongAdder accesses = new LongAdder();
    private final LongAdder hits = new LongAdder();
    private final LongAdder ownerMisses = new LongAdder();
    private final LongAdder sharedMisses = new LongAdder();
    private final LongAdder coldSlotMisses = new LongAdder();
    private final LongAdder blockStateReplacementMisses = new LongAdder();
    private final LongAdder staleGenerationBypasses = new LongAdder();
    private final LongAdder evictedSections = new LongAdder();
    private final LongAdder evictedPositions = new LongAdder();
    private volatile Generation<V> current;

    PositionedModelSelectionCache(int sectionCapacity) {
        if (sectionCapacity <= 0) {
            throw new IllegalArgumentException("sectionCapacity must be positive");
        }
        this.sectionCapacity = sectionCapacity;
        current = new Generation<>(this, sectionCapacity, 0L, MissReason.COLD);
    }

    V find(
            int blockStateId,
            int worldX,
            int worldY,
            int worldZ
    ) {
        return find(generation(), blockStateId, worldX, worldY, worldZ);
    }

    V find(
            long expectedGeneration,
            int blockStateId,
            int worldX,
            int worldY,
            int worldZ
    ) {
        accesses.increment();
        Generation<V> generation = current;
        if (generation.number != expectedGeneration) {
            staleGenerationBypasses.increment();
            return null;
        }
        Page<V> page = generation.findPage(packedSection(worldX, worldY, worldZ));
        return page == null ? null : page.find(blockIndex(worldX, worldY, worldZ), blockStateId);
    }

    boolean beginMiss(
            long expectedGeneration,
            int blockStateId,
            int worldX,
            int worldY,
            int worldZ
    ) {
        Generation<V> generation = current;
        if (generation.number != expectedGeneration) {
            return false;
        }
        return generation.page(packedSection(worldX, worldY, worldZ))
                .beginMiss(blockIndex(worldX, worldY, worldZ), blockStateId);
    }

    void publishMiss(
            long expectedGeneration,
            int blockStateId,
            int worldX,
            int worldY,
            int worldZ,
            V publication
    ) {
        Objects.requireNonNull(publication, "publication");
        Generation<V> generation = current;
        if (generation.number != expectedGeneration) {
            return;
        }
        Page<V> page = generation.findPage(packedSection(worldX, worldY, worldZ));
        if (page != null) {
            page.publish(blockIndex(worldX, worldY, worldZ), blockStateId, publication);
        }
    }

    void failMiss(
            long expectedGeneration,
            int blockStateId,
            int worldX,
            int worldY,
            int worldZ
    ) {
        Generation<V> generation = current;
        if (generation.number != expectedGeneration) {
            return;
        }
        Page<V> page = generation.findPage(packedSection(worldX, worldY, worldZ));
        if (page != null) {
            page.fail(blockIndex(worldX, worldY, worldZ), blockStateId);
        }
    }

    boolean isCurrent(long expectedGeneration) {
        return current.number == expectedGeneration;
    }

    long generation() {
        return current.number;
    }

    private static long packedSection(int worldX, int worldY, int worldZ) {
        return SectionPos.asLong(
                Math.floorDiv(worldX, 16),
                Math.floorDiv(worldY, 16),
                Math.floorDiv(worldZ, 16)
        );
    }

    private static int blockIndex(int worldX, int worldY, int worldZ) {
        return (worldX & 15) | ((worldZ & 15) << 4) | ((worldY & 15) << 8);
    }

    void clear(MissReason nextGenerationMissReason) {
        Objects.requireNonNull(nextGenerationMissReason, "nextGenerationMissReason");
        Generation<V> previous = current;
        current = new Generation<>(
                this,
                sectionCapacity,
                Math.incrementExact(previous.number),
                nextGenerationMissReason
        );
        previous.cancelPending();
    }

    int size() {
        return current.positionCount.get();
    }

    int sectionCount() {
        return current.sectionCount();
    }

    long evictionCount() {
        return evictedPositions.sum();
    }

    Stats stats() {
        Generation<V> generation = current;
        return new Stats(
                generation.number,
                generation.missReason,
                generation.sectionCount(),
                generation.positionCount.get(),
                accesses.sum(),
                hits.sum(),
                ownerMisses.sum(),
                sharedMisses.sum(),
                coldSlotMisses.sum(),
                blockStateReplacementMisses.sum(),
                staleGenerationBypasses.sum(),
                evictedSections.sum(),
                evictedPositions.sum()
        );
    }

    enum MissReason {
        COLD,
        RESOURCE_RELOAD,
        MODEL_SOURCE_CHANGE
    }

    record Stats(
            long generation,
            MissReason generationMissReason,
            int sectionCount,
            int positionCount,
            long accesses,
            long hits,
            long ownerMisses,
            long sharedMisses,
            long coldSlotMisses,
            long blockStateReplacementMisses,
            long staleGenerationBypasses,
            long evictedSections,
            long evictedPositions
    ) {
        Stats {
            Objects.requireNonNull(generationMissReason, "generationMissReason");
            if (generation < 0L || sectionCount < 0 || positionCount < 0
                    || accesses < 0L || hits < 0L || ownerMisses < 0L || sharedMisses < 0L
                    || coldSlotMisses < 0L || blockStateReplacementMisses < 0L
                    || staleGenerationBypasses < 0L
                    || evictedSections < 0L || evictedPositions < 0L) {
                throw new IllegalArgumentException("model selection cache statistics must not be negative");
            }
        }
    }

    private static final class Generation<V> {
        private final PositionedModelSelectionCache<V> owner;
        private final long number;
        private final MissReason missReason;
        private final Segment<V>[] segments;
        private final AtomicInteger positionCount = new AtomicInteger();

        @SuppressWarnings("unchecked")
        private Generation(
                PositionedModelSelectionCache<V> owner,
                int sectionCapacity,
                long number,
                MissReason missReason
        ) {
            this.owner = owner;
            this.number = number;
            this.missReason = missReason;
            int segmentCount = sectionCapacity >= STRIPING_THRESHOLD ? LARGE_CACHE_STRIPES : 1;
            segments = new Segment[segmentCount];
            int baseCapacity = sectionCapacity / segmentCount;
            int remainder = sectionCapacity % segmentCount;
            for (int index = 0; index < segmentCount; index++) {
                segments[index] = new Segment<>(this, baseCapacity + (index < remainder ? 1 : 0));
            }
        }

        private Page<V> page(long packedSection) {
            int hash = Long.hashCode(packedSection);
            hash ^= hash >>> 16;
            return segments[Math.floorMod(hash, segments.length)].page(packedSection);
        }

        private Page<V> findPage(long packedSection) {
            int hash = Long.hashCode(packedSection);
            hash ^= hash >>> 16;
            return segments[Math.floorMod(hash, segments.length)].findPage(packedSection);
        }

        private int sectionCount() {
            int result = 0;
            for (Segment<V> segment : segments) {
                result += segment.size();
            }
            return result;
        }

        private void cancelPending() {
            for (Segment<V> segment : segments) {
                segment.cancelPending();
            }
        }
    }

    private static final class Segment<V> {
        private final Generation<V> generation;
        private final int capacity;
        private final Long2ObjectLinkedOpenHashMap<Page<V>> pages =
                new Long2ObjectLinkedOpenHashMap<>();

        private Segment(Generation<V> generation, int capacity) {
            this.generation = generation;
            this.capacity = capacity;
        }

        private synchronized Page<V> page(long packedSection) {
            Page<V> page = pages.get(packedSection);
            if (page != null) {
                return page;
            }
            if (pages.size() >= capacity) {
                Page<V> evicted = pages.removeFirst();
                int evictedEntries = evicted.retire();
                generation.positionCount.addAndGet(-evictedEntries);
                generation.owner.evictedSections.increment();
                generation.owner.evictedPositions.add(evictedEntries);
            }
            Page<V> created = new Page<>(generation);
            pages.put(packedSection, created);
            return created;
        }

        private synchronized Page<V> findPage(long packedSection) {
            return pages.get(packedSection);
        }

        private synchronized int size() {
            return pages.size();
        }

        private synchronized void cancelPending() {
            for (Page<V> page : pages.values()) {
                page.cancelPending();
            }
        }
    }

    private static final class Page<V> {
        private final Generation<V> generation;
        private final Tile<V>[] tiles;
        private int occupancy;
        private boolean resident = true;

        @SuppressWarnings("unchecked")
        private Page(Generation<V> generation) {
            this.generation = generation;
            this.tiles = new Tile[TILES_PER_SECTION];
        }

        private V find(int blockIndex, int blockStateId) {
            int tileIndex = blockIndex / SLOTS_PER_TILE;
            int slotIndex = blockIndex % SLOTS_PER_TILE;
            synchronized (this) {
                Tile<V> tile = tiles[tileIndex];
                if (tile == null) {
                    return null;
                }
                Object current = tile.values[slotIndex];
                if (current != null && tile.blockStateIds[slotIndex] == blockStateId) {
                    if (current == RESOLVING) {
                        generation.owner.sharedMisses.increment();
                        awaitResolution(tile, slotIndex, blockStateId);
                        current = tile.values[slotIndex];
                        if (current == null || current == RESOLVING
                                || tile.blockStateIds[slotIndex] != blockStateId) {
                            return null;
                        }
                    } else {
                        generation.owner.hits.increment();
                    }
                    @SuppressWarnings("unchecked")
                    V hit = (V) current;
                    return hit;
                } else {
                    return null;
                }
            }
        }

        private synchronized boolean beginMiss(int blockIndex, int blockStateId) {
            int tileIndex = blockIndex / SLOTS_PER_TILE;
            int slotIndex = blockIndex % SLOTS_PER_TILE;
            Tile<V> tile = tiles[tileIndex];
            if (tile == null) {
                tile = new Tile<>();
                tiles[tileIndex] = tile;
            }
            Object current = tile.values[slotIndex];
            if (current != null && tile.blockStateIds[slotIndex] == blockStateId) {
                if (current == RESOLVING) {
                    generation.owner.sharedMisses.increment();
                    awaitResolution(tile, slotIndex, blockStateId);
                }
                return false;
            }
            generation.owner.ownerMisses.increment();
            if (current == null) {
                generation.owner.coldSlotMisses.increment();
                occupancy++;
                if (resident) {
                    generation.positionCount.incrementAndGet();
                }
            } else {
                generation.owner.blockStateReplacementMisses.increment();
                if (current == RESOLVING) {
                    notifyAll();
                }
            }
            tile.blockStateIds[slotIndex] = blockStateId;
            tile.values[slotIndex] = RESOLVING;
            return true;
        }

        private synchronized void publish(int blockIndex, int blockStateId, V value) {
            int tileIndex = blockIndex / SLOTS_PER_TILE;
            int slotIndex = blockIndex % SLOTS_PER_TILE;
            Tile<V> tile = tiles[tileIndex];
            if (tile != null && tile.values[slotIndex] == RESOLVING
                    && tile.blockStateIds[slotIndex] == blockStateId) {
                tile.values[slotIndex] = value;
                notifyAll();
            }
        }

        private synchronized void fail(int blockIndex, int blockStateId) {
            int tileIndex = blockIndex / SLOTS_PER_TILE;
            int slotIndex = blockIndex % SLOTS_PER_TILE;
            Tile<V> tile = tiles[tileIndex];
            if (tile == null || tile.values[slotIndex] != RESOLVING
                    || tile.blockStateIds[slotIndex] != blockStateId) {
                return;
            }
            tile.values[slotIndex] = null;
            tile.blockStateIds[slotIndex] = 0;
            occupancy--;
            if (resident) {
                generation.positionCount.decrementAndGet();
            }
            notifyAll();
        }

        private void awaitResolution(Tile<V> tile, int slotIndex, int blockStateId) {
            boolean interrupted = false;
            while (tile.values[slotIndex] == RESOLVING
                    && tile.blockStateIds[slotIndex] == blockStateId) {
                try {
                    wait();
                } catch (InterruptedException ex) {
                    interrupted = true;
                }
            }
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }

        private synchronized void cancelPending() {
            cancelPendingLocked();
        }

        private void cancelPendingLocked() {
            boolean changed = false;
            for (Tile<V> tile : tiles) {
                if (tile == null) {
                    continue;
                }
                for (int slotIndex = 0; slotIndex < SLOTS_PER_TILE; slotIndex++) {
                    if (tile.values[slotIndex] != RESOLVING) {
                        continue;
                    }
                    tile.values[slotIndex] = null;
                    tile.blockStateIds[slotIndex] = 0;
                    occupancy--;
                    changed = true;
                }
            }
            if (changed) {
                notifyAll();
            }
        }

        private synchronized int occupancy() {
            return occupancy;
        }

        private synchronized int retire() {
            int retiredOccupancy = occupancy;
            resident = false;
            // An evicted page can still have workers waiting on a reservation. Cancel those
            // reservations before removing the page so waiters retry against the current page
            // map instead of waiting for an owner that can no longer address this page.
            cancelPendingLocked();
            return retiredOccupancy;
        }
    }

    private static final class Tile<V> {
        private final int[] blockStateIds = new int[SLOTS_PER_TILE];
        private final Object[] values = new Object[SLOTS_PER_TILE];
    }

}
