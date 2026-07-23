package top.ceroxe.mcvulkanrt.bridge;

import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.core.SectionPos;
import top.ceroxe.mcvulkanrt.renderer.scene.CapturedSectionVoxelTypes;
import top.ceroxe.mcvulkanrt.renderer.scene.ChunkKey;

import java.util.Objects;
import java.util.function.Supplier;

/**
 * Render-thread owner for persistent immutable block-state source pages.
 *
 * <p>Coordinate is the stable slot, while Minecraft section identity and its
 * mutation revision form the generation. This mirrors GPUScene's persistent
 * slot/dirty-generation split: view admission only assembles references, and
 * content work occurs exactly when the source generation changes.</p>
 */
final class SectionSourcePageCache {
    /**
     * A complete 4096-section RT window needs neighboring source pages while
     * compact 3x3x3 regions are assembled.  Twice that window leaves room for
     * the boundary shell and one successor generation without allowing the
     * Minecraft client chunk radius to become an unbounded renderer cache.
     */
    static final int DEFAULT_MAX_RESIDENT_PAGES = 8_192;

    private final int maxResidentPages;
    private final Long2ObjectLinkedOpenHashMap<Entry> entries = new Long2ObjectLinkedOpenHashMap<>();
    private final Long2ObjectOpenHashMap<LongOpenHashSet> sectionKeysByChunk = new Long2ObjectOpenHashMap<>();
    private Object worldIdentity;
    private long accesses;
    private long hits;
    private long captures;
    private long replacements;
    private long capacityEvictions;
    private long chunkRetirements;

    SectionSourcePageCache() {
        this(DEFAULT_MAX_RESIDENT_PAGES);
    }

    SectionSourcePageCache(int maxResidentPages) {
        if (maxResidentPages <= 0) {
            throw new IllegalArgumentException("maxResidentPages must be positive");
        }
        this.maxResidentPages = maxResidentPages;
    }

    public synchronized CapturedSectionVoxelTypes.SourcePage resolve(
            Object requestedWorldIdentity,
            long packedSection,
            Object sectionIdentity,
            long contentRevision,
            Supplier<CapturedSectionVoxelTypes.SourcePage> capture
    ) {
        Objects.requireNonNull(requestedWorldIdentity, "requestedWorldIdentity");
        Objects.requireNonNull(sectionIdentity, "sectionIdentity");
        Objects.requireNonNull(capture, "capture");
        selectWorld(requestedWorldIdentity);

        accesses++;
        Entry current = entries.getAndMoveToLast(packedSection);
        if (current != null
                && current.sectionIdentity == sectionIdentity
                && current.contentRevision == contentRevision) {
            hits++;
            return current.page;
        }
        CapturedSectionVoxelTypes.SourcePage page = Objects.requireNonNull(capture.get(), "captured page");
        captures++;
        if (current == null) {
            evictEldestIfFull();
            sectionKeysByChunk.computeIfAbsent(
                    ChunkKey.pack(SectionPos.x(packedSection), SectionPos.z(packedSection)),
                    ignored -> new LongOpenHashSet()
            ).add(packedSection);
        } else {
            replacements++;
        }
        entries.putAndMoveToLast(packedSection, new Entry(sectionIdentity, contentRevision, page));
        return page;
    }

    public synchronized void forgetChunk(int chunkX, int chunkZ) {
        LongOpenHashSet sectionKeys = sectionKeysByChunk.remove(ChunkKey.pack(chunkX, chunkZ));
        if (sectionKeys == null) {
            return;
        }
        LongIterator iterator = sectionKeys.iterator();
        while (iterator.hasNext()) {
            if (entries.remove(iterator.nextLong()) != null) {
                chunkRetirements++;
            }
        }
    }

    public synchronized void clear() {
        entries.clear();
        sectionKeysByChunk.clear();
        worldIdentity = null;
    }

    /** Selects the owning world before any section source is admitted. */
    public synchronized void selectWorld(Object requestedWorldIdentity) {
        Objects.requireNonNull(requestedWorldIdentity, "requestedWorldIdentity");
        if (worldIdentity == requestedWorldIdentity) {
            return;
        }
        entries.clear();
        sectionKeysByChunk.clear();
        worldIdentity = requestedWorldIdentity;
    }

    synchronized int size() {
        return entries.size();
    }

    synchronized int indexedChunkCount() {
        return sectionKeysByChunk.size();
    }

    synchronized Stats stats() {
        return new Stats(
                maxResidentPages,
                entries.size(),
                sectionKeysByChunk.size(),
                accesses,
                hits,
                captures,
                replacements,
                capacityEvictions,
                chunkRetirements
        );
    }

    private void evictEldestIfFull() {
        if (entries.size() < maxResidentPages) {
            return;
        }
        long evictedSection = entries.firstLongKey();
        entries.removeFirst();
        removeFromChunkIndex(evictedSection);
        capacityEvictions++;
    }

    private void removeFromChunkIndex(long packedSection) {
        long packedChunk = ChunkKey.pack(SectionPos.x(packedSection), SectionPos.z(packedSection));
        LongOpenHashSet sectionKeys = sectionKeysByChunk.get(packedChunk);
        if (sectionKeys == null) {
            throw new IllegalStateException("source page chunk index is missing for resident section");
        }
        if (!sectionKeys.remove(packedSection)) {
            throw new IllegalStateException("source page chunk index does not contain resident section");
        }
        if (sectionKeys.isEmpty()) {
            sectionKeysByChunk.remove(packedChunk);
        }
    }

    record Stats(
            int capacity,
            int residentPages,
            int indexedChunks,
            long accesses,
            long hits,
            long captures,
            long replacements,
            long capacityEvictions,
            long chunkRetirements
    ) {
        Stats {
            if (capacity <= 0 || residentPages < 0 || residentPages > capacity || indexedChunks < 0
                    || accesses < 0L || hits < 0L || captures < 0L || replacements < 0L
                    || capacityEvictions < 0L || chunkRetirements < 0L) {
                throw new IllegalArgumentException("invalid section source page cache statistics");
            }
        }

        String asLogFragment() {
            return "sourcePages=" + residentPages + '/' + capacity
                    + ",sourcePageChunks=" + indexedChunks
                    + ",sourcePageAccesses=" + accesses
                    + ",sourcePageHits=" + hits
                    + ",sourcePageCaptures=" + captures
                    + ",sourcePageReplacements=" + replacements
                    + ",sourcePageEvictions=" + capacityEvictions
                    + ",sourcePageChunkRetirements=" + chunkRetirements;
        }
    }

    private static final class Entry {
        private final Object sectionIdentity;
        private final long contentRevision;
        private final CapturedSectionVoxelTypes.SourcePage page;

        private Entry(
                Object sectionIdentity,
                long contentRevision,
                CapturedSectionVoxelTypes.SourcePage page
        ) {
            this.sectionIdentity = sectionIdentity;
            this.contentRevision = contentRevision;
            this.page = page;
        }
    }
}
