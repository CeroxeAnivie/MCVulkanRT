package top.ceroxe.mcvulkanrt.renderer.scene;

import java.util.AbstractSet;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Set;

/**
 * One immutable publication of renderer-owned terrain lifetime.
 *
 * <p>Chunk membership and live ray geometry deliberately share one revision.
 * Consumers may use the deltas for an in-order fast path, but the full sets are
 * always authoritative so a skipped bridge publication can be reconciled
 * without replaying stale intermediate state.</p>
 */
public record TerrainResidencySnapshot(
        long revision,
        Set<ChunkKey> residentChunks,
        Set<SectionKey> geometrySections,
        Set<ChunkKey> enteredChunks,
        Set<ChunkKey> retiredChunks,
        Set<SectionKey> enteredSections,
        Set<SectionKey> retiredSections
) {
    public TerrainResidencySnapshot {
        if (revision < 0L) {
            throw new IllegalArgumentException("terrain residency revision must not be negative");
        }
        residentChunks = immutableNonNullSet(residentChunks, "residentChunks");
        geometrySections = geometrySections instanceof ChunkGeometrySet
                ? geometrySections
                : immutableNonNullSet(geometrySections, "geometrySections");
        enteredChunks = immutableNonNullSet(enteredChunks, "enteredChunks");
        retiredChunks = immutableNonNullSet(retiredChunks, "retiredChunks");
        enteredSections = immutableNonNullSet(enteredSections, "enteredSections");
        retiredSections = immutableNonNullSet(retiredSections, "retiredSections");

        requireDisjoint(enteredChunks, retiredChunks, "chunk deltas");
        requireDisjoint(enteredSections, retiredSections, "section deltas");
        if (!residentChunks.containsAll(enteredChunks)) {
            throw new IllegalArgumentException("entered chunks must belong to the published resident set");
        }
        if (!geometrySections.containsAll(enteredSections)) {
            throw new IllegalArgumentException("entered sections must belong to the published geometry set");
        }
        if (!disjoint(residentChunks, retiredChunks)) {
            throw new IllegalArgumentException("retired chunks must not remain resident");
        }
        if (!disjoint(geometrySections, retiredSections)) {
            throw new IllegalArgumentException("retired sections must not remain live geometry");
        }
        if (!(geometrySections instanceof ChunkGeometrySet)) {
            for (SectionKey key : geometrySections) {
                if (!residentChunks.contains(key.chunkKey())) {
                    throw new IllegalArgumentException("geometry section is outside resident terrain: " + key);
                }
            }
        }
    }

    /**
     * Freezes geometry by chunk, reusing each already-immutable per-chunk set.
     * A 32-chunk view owns tens of thousands of sections but only a few
     * thousand columns; copying one hash entry per section on every streaming
     * publication was the dominant ACTIVE allocation and GC source.
     */
    public static TerrainResidencySnapshot fromChunkGeometry(
            TerrainResidencySnapshot previous,
            long revision,
            Set<ChunkKey> residentChunks,
            Map<ChunkKey, Set<SectionKey>> sectionsByChunk,
            Set<ChunkKey> enteredChunks,
            Set<ChunkKey> retiredChunks,
            Set<SectionKey> enteredSections,
            Set<SectionKey> retiredSections
    ) {
        Objects.requireNonNull(previous, "previous");
        Set<ChunkKey> immutableResidentChunks = immutableNonNullSet(residentChunks, "residentChunks");
        return new TerrainResidencySnapshot(
                revision,
                immutableResidentChunks,
                ChunkGeometrySet.copyOf(
                        previous.geometrySections(),
                        immutableResidentChunks,
                        sectionsByChunk,
                        enteredChunks,
                        retiredChunks,
                        enteredSections,
                        retiredSections
                ),
                enteredChunks,
                retiredChunks,
                enteredSections,
                retiredSections
        );
    }

    public static TerrainResidencySnapshot empty() {
        return new TerrainResidencySnapshot(0L, Set.of(), Set.of(), Set.of(), Set.of(), Set.of(), Set.of());
    }

    public boolean hasChunkMembershipDelta() {
        return !enteredChunks.isEmpty() || !retiredChunks.isEmpty();
    }

    public boolean hasGeometryDelta() {
        return !enteredSections.isEmpty() || !retiredSections.isEmpty();
    }

    private static <T> Set<T> immutableNonNullSet(Set<T> values, String name) {
        Objects.requireNonNull(values, name);
        for (T value : values) {
            Objects.requireNonNull(value, name + " element");
        }
        return Set.copyOf(values);
    }

    private static <T> void requireDisjoint(Set<T> left, Set<T> right, String name) {
        if (!disjoint(left, right)) {
            throw new IllegalArgumentException(name + " must be disjoint");
        }
    }

    private static <T> boolean disjoint(Set<T> left, Set<T> right) {
        Set<T> smaller = left.size() <= right.size() ? left : right;
        Set<T> larger = smaller == left ? right : left;
        for (T value : smaller) {
            if (larger.contains(value)) {
                return false;
            }
        }
        return true;
    }

    /** Immutable set facade backed by immutable per-chunk geometry sets. */
    private static final class ChunkGeometrySet extends AbstractSet<SectionKey> {
        private final Map<ChunkKey, Set<SectionKey>> sectionsByChunk;
        private final int size;

        private ChunkGeometrySet(Map<ChunkKey, Set<SectionKey>> sectionsByChunk, int size) {
            this.sectionsByChunk = sectionsByChunk;
            this.size = size;
        }

        private static ChunkGeometrySet copyOf(
                Set<SectionKey> previousGeometry,
                Set<ChunkKey> residentChunks,
                Map<ChunkKey, Set<SectionKey>> source,
                Set<ChunkKey> enteredChunks,
                Set<ChunkKey> retiredChunks,
                Set<SectionKey> enteredSections,
                Set<SectionKey> retiredSections
        ) {
            Objects.requireNonNull(previousGeometry, "previousGeometry");
            Objects.requireNonNull(source, "sectionsByChunk");
            LinkedHashMap<ChunkKey, Set<SectionKey>> retained;
            long sectionCount;
            LinkedHashSet<ChunkKey> changedChunks = new LinkedHashSet<>();
            if (previousGeometry instanceof ChunkGeometrySet previous) {
                retained = new LinkedHashMap<>(previous.sectionsByChunk);
                sectionCount = previous.size;
                changedChunks.addAll(enteredChunks);
                changedChunks.addAll(retiredChunks);
                enteredSections.forEach(section -> changedChunks.add(section.chunkKey()));
                retiredSections.forEach(section -> changedChunks.add(section.chunkKey()));
            } else {
                retained = new LinkedHashMap<>();
                sectionCount = 0L;
                changedChunks.addAll(residentChunks);
            }
            for (ChunkKey chunk : changedChunks) {
                Set<SectionKey> previous = retained.remove(chunk);
                if (previous != null) {
                    sectionCount -= previous.size();
                }
                if (!residentChunks.contains(chunk)) {
                    continue;
                }
                Set<SectionKey> sections = snapshotChunkSections(chunk, source);
                if (!sections.isEmpty()) {
                    retained.put(chunk, sections);
                    sectionCount += sections.size();
                }
            }
            if (sectionCount > Integer.MAX_VALUE) {
                throw new IllegalArgumentException("terrain geometry section count exceeds integer capacity");
            }
            return new ChunkGeometrySet(Collections.unmodifiableMap(retained), (int) sectionCount);
        }

        private static Set<SectionKey> snapshotChunkSections(
                ChunkKey chunk,
                Map<ChunkKey, Set<SectionKey>> source
        ) {
            Set<SectionKey> sections = immutableNonNullSet(
                    source.getOrDefault(chunk, Set.of()),
                    "sectionsByChunk[" + chunk + ']'
            );
            for (SectionKey section : sections) {
                if (!chunk.equals(section.chunkKey())) {
                    throw new IllegalArgumentException(
                            "geometry section belongs to a different chunk: " + section
                    );
                }
            }
            return sections;
        }

        @Override
        public Iterator<SectionKey> iterator() {
            Iterator<Set<SectionKey>> chunks = sectionsByChunk.values().iterator();
            return new Iterator<>() {
                private Iterator<SectionKey> sections = Collections.emptyIterator();

                @Override
                public boolean hasNext() {
                    while (!sections.hasNext() && chunks.hasNext()) {
                        sections = chunks.next().iterator();
                    }
                    return sections.hasNext();
                }

                @Override
                public SectionKey next() {
                    if (!hasNext()) {
                        throw new NoSuchElementException();
                    }
                    return sections.next();
                }
            };
        }

        @Override
        public int size() {
            return size;
        }

        @Override
        public boolean contains(Object candidate) {
            if (!(candidate instanceof SectionKey section)) {
                return false;
            }
            return sectionsByChunk.getOrDefault(section.chunkKey(), Set.of()).contains(section);
        }
    }
}
