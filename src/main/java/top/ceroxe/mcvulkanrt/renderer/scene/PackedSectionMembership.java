package top.ceroxe.mcvulkanrt.renderer.scene;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrays;
import it.unimi.dsi.fastutil.HashCommon;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.core.SectionPos;

import java.util.AbstractList;
import java.util.AbstractMap;
import java.util.AbstractSet;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.RandomAccess;
import java.util.Set;

/**
 * One immutable section-membership publication shared across renderer ownership boundaries.
 *
 * <p>The ordered {@link SectionKey} list remains the public identity and iteration contract, while
 * membership and chunk-column lookup use packed primitive coordinates. A real coverage change
 * therefore allocates one dense publication instead of independently rebuilding {@code SetN},
 * {@code HashSet}, {@code ChunkKey}, and per-column map graphs in visibility, extraction,
 * foreground, and native-admission consumers.</p>
 */
public final class PackedSectionMembership extends AbstractSet<SectionKey> {
    private static final long[] EMPTY_LONGS = new long[0];
    private static final SectionKey[] EMPTY_SECTION_KEYS = new SectionKey[0];
    private static final int MEMBERSHIP_PAGE_INDEX_BITS = 12;
    private static final int MEMBERSHIP_RADIX_BITS = 3;
    private static final int MEMBERSHIP_RADIX_SIZE = 1 << MEMBERSHIP_RADIX_BITS;
    private static final int MEMBERSHIP_RADIX_MASK = MEMBERSHIP_RADIX_SIZE - 1;
    private static final int MEMBERSHIP_RADIX_LEVELS = MEMBERSHIP_PAGE_INDEX_BITS / MEMBERSHIP_RADIX_BITS;
    private static final int MEMBERSHIP_PAGE_COUNT = 1 << MEMBERSHIP_PAGE_INDEX_BITS;
    private static final int MEMBERSHIP_PAGE_MASK = MEMBERSHIP_PAGE_COUNT - 1;
    private static final int COLUMN_DIRECTORY_BITS = 6;
    private static final int COLUMN_PAGE_BITS = 6;
    private static final int COLUMN_DIRECTORY_SIZE = 1 << COLUMN_DIRECTORY_BITS;
    private static final int COLUMN_PAGE_COUNT = 1 << (COLUMN_DIRECTORY_BITS + COLUMN_PAGE_BITS);
    private static final int COLUMN_PAGE_MASK = COLUMN_PAGE_COUNT - 1;
    private static final Comparator<SectionKey> CANONICAL_ORDER = Comparator
            .comparingInt(SectionKey::x)
            .thenComparingInt(SectionKey::y)
            .thenComparingInt(SectionKey::z);
    private static final ThreadLocal<Builder> CANONICAL_BUILDER =
            ThreadLocal.withInitial(() -> new Builder(16));
    private static final ThreadLocal<ColumnGroupingScratch> COLUMN_GROUPING_SCRATCH =
            ThreadLocal.withInitial(ColumnGroupingScratch::new);
    private static final PackedSectionMembership EMPTY = new PackedSectionMembership(
            new SectionKey[0], MembershipIndex.empty(), true, null
    );

    private final CanonicalKeys keyArray;
    private final List<SectionKey> orderedKeys;
    private final MembershipIndex membershipIndex;
    private final boolean canonicalOrder;
    private final ColumnIndex columnIndex;
    private final PackedSectionMembership predecessor;
    private final long[] enteredSections;
    private final long[] exitedSections;

    private PackedSectionMembership(
            SectionKey[] orderedKeys,
            MembershipIndex membershipIndex,
            boolean canonicalOrder,
            PackedSectionMembership reusableColumns
    ) {
        this(CanonicalKeys.base(orderedKeys), membershipIndex, canonicalOrder, reusableColumns, null, null, null);
    }

    private PackedSectionMembership(
            CanonicalKeys orderedKeys,
            MembershipIndex membershipIndex,
            boolean canonicalOrder,
            PackedSectionMembership reusableColumns,
            LongOpenHashSet affectedColumns
    ) {
        this(orderedKeys, membershipIndex, canonicalOrder, reusableColumns, affectedColumns, null, null);
    }

    private PackedSectionMembership(
            CanonicalKeys orderedKeys,
            MembershipIndex membershipIndex,
            boolean canonicalOrder,
            PackedSectionMembership reusableColumns,
            LongOpenHashSet affectedColumns,
            long[] enteredSections,
            long[] exitedSections
    ) {
        this.keyArray = orderedKeys;
        this.orderedKeys = orderedKeys;
        orderedKeys.owner = this;
        this.membershipIndex = membershipIndex;
        this.canonicalOrder = canonicalOrder;
        this.columnIndex = buildColumnIndex(
                orderedKeys, canonicalOrder, reusableColumns, membershipIndex, affectedColumns
        );
        this.predecessor = enteredSections == null || exitedSections == null ? null : reusableColumns;
        this.enteredSections = enteredSections == null ? EMPTY_LONGS : enteredSections;
        this.exitedSections = exitedSections == null ? EMPTY_LONGS : exitedSections;
    }

    public static PackedSectionMembership empty() {
        return EMPTY;
    }

    /** Freezes a duplicate-free collection while preserving its iteration order. */
    public static PackedSectionMembership copyOf(Collection<SectionKey> source) {
        return copyOf(source, null);
    }

    /**
     * Freezes a duplicate-free collection and reuses unchanged vertical column payloads from the
     * preceding publication when its chunk index has already been materialized.
     */
    public static PackedSectionMembership copyOf(
            Collection<SectionKey> source,
            PackedSectionMembership reusableColumns
    ) {
        Objects.requireNonNull(source, "source");
        if (source instanceof PackedSectionMembership packed) {
            return packed;
        }
        if (source instanceof CanonicalKeys canonicalKeys && canonicalKeys.owner != null) {
            return canonicalKeys.owner;
        }
        return freeze(source, false, false, reusableColumns);
    }

    /** Freezes first-occurrence membership in canonical renderer spatial order. */
    public static PackedSectionMembership canonicalDistinct(Collection<SectionKey> source) {
        return canonicalDistinct(source, null);
    }

    public static PackedSectionMembership canonicalDistinct(
            Collection<SectionKey> source,
            PackedSectionMembership reusableColumns
    ) {
        Objects.requireNonNull(source, "source");
        if (source instanceof PackedSectionMembership packed && packed.canonicalOrder) {
            return packed;
        }
        if (source instanceof CanonicalKeys canonicalKeys
                && canonicalKeys.owner != null
                && canonicalKeys.owner.canonicalOrder) {
            return canonicalKeys.owner;
        }
        if (reusableColumns == null) {
            return freeze(source, true, true, null);
        }
        Builder builder = CANONICAL_BUILDER.get().reset(source.size());
        for (SectionKey key : source) {
            SectionKey nonNullKey = Objects.requireNonNull(key, "section membership key");
            builder.addPacked(packSection(nonNullKey));
        }
        return builder.buildCanonical(reusableColumns);
    }

    private static PackedSectionMembership freeze(
            Collection<SectionKey> source,
            boolean discardDuplicates,
            boolean canonical,
            PackedSectionMembership reusableColumns
    ) {
        if (source.isEmpty()) {
            return EMPTY;
        }
        SectionKey[] copied = new SectionKey[source.size()];
        int copiedSize = 0;
        LongOpenHashSet packed = new LongOpenHashSet(source.size());
        for (SectionKey key : source) {
            SectionKey nonNullKey = Objects.requireNonNull(key, "section membership key");
            if (!packed.add(packSection(nonNullKey))) {
                if (discardDuplicates) {
                    continue;
                }
                throw new IllegalArgumentException("section membership must not contain duplicates: " + nonNullKey);
            }
            copied[copiedSize++] = nonNullKey;
        }
        if (copiedSize == 0) {
            return EMPTY;
        }
        if (copiedSize != copied.length) {
            copied = Arrays.copyOf(copied, copiedSize);
        }
        if (reusableColumns != null && copiedSize == reusableColumns.size()) {
            boolean unchanged = canonical && reusableColumns.canonicalOrder;
            if (unchanged) {
                for (SectionKey key : copied) {
                    if (!reusableColumns.containsPacked(packSection(key))) {
                        unchanged = false;
                        break;
                    }
                }
            } else if (!canonical && !reusableColumns.canonicalOrder) {
                unchanged = true;
                for (int index = 0; index < copied.length; index++) {
                    if (!copied[index].equals(reusableColumns.keyArray.get(index))) {
                        unchanged = false;
                        break;
                    }
                }
            }
            if (unchanged) {
                return reusableColumns;
            }
        }
        if (canonical) {
            Arrays.sort(copied, CANONICAL_ORDER);
            if (reusableColumns != null && reusableColumns.canonicalOrder) {
                int previousIndex = 0;
                for (int index = 0; index < copied.length; index++) {
                    SectionKey key = copied[index];
                    while (previousIndex < reusableColumns.keyArray.size()
                            && CANONICAL_ORDER.compare(
                                    reusableColumns.keyArray.get(previousIndex), key
                            ) < 0) {
                        previousIndex++;
                    }
                    if (previousIndex < reusableColumns.keyArray.size()
                            && reusableColumns.keyArray.get(previousIndex).equals(key)) {
                        copied[index] = reusableColumns.keyArray.get(previousIndex);
                    }
                }
            }
        }
        MembershipIndex index = reusableColumns != null && canonical
                ? MembershipIndex.delta(reusableColumns, copied)
                : MembershipIndex.base(packed);
        return new PackedSectionMembership(copied, index, canonical, reusableColumns);
    }

    /** Starts a primitive section-node publication with no intermediate SectionKey collection. */
    public static Builder builder(int expectedSections) {
        return new Builder(expectedSections);
    }

    /** Filters one publication without rebuilding identities retained by the result. */
    public PackedSectionMembership intersect(Set<SectionKey> retainedSections) {
        Objects.requireNonNull(retainedSections, "retainedSections");
        if (isEmpty() || retainedSections.isEmpty()) {
            return EMPTY;
        }
        SectionKey[] retained = null;
        int retainedSize = 0;
        for (int index = 0; index < keyArray.size(); index++) {
            SectionKey key = keyArray.get(index);
            if (retainedSections.contains(key)) {
                if (retained != null) {
                    retained[retainedSize++] = key;
                }
            } else if (retained == null) {
                retained = new SectionKey[keyArray.size() - 1];
                for (int copiedIndex = 0; copiedIndex < index; copiedIndex++) {
                    retained[copiedIndex] = keyArray.get(copiedIndex);
                }
                retainedSize = index;
            }
        }
        if (retained == null) {
            return this;
        }
        if (retainedSize == 0) {
            return EMPTY;
        }
        if (retainedSize != retained.length) {
            retained = Arrays.copyOf(retained, retainedSize);
        }
        LongOpenHashSet packed = new LongOpenHashSet(retainedSize);
        for (SectionKey key : retained) {
            packed.add(packSection(key));
        }
        return new PackedSectionMembership(
                retained,
                canonicalOrder
                        ? MembershipIndex.delta(this, retained)
                        : MembershipIndex.base(packed),
                canonicalOrder,
                this
        );
    }

    public List<SectionKey> orderedKeys() {
        return orderedKeys;
    }

    /** Returns the canonical position owned by this publication without a generic-list fallback. */
    public int canonicalIndex(SectionKey key) {
        Objects.requireNonNull(key, "key");
        if (!canonicalOrder) {
            throw new IllegalStateException("canonical index requires canonical membership");
        }
        return keyArray.indexOfCanonical(key);
    }

    public boolean canonicalOrder() {
        return canonicalOrder;
    }

    /** Immutable primitive-backed view of the chunk columns represented by this publication. */
    public Set<ChunkKey> chunkColumns() {
        return columnIndex.chunkColumns;
    }

    /** Immutable map view used by extraction workers to select a column's vertical section ticket. */
    public Map<ChunkKey, Set<SectionKey>> sectionsByChunk() {
        return columnIndex.sectionsByChunk;
    }

    public Set<SectionKey> sectionsInChunk(ChunkKey chunkKey) {
        Objects.requireNonNull(chunkKey, "chunkKey");
        return sectionsInChunk(chunkKey.x(), chunkKey.z());
    }

    /** Fixed-cost primitive column lookup for camera-ring probes that do not own a ChunkKey. */
    public Set<SectionKey> sectionsInChunk(int chunkX, int chunkZ) {
        Set<SectionKey> sections = columnIndex.column(packChunk(chunkX, chunkZ));
        return sections == null ? Set.of() : sections;
    }

    public boolean containsChunk(ChunkKey chunkKey) {
        Objects.requireNonNull(chunkKey, "chunkKey");
        return containsChunk(chunkKey.x(), chunkKey.z());
    }

    /** Fixed-cost primitive counterpart to {@link #containsChunk(ChunkKey)}. */
    public boolean containsChunk(int chunkX, int chunkZ) {
        return columnIndex.containsColumn(packChunk(chunkX, chunkZ));
    }

    @Override
    public Iterator<SectionKey> iterator() {
        return orderedKeys.iterator();
    }

    @Override
    public int size() {
        return orderedKeys.size();
    }

    @Override
    public boolean contains(Object candidate) {
        return candidate instanceof SectionKey key && membershipIndex.contains(packSection(key));
    }

    @Override
    public boolean containsAll(Collection<?> candidates) {
        Objects.requireNonNull(candidates, "candidates");
        if (candidates == this) {
            return true;
        }
        if (candidates.size() > size()) {
            return false;
        }
        for (Object candidate : candidates) {
            if (!contains(candidate)) {
                return false;
            }
        }
        return true;
    }

    public boolean containsPacked(long packedSection) {
        return membershipIndex.contains(packedSection);
    }

    /**
     * Publishes one canonical membership addition with structural sharing.
     *
     * <p>Lifecycle owners already know the exact key whose state changed. Re-scanning and
     * re-hashing their complete slot table to publish that fact turns gradual warmup into
     * quadratic allocation. This operation copies only affected spatial, membership and column
     * pages while retaining every unrelated page by identity.</p>
     */
    public PackedSectionMembership withAdded(SectionKey sectionKey) {
        Objects.requireNonNull(sectionKey, "sectionKey");
        long packed = packSection(sectionKey);
        if (containsPacked(packed)) {
            return this;
        }
        LongOpenHashSet entered = new LongOpenHashSet(1);
        entered.add(packed);
        long[] enteredPacked = new long[]{packed};
        CanonicalKeys nextKeys = CanonicalKeys.delta(keyArray, enteredPacked, null);
        LongOpenHashSet affectedColumns = new LongOpenHashSet(1);
        affectedColumns.add(packChunk(sectionKey.x(), sectionKey.z()));
        return new PackedSectionMembership(
                nextKeys,
                MembershipIndex.delta(membershipIndex, entered, null, nextKeys),
                true,
                this,
                affectedColumns,
                enteredPacked,
                EMPTY_LONGS
        );
    }

    /** Publishes one canonical membership removal with the same COW ownership contract. */
    public PackedSectionMembership without(SectionKey sectionKey) {
        Objects.requireNonNull(sectionKey, "sectionKey");
        long packed = packSection(sectionKey);
        if (!containsPacked(packed)) {
            return this;
        }
        LongOpenHashSet exited = new LongOpenHashSet(1);
        exited.add(packed);
        CanonicalKeys nextKeys = CanonicalKeys.delta(keyArray, EMPTY_LONGS, exited);
        if (nextKeys.isEmpty()) {
            return EMPTY;
        }
        LongOpenHashSet affectedColumns = new LongOpenHashSet(1);
        affectedColumns.add(packChunk(sectionKey.x(), sectionKey.z()));
        return new PackedSectionMembership(
                nextKeys,
                MembershipIndex.delta(membershipIndex, null, exited, nextKeys),
                true,
                this,
                affectedColumns,
                EMPTY_LONGS,
                new long[]{packed}
        );
    }

    /**
     * Publishes one exact lifecycle delta without reconstructing the complete membership.
     *
     * <p>The caller already owns authoritative entered/retired facts. Re-enumerating every
     * retained section to rediscover that delta defeats persistent-scene ownership and creates
     * humongous hash-table allocations as the camera window grows. This path validates the
     * producer contract, then updates only affected canonical, lookup, and chunk-column pages.</p>
     */
    public PackedSectionMembership withDelta(
            Collection<SectionKey> enteredSections,
            Collection<SectionKey> retiredSections
    ) {
        Objects.requireNonNull(enteredSections, "enteredSections");
        Objects.requireNonNull(retiredSections, "retiredSections");
        if (enteredSections.isEmpty() && retiredSections.isEmpty()) {
            return this;
        }

        LongOpenHashSet entered = enteredSections.isEmpty()
                ? null
                : new LongOpenHashSet(enteredSections.size());
        long[] enteredPacked = new long[enteredSections.size()];
        LongOpenHashSet affectedColumns = new LongOpenHashSet(
                enteredSections.size() + retiredSections.size()
        );
        int enteredIndex = 0;
        for (SectionKey key : enteredSections) {
            Objects.requireNonNull(key, "entered section");
            long packed = packSection(key);
            if (containsPacked(packed) || !entered.add(packed)) {
                throw new IllegalArgumentException("entered section is already present or duplicated: " + key);
            }
            enteredPacked[enteredIndex++] = packed;
            affectedColumns.add(packChunk(key.x(), key.z()));
        }

        LongOpenHashSet exited = retiredSections.isEmpty()
                ? null
                : new LongOpenHashSet(retiredSections.size());
        for (SectionKey key : retiredSections) {
            Objects.requireNonNull(key, "retired section");
            long packed = packSection(key);
            if (!containsPacked(packed) || !exited.add(packed)) {
                throw new IllegalArgumentException("retired section is absent or duplicated: " + key);
            }
            if (entered != null && entered.contains(packed)) {
                throw new IllegalArgumentException("section cannot enter and retire in one publication: " + key);
            }
            affectedColumns.add(packChunk(key.x(), key.z()));
        }

        LongArrays.quickSort(enteredPacked, PackedSectionMembership::comparePackedSections);
        CanonicalKeys nextKeys = CanonicalKeys.delta(keyArray, enteredPacked, exited);
        int expectedSize = Math.addExact(size(), enteredPacked.length) - retiredSections.size();
        if (nextKeys.size() != expectedSize) {
            throw new IllegalStateException("persistent section delta produced inconsistent membership");
        }
        if (nextKeys.isEmpty()) {
            return EMPTY;
        }
        return new PackedSectionMembership(
                nextKeys,
                MembershipIndex.delta(membershipIndex, entered, exited, nextKeys),
                true,
                this,
                affectedColumns,
                enteredPacked,
                sortedPacked(exited)
        );
    }

    /**
     * Proves an already-validated subset relation across one immutable generation transition.
     *
     * <p>This is the renderer equivalent of GPUScene generation ownership: the previous relation
     * remains true unless the subset enters a key absent from the new superset, or the superset
     * retires a key still present in the new subset. The proof therefore touches only publication
     * deltas. Collections assembled outside this publication chain cannot use this fast path and
     * must still receive a complete validation at their ownership boundary.</p>
     */
    public boolean provesSubsetTransition(
            PackedSectionMembership superset,
            PackedSectionMembership previousSubset,
            PackedSectionMembership previousSuperset
    ) {
        Objects.requireNonNull(superset, "superset");
        Objects.requireNonNull(previousSubset, "previousSubset");
        Objects.requireNonNull(previousSuperset, "previousSuperset");
        if (this == superset) {
            return true;
        }
        if (this != previousSubset && predecessor != previousSubset) {
            return false;
        }
        if (superset != previousSuperset && superset.predecessor != previousSuperset) {
            return false;
        }
        if (this != previousSubset) {
            for (long entered : enteredSections) {
                if (!superset.containsPacked(entered)) {
                    return false;
                }
            }
        }
        if (superset != previousSuperset) {
            for (long exited : superset.exitedSections) {
                if (containsPacked(exited)) {
                    return false;
                }
            }
        }
        return true;
    }

    /**
     * Advances an exact intersection count across one immutable publication transition.
     *
     * <p>Both owners already publish entered/exited facts. Re-enumerating either complete set to
     * rediscover their overlap makes gradual BLAS admission quadratic in the foreground size.
     * Applying the two deltas in producer order preserves the exact count while touching only
     * changed section identities. A negative return means that either input did not descend
     * directly from the supplied publication, so an external caller must perform full validation.</p>
     */
    public int transitionIntersectionCount(
            PackedSectionMembership other,
            PackedSectionMembership previousThis,
            PackedSectionMembership previousOther,
            int previousIntersectionCount
    ) {
        Objects.requireNonNull(other, "other");
        Objects.requireNonNull(previousThis, "previousThis");
        Objects.requireNonNull(previousOther, "previousOther");
        if (previousIntersectionCount < 0
                || previousIntersectionCount > Math.min(previousThis.size(), previousOther.size())) {
            throw new IllegalArgumentException("previous intersection count is outside publication bounds");
        }
        if ((this != previousThis && predecessor != previousThis)
                || (other != previousOther && other.predecessor != previousOther)) {
            return -1;
        }

        int nextCount = previousIntersectionCount;
        if (this != previousThis) {
            for (long exited : exitedSections) {
                if (previousOther.containsPacked(exited)) {
                    nextCount--;
                }
            }
            for (long entered : enteredSections) {
                if (previousOther.containsPacked(entered)) {
                    nextCount++;
                }
            }
        }
        if (other != previousOther) {
            for (long exited : other.exitedSections) {
                if (containsPacked(exited)) {
                    nextCount--;
                }
            }
            for (long entered : other.enteredSections) {
                if (containsPacked(entered)) {
                    nextCount++;
                }
            }
        }
        if (nextCount < 0 || nextCount > Math.min(size(), other.size())) {
            throw new IllegalStateException("publication deltas produced an invalid intersection count");
        }
        return nextCount;
    }

    /** Returns a canonical index without traversing the publication as a generic list. */
    public static int canonicalIndex(List<SectionKey> keys, SectionKey key) {
        Objects.requireNonNull(keys, "keys");
        Objects.requireNonNull(key, "key");
        return keys instanceof CanonicalKeys canonicalKeys
                ? canonicalKeys.indexOfCanonical(key)
                : Integer.MIN_VALUE;
    }

    /**
     * Primitive visibility builder. Section identities are materialized only after a real
     * membership delta, and retained coordinates reuse the preceding canonical identities.
     */
    public static final class Builder {
        private long[] packedSections;
        private final LongOpenHashSet membership;
        private int size;
        private boolean built;

        private Builder(int expectedSections) {
            if (expectedSections < 0) {
                throw new IllegalArgumentException("expected section count must not be negative");
            }
            packedSections = new long[expandedCapacity(0, expectedSections)];
            membership = new LongOpenHashSet(expectedSections);
        }

        public Builder reset(int expectedSections) {
            if (expectedSections < 0) {
                throw new IllegalArgumentException("expected section count must not be negative");
            }
            membership.clear();
            size = 0;
            built = false;
            if (expectedSections > packedSections.length) {
                packedSections = new long[expandedCapacity(packedSections.length, expectedSections)];
            }
            return this;
        }

        public boolean addPacked(long packedSection) {
            ensureMutable();
            if (!membership.add(packedSection)) {
                return false;
            }
            if (size == packedSections.length) {
                packedSections = Arrays.copyOf(
                        packedSections,
                        expandedCapacity(packedSections.length, Math.addExact(size, 1))
                );
            }
            packedSections[size++] = packedSection;
            return true;
        }

        private static int expandedCapacity(int currentCapacity, int requiredCapacity) {
            if (requiredCapacity <= currentCapacity) {
                return currentCapacity;
            }
            /*
             * Builders are persistent publication scratch, so an exact-size
             * resize converts gradual scene convergence into one new long[]
             * for every higher watermark. Power-of-two growth amortizes those
             * transitions while keeping the retained scratch bounded by less
             * than twice the observed stage membership.
             */
            int minimumCapacity = Math.max(16, requiredCapacity);
            int expanded = HashCommon.nextPowerOfTwo(minimumCapacity);
            if (expanded <= 0) {
                throw new IllegalArgumentException("section membership capacity is too large: " + requiredCapacity);
            }
            return expanded;
        }

        public boolean add(SectionKey sectionKey) {
            Objects.requireNonNull(sectionKey, "sectionKey");
            return addPacked(packSection(sectionKey));
        }

        public int size() {
            return size;
        }

        public PackedSectionMembership buildCanonical(PackedSectionMembership previous) {
            ensureMutable();
            built = true;
            if (size == 0) {
                return EMPTY;
            }
            if (previous != null && previous.canonicalOrder && size == previous.size()) {
                boolean unchanged = true;
                for (int index = 0; index < size; index++) {
                    if (!previous.containsPacked(packedSections[index])) {
                        unchanged = false;
                        break;
                    }
                }
                if (unchanged) {
                    return previous;
                }
            }

            if (previous == null || !previous.canonicalOrder) {
                long[] canonicalPacked = size == packedSections.length
                        ? packedSections
                        : Arrays.copyOf(packedSections, size);
                LongArrays.quickSort(canonicalPacked, PackedSectionMembership::comparePackedSections);
                SectionKey[] canonicalKeys = new SectionKey[size];
                for (int index = 0; index < size; index++) {
                    long packed = canonicalPacked[index];
                    canonicalKeys[index] = new SectionKey(
                            SectionPos.x(packed), SectionPos.y(packed), SectionPos.z(packed)
                    );
                }
                return new PackedSectionMembership(
                        canonicalKeys,
                        MembershipIndex.baseFromKeys(CanonicalKeys.base(canonicalKeys)),
                        true,
                        null
                );
            }

            int enteredCount = 0;
            for (int index = 0; index < size; index++) {
                if (!previous.containsPacked(packedSections[index])) {
                    enteredCount++;
                }
            }
            long[] enteredPacked = new long[enteredCount];
            LongOpenHashSet entered = enteredCount == 0 ? null : new LongOpenHashSet(enteredCount);
            int enteredIndex = 0;
            for (int index = 0; index < size; index++) {
                long packed = packedSections[index];
                if (!previous.containsPacked(packed)) {
                    enteredPacked[enteredIndex++] = packed;
                    entered.add(packed);
                }
            }
            LongArrays.quickSort(enteredPacked, PackedSectionMembership::comparePackedSections);

            int exitedCount = previous.size() + enteredCount - size;
            LongOpenHashSet exited = exitedCount == 0 ? null : new LongOpenHashSet(exitedCount);
            if (exited != null) {
                for (SectionKey key : previous.keyArray) {
                    long packed = packSection(key);
                    if (!membership.contains(packed)) {
                        exited.add(packed);
                    }
                }
            }

            CanonicalKeys canonicalKeys = CanonicalKeys.delta(previous.keyArray, enteredPacked, exited);
            if (canonicalKeys.size() != size) {
                throw new IllegalStateException("persistent section merge produced inconsistent membership");
            }
            LongOpenHashSet affectedColumns = new LongOpenHashSet(
                    (entered == null ? 0 : entered.size()) + (exited == null ? 0 : exited.size())
            );
            if (entered != null) {
                LongIterator iterator = entered.iterator();
                while (iterator.hasNext()) {
                    long packed = iterator.nextLong();
                    affectedColumns.add(packChunk(SectionPos.x(packed), SectionPos.z(packed)));
                }
            }
            if (exited != null) {
                LongIterator iterator = exited.iterator();
                while (iterator.hasNext()) {
                    long packed = iterator.nextLong();
                    affectedColumns.add(packChunk(SectionPos.x(packed), SectionPos.z(packed)));
                }
            }
            return new PackedSectionMembership(
                    canonicalKeys,
                    MembershipIndex.delta(previous.membershipIndex, entered, exited, canonicalKeys),
                    true,
                    previous,
                    affectedColumns,
                    enteredPacked,
                    sortedPacked(exited)
            );
        }

        private void ensureMutable() {
            if (built) {
                throw new IllegalStateException("packed section builder already published");
            }
        }
    }

    private static int comparePackedSections(long left, long right) {
        int comparison = Integer.compare(SectionPos.x(left), SectionPos.x(right));
        if (comparison != 0) {
            return comparison;
        }
        comparison = Integer.compare(SectionPos.y(left), SectionPos.y(right));
        return comparison != 0
                ? comparison
                : Integer.compare(SectionPos.z(left), SectionPos.z(right));
    }

    private static int compareSectionToPacked(SectionKey left, long right) {
        int comparison = Integer.compare(left.x(), SectionPos.x(right));
        if (comparison != 0) {
            return comparison;
        }
        comparison = Integer.compare(left.y(), SectionPos.y(right));
        return comparison != 0 ? comparison : Integer.compare(left.z(), SectionPos.z(right));
    }

    private static SectionKey keyFromPacked(long packed) {
        return new SectionKey(SectionPos.x(packed), SectionPos.y(packed), SectionPos.z(packed));
    }

    private static long[] sortedPacked(LongOpenHashSet keys) {
        if (keys == null || keys.isEmpty()) {
            return EMPTY_LONGS;
        }
        long[] packed = keys.toLongArray();
        LongArrays.quickSort(packed, PackedSectionMembership::comparePackedSections);
        return packed;
    }

    /** Persistent canonical x-slices; a camera delta replaces only affected spatial pages. */
    private static final class CanonicalKeys extends AbstractList<SectionKey> implements RandomAccess {
        private PackedSectionMembership owner;
        private final int[] sectionXs;
        private final SectionKey[][] slices;
        private final int[] offsets;
        private final int size;

        private CanonicalKeys(int[] sectionXs, SectionKey[][] slices) {
            this.sectionXs = sectionXs;
            this.slices = slices;
            this.offsets = new int[slices.length + 1];
            int total = 0;
            for (int index = 0; index < slices.length; index++) {
                offsets[index] = total;
                total += slices[index].length;
            }
            offsets[slices.length] = total;
            size = total;
        }

        private static CanonicalKeys base(SectionKey[] keys) {
            if (keys.length == 0) {
                return new CanonicalKeys(new int[0], new SectionKey[0][]);
            }
            int sliceCount = 1;
            for (int index = 1; index < keys.length; index++) {
                if (keys[index].x() != keys[index - 1].x()) {
                    sliceCount++;
                }
            }
            int[] xs = new int[sliceCount];
            SectionKey[][] slices = new SectionKey[sliceCount][];
            int start = 0;
            int slice = 0;
            while (start < keys.length) {
                int end = start + 1;
                while (end < keys.length && keys[end].x() == keys[start].x()) {
                    end++;
                }
                xs[slice] = keys[start].x();
                slices[slice] = Arrays.copyOfRange(keys, start, end);
                slice++;
                start = end;
            }
            return new CanonicalKeys(xs, slices);
        }

        private static CanonicalKeys delta(
                CanonicalKeys previous,
                long[] enteredPacked,
                LongOpenHashSet exited
        ) {
            LongOpenHashSet affectedXs = new LongOpenHashSet();
            for (long packed : enteredPacked) {
                affectedXs.add(SectionPos.x(packed));
            }
            if (exited != null) {
                LongIterator iterator = exited.iterator();
                while (iterator.hasNext()) {
                    affectedXs.add(SectionPos.x(iterator.nextLong()));
                }
            }
            int[] enteredXs = new int[enteredPacked.length];
            int enteredXCount = 0;
            int lastX = Integer.MIN_VALUE;
            for (long packed : enteredPacked) {
                int x = SectionPos.x(packed);
                if (enteredXCount == 0 || x != lastX) {
                    enteredXs[enteredXCount++] = x;
                    lastX = x;
                }
            }
            int[] candidateXs = new int[previous.sectionXs.length + enteredXCount];
            int previousX = 0;
            int enteredX = 0;
            int candidateCount = 0;
            while (previousX < previous.sectionXs.length || enteredX < enteredXCount) {
                if (previousX >= previous.sectionXs.length) {
                    candidateXs[candidateCount++] = enteredXs[enteredX++];
                } else if (enteredX >= enteredXCount) {
                    candidateXs[candidateCount++] = previous.sectionXs[previousX++];
                } else if (previous.sectionXs[previousX] < enteredXs[enteredX]) {
                    candidateXs[candidateCount++] = previous.sectionXs[previousX++];
                } else if (previous.sectionXs[previousX] > enteredXs[enteredX]) {
                    candidateXs[candidateCount++] = enteredXs[enteredX++];
                } else {
                    candidateXs[candidateCount++] = previous.sectionXs[previousX++];
                    enteredX++;
                }
            }
            int[] nextXs = new int[candidateCount];
            SectionKey[][] nextSlices = new SectionKey[candidateCount][];
            int nextCount = 0;
            int enteredStart = 0;
            for (int candidateIndex = 0; candidateIndex < candidateCount; candidateIndex++) {
                int x = candidateXs[candidateIndex];
                while (enteredStart < enteredPacked.length && SectionPos.x(enteredPacked[enteredStart]) < x) {
                    enteredStart++;
                }
                int enteredEnd = enteredStart;
                while (enteredEnd < enteredPacked.length && SectionPos.x(enteredPacked[enteredEnd]) == x) {
                    enteredEnd++;
                }
                int previousSlice = Arrays.binarySearch(previous.sectionXs, x);
                SectionKey[] oldSlice = previousSlice < 0 ? EMPTY_SECTION_KEYS : previous.slices[previousSlice];
                SectionKey[] nextSlice;
                if (!affectedXs.contains(x)) {
                    nextSlice = oldSlice;
                } else {
                    int retained = 0;
                    for (SectionKey key : oldSlice) {
                        if (exited == null || !exited.contains(packSection(key))) {
                            retained++;
                        }
                    }
                    nextSlice = new SectionKey[retained + enteredEnd - enteredStart];
                    int oldIndex = 0;
                    int newIndex = enteredStart;
                    int output = 0;
                    while (oldIndex < oldSlice.length || newIndex < enteredEnd) {
                        while (oldIndex < oldSlice.length
                                && exited != null
                                && exited.contains(packSection(oldSlice[oldIndex]))) {
                            oldIndex++;
                        }
                        if (oldIndex >= oldSlice.length && newIndex >= enteredEnd) {
                            break;
                        }
                        if (oldIndex >= oldSlice.length) {
                            nextSlice[output++] = keyFromPacked(enteredPacked[newIndex++]);
                        } else if (newIndex >= enteredEnd) {
                            nextSlice[output++] = oldSlice[oldIndex++];
                        } else if (compareSectionToPacked(oldSlice[oldIndex], enteredPacked[newIndex]) < 0) {
                            nextSlice[output++] = oldSlice[oldIndex++];
                        } else {
                            nextSlice[output++] = keyFromPacked(enteredPacked[newIndex++]);
                        }
                    }
                }
                if (nextSlice.length > 0) {
                    nextXs[nextCount] = x;
                    nextSlices[nextCount] = nextSlice;
                    nextCount++;
                }
                enteredStart = enteredEnd;
            }
            return new CanonicalKeys(
                    Arrays.copyOf(nextXs, nextCount),
                    Arrays.copyOf(nextSlices, nextCount)
            );
        }

        @Override
        public SectionKey get(int index) {
            if (index < 0 || index >= size) {
                throw new IndexOutOfBoundsException(index);
            }
            int slice = Arrays.binarySearch(offsets, index);
            if (slice < 0) {
                slice = -slice - 2;
            } else if (slice == slices.length) {
                slice--;
            }
            return slices[slice][index - offsets[slice]];
        }

        @Override
        public int size() {
            return size;
        }

        private int indexOfCanonical(SectionKey key) {
            int slice = Arrays.binarySearch(sectionXs, key.x());
            if (slice < 0) {
                return -1;
            }
            SectionKey[] candidates = slices[slice];
            int low = 0;
            int high = candidates.length - 1;
            while (low <= high) {
                int middle = (low + high) >>> 1;
                SectionKey candidate = candidates[middle];
                int comparison = Integer.compare(candidate.y(), key.y());
                if (comparison == 0) {
                    comparison = Integer.compare(candidate.z(), key.z());
                }
                if (comparison < 0) {
                    low = middle + 1;
                } else if (comparison > 0) {
                    high = middle - 1;
                } else {
                    return offsets[slice] + middle;
                }
            }
            return -1;
        }

        @Override
        public Iterator<SectionKey> iterator() {
            return new Iterator<>() {
                private int slice;
                private int index;

                @Override
                public boolean hasNext() {
                    return slice < slices.length;
                }

                @Override
                public SectionKey next() {
                    if (!hasNext()) {
                        throw new NoSuchElementException();
                    }
                    SectionKey key = slices[slice][index++];
                    if (index == slices[slice].length) {
                        slice++;
                        index = 0;
                    }
                    return key;
                }
            };
        }

        private SectionKey[] columnKeys(int x, int z) {
            int slice = Arrays.binarySearch(sectionXs, x);
            if (slice < 0) {
                return EMPTY_SECTION_KEYS;
            }
            SectionKey[] source = slices[slice];
            int count = 0;
            for (SectionKey key : source) {
                if (key.z() == z) {
                    count++;
                }
            }
            if (count == 0) {
                return EMPTY_SECTION_KEYS;
            }
            SectionKey[] result = new SectionKey[count];
            int index = 0;
            for (SectionKey key : source) {
                if (key.z() == z) {
                    result[index++] = key;
                }
            }
            return result;
        }
    }

    /**
     * Immutable bounded-depth radix page table with structural sharing between generations.
     *
     * <p>A flat two-level table cloned two 64-reference arrays for every one-page change. Camera
     * traversal produces many such small deltas, so the directory copies themselves became a
     * material source of GC pauses. Four 8-way levels retain the same fixed-cost lookup while a
     * one-page successor copies only the nodes on that page's path. Empty subtrees collapse to one
     * shared singleton and every untouched branch remains owned by its preceding generation.</p>
     */
    private static final class MembershipIndex {
        private final MembershipDirectory root;

        private MembershipIndex(MembershipDirectory root) {
            this.root = root;
        }

        private static MembershipIndex empty() {
            return new MembershipIndex(MembershipDirectory.EMPTY);
        }

        private static MembershipIndex base(LongOpenHashSet keys) {
            int[] counts = new int[MEMBERSHIP_PAGE_COUNT];
            LongIterator iterator = keys.iterator();
            while (iterator.hasNext()) {
                counts[pageIndex(iterator.nextLong())]++;
            }
            MembershipDirectory root = MembershipDirectory.mutableRoot();
            for (int page = 0; page < counts.length; page++) {
                if (counts[page] == 0) {
                    continue;
                }
                root.installMutable(page, new long[counts[page]]);
                counts[page] = 0;
            }
            iterator = keys.iterator();
            while (iterator.hasNext()) {
                long packed = iterator.nextLong();
                int page = pageIndex(packed);
                long[] values = root.page(page);
                values[counts[page]++] = packed;
            }
            for (int pageIndex = 0; pageIndex < counts.length; pageIndex++) {
                if (counts[pageIndex] != 0) {
                    Arrays.sort(root.page(pageIndex));
                }
            }
            return new MembershipIndex(root);
        }

        private static MembershipIndex baseFromKeys(Collection<SectionKey> keys) {
            LongOpenHashSet packed = new LongOpenHashSet(keys.size());
            for (SectionKey key : keys) {
                packed.add(packSection(key));
            }
            return base(packed);
        }

        private static MembershipIndex delta(
                PackedSectionMembership previous,
                SectionKey[] nextKeys
        ) {
            LongOpenHashSet entered = null;
            for (SectionKey key : nextKeys) {
                long packed = packSection(key);
                if (!previous.containsPacked(packed)) {
                    if (entered == null) {
                        entered = new LongOpenHashSet();
                    }
                    entered.add(packed);
                }
            }
            LongOpenHashSet exited = null;
            int nextIndex = 0;
            for (SectionKey key : previous.keyArray) {
                while (nextIndex < nextKeys.length
                        && CANONICAL_ORDER.compare(nextKeys[nextIndex], key) < 0) {
                    nextIndex++;
                }
                if (nextIndex >= nextKeys.length || !nextKeys[nextIndex].equals(key)) {
                    if (exited == null) {
                        exited = new LongOpenHashSet();
                    }
                    exited.add(packSection(key));
                }
            }
            return delta(
                    previous.membershipIndex,
                    entered,
                    exited,
                    CanonicalKeys.base(nextKeys)
            );
        }

        private static MembershipIndex delta(
                MembershipIndex previous,
                LongOpenHashSet entered,
                LongOpenHashSet exited,
                Collection<SectionKey> canonicalKeys
        ) {
            if ((entered == null || entered.isEmpty()) && (exited == null || exited.isEmpty())) {
                return previous;
            }
            Long2ObjectLinkedOpenHashMap<LongOpenHashSet> enteredByPage = groupByPage(entered);
            Long2ObjectLinkedOpenHashMap<LongOpenHashSet> exitedByPage = groupByPage(exited);
            LongOpenHashSet affectedPages = new LongOpenHashSet(
                    enteredByPage.size() + exitedByPage.size()
            );
            affectedPages.addAll(enteredByPage.keySet());
            affectedPages.addAll(exitedByPage.keySet());

            MembershipDirectory root = previous.root;
            LongIterator pages = affectedPages.iterator();
            while (pages.hasNext()) {
                int page = (int) pages.nextLong();
                long[] previousPage = previous.page(page);
                long[] nextPage = applyPageDelta(
                        previousPage,
                        enteredByPage.get(page),
                        exitedByPage.get(page)
                );
                root = root.withPage(page, nextPage);
            }
            return new MembershipIndex(root);
        }

        private boolean contains(long packed) {
            return Arrays.binarySearch(page(pageIndex(packed)), packed) >= 0;
        }

        private long[] page(int pageIndex) {
            return root.page(pageIndex);
        }

        private static int pageIndex(long packed) {
            return (int) HashCommon.mix(packed) & MEMBERSHIP_PAGE_MASK;
        }

        private static Long2ObjectLinkedOpenHashMap<LongOpenHashSet> groupByPage(LongOpenHashSet keys) {
            Long2ObjectLinkedOpenHashMap<LongOpenHashSet> grouped = new Long2ObjectLinkedOpenHashMap<>();
            if (keys == null) {
                return grouped;
            }
            LongIterator iterator = keys.iterator();
            while (iterator.hasNext()) {
                long packed = iterator.nextLong();
                int page = pageIndex(packed);
                grouped.computeIfAbsent(page, ignored -> new LongOpenHashSet()).add(packed);
            }
            return grouped;
        }

        private static long[] applyPageDelta(
                long[] previous,
                LongOpenHashSet entered,
                LongOpenHashSet exited
        ) {
            int retained = 0;
            for (long packed : previous) {
                if (exited == null || !exited.contains(packed)) {
                    retained++;
                }
            }
            int additions = 0;
            if (entered != null) {
                LongIterator iterator = entered.iterator();
                while (iterator.hasNext()) {
                    long packed = iterator.nextLong();
                    if (Arrays.binarySearch(previous, packed) < 0) {
                        additions++;
                    }
                }
            }
            if (retained + additions == 0) {
                return null;
            }
            long[] next = new long[retained + additions];
            int index = 0;
            for (long packed : previous) {
                if (exited == null || !exited.contains(packed)) {
                    next[index++] = packed;
                }
            }
            if (entered != null) {
                LongIterator iterator = entered.iterator();
                while (iterator.hasNext()) {
                    long packed = iterator.nextLong();
                    if (Arrays.binarySearch(previous, packed) < 0) {
                        next[index++] = packed;
                    }
                }
            }
            Arrays.sort(next);
            return next;
        }

        /** One persistent radix node; children are nodes except at the leaf level, where they are pages. */
        private static final class MembershipDirectory {
            private static final MembershipDirectory EMPTY =
                    new MembershipDirectory(new Object[MEMBERSHIP_RADIX_SIZE]);

            private final Object[] children;

            private MembershipDirectory(Object[] children) {
                this.children = children;
            }

            private static MembershipDirectory mutableRoot() {
                return new MembershipDirectory(new Object[MEMBERSHIP_RADIX_SIZE]);
            }

            private long[] page(int pageIndex) {
                MembershipDirectory directory = this;
                for (int level = MEMBERSHIP_RADIX_LEVELS - 1; level > 0; level--) {
                    Object child = directory.children[radixSlot(pageIndex, level)];
                    if (child == null) {
                        return EMPTY_LONGS;
                    }
                    directory = (MembershipDirectory) child;
                }
                long[] page = (long[]) directory.children[radixSlot(pageIndex, 0)];
                return page == null ? EMPTY_LONGS : page;
            }

            /** Installs pages only while constructing an unpublished base generation. */
            private void installMutable(int pageIndex, long[] page) {
                MembershipDirectory directory = this;
                for (int level = MEMBERSHIP_RADIX_LEVELS - 1; level > 0; level--) {
                    int slot = radixSlot(pageIndex, level);
                    MembershipDirectory child = (MembershipDirectory) directory.children[slot];
                    if (child == null) {
                        child = mutableRoot();
                        directory.children[slot] = child;
                    }
                    directory = child;
                }
                directory.children[radixSlot(pageIndex, 0)] = page;
            }

            private MembershipDirectory withPage(int pageIndex, long[] page) {
                return withPage(pageIndex, MEMBERSHIP_RADIX_LEVELS - 1, page);
            }

            private MembershipDirectory withPage(int pageIndex, int level, long[] page) {
                int slot = radixSlot(pageIndex, level);
                Object previousChild = children[slot];
                Object nextChild;
                if (level == 0) {
                    nextChild = page;
                } else {
                    MembershipDirectory previousDirectory = previousChild == null
                            ? EMPTY
                            : (MembershipDirectory) previousChild;
                    MembershipDirectory nextDirectory = previousDirectory.withPage(pageIndex, level - 1, page);
                    nextChild = nextDirectory == EMPTY ? null : nextDirectory;
                }
                if (previousChild == nextChild) {
                    return this;
                }
                Object[] nextChildren = children.clone();
                nextChildren[slot] = nextChild;
                for (Object child : nextChildren) {
                    if (child != null) {
                        return new MembershipDirectory(nextChildren);
                    }
                }
                return EMPTY;
            }

            private static int radixSlot(int pageIndex, int level) {
                return (pageIndex >>> (level * MEMBERSHIP_RADIX_BITS)) & MEMBERSHIP_RADIX_MASK;
            }
        }
    }

    private static ColumnIndex buildColumnIndex(
            CanonicalKeys orderedKeys,
            boolean canonicalOrder,
            PackedSectionMembership reusableMembership,
            MembershipIndex currentMembership,
            LongOpenHashSet knownAffectedColumns
    ) {
        if (orderedKeys.isEmpty()) {
            return ColumnIndex.empty();
        }
        if (reusableMembership != null
                && reusableMembership.canonicalOrder == canonicalOrder) {
            LongOpenHashSet affectedColumns = knownAffectedColumns;
            if (affectedColumns == null) {
                affectedColumns = new LongOpenHashSet();
                for (SectionKey key : reusableMembership.keyArray) {
                    if (!currentMembership.contains(packSection(key))) {
                        affectedColumns.add(packChunk(key.x(), key.z()));
                    }
                }
                for (SectionKey key : orderedKeys) {
                    if (!reusableMembership.containsPacked(packSection(key))) {
                        affectedColumns.add(packChunk(key.x(), key.z()));
                    }
                }
            }
            if (affectedColumns.isEmpty()) {
                return reusableMembership.columnIndex;
            }
            return buildColumnDelta(orderedKeys, reusableMembership.columnIndex, affectedColumns);
        }
        return buildBaseColumnIndex(orderedKeys);
    }

    private static ColumnIndex buildBaseColumnIndex(CanonicalKeys orderedKeys) {
        Long2IntOpenHashMap columnIndices = new Long2IntOpenHashMap(Math.max(2, orderedKeys.size() / 8));
        columnIndices.defaultReturnValue(-1);
        long[] packedColumns = new long[Math.max(1, orderedKeys.size() / 8)];
        int[] columnSizes = new int[packedColumns.length];
        int columnCount = 0;
        for (SectionKey key : orderedKeys) {
            long packedChunk = packChunk(key.x(), key.z());
            int columnIndex = columnIndices.get(packedChunk);
            if (columnIndex < 0) {
                if (columnCount == packedColumns.length) {
                    int nextCapacity = Math.max(columnCount + 1, packedColumns.length * 2);
                    packedColumns = Arrays.copyOf(packedColumns, nextCapacity);
                    columnSizes = Arrays.copyOf(columnSizes, nextCapacity);
                }
                columnIndex = columnCount++;
                packedColumns[columnIndex] = packedChunk;
                columnIndices.put(packedChunk, columnIndex);
            }
            columnSizes[columnIndex]++;
        }
        SectionKey[][] columnKeys = new SectionKey[columnCount][];
        for (int index = 0; index < columnCount; index++) {
            columnKeys[index] = new SectionKey[columnSizes[index]];
            columnSizes[index] = 0;
        }
        for (SectionKey key : orderedKeys) {
            int columnIndex = columnIndices.get(packChunk(key.x(), key.z()));
            columnKeys[columnIndex][columnSizes[columnIndex]++] = key;
        }
        Long2ObjectLinkedOpenHashMap<Set<SectionKey>> frozen =
                new Long2ObjectLinkedOpenHashMap<>(columnCount);
        for (int index = 0; index < columnCount; index++) {
            frozen.put(packedColumns[index], new SectionColumnSet(columnKeys[index]));
        }
        long[] canonicalColumns = Arrays.copyOf(packedColumns, columnCount);
        LongArrays.quickSort(canonicalColumns, PackedSectionMembership::comparePackedChunks);
        return ColumnIndex.base(frozen, canonicalColumns);
    }

    private static ColumnIndex buildColumnDelta(
            CanonicalKeys orderedKeys,
            ColumnIndex previous,
            LongOpenHashSet affectedColumns
    ) {
        int affectedCount = affectedColumns.size();
        long[] affected = new long[affectedCount];
        LongIterator affectedIterator = affectedColumns.iterator();
        for (int index = 0; index < affectedCount; index++) {
            long packedChunk = affectedIterator.nextLong();
            affected[index] = packedChunk;
        }
        Long2ObjectLinkedOpenHashMap<Set<SectionKey>> changed =
                new Long2ObjectLinkedOpenHashMap<>(affectedCount);
        for (int index = 0; index < affectedCount; index++) {
            int x = (int) (affected[index] >> 32);
            int z = (int) affected[index];
            SectionKey[] keys = orderedKeys.columnKeys(x, z);
            changed.put(affected[index], keys.length == 0 ? null : new SectionColumnSet(keys));
        }
        return ColumnIndex.delta(previous, changed);
    }


    private static long packSection(SectionKey key) {
        return SectionPos.asLong(key.x(), key.y(), key.z());
    }

    private static long packChunk(int x, int z) {
        return ((long) x << 32) | Integer.toUnsignedLong(z);
    }

    private static int comparePackedChunks(long left, long right) {
        int comparison = Integer.compare((int) (left >> 32), (int) (right >> 32));
        return comparison != 0 ? comparison : Integer.compare((int) left, (int) right);
    }

    private static ChunkKey unpackChunk(long packed) {
        return new ChunkKey((int) (packed >> 32), (int) packed);
    }

    private static final class SectionArrayList extends AbstractList<SectionKey> implements RandomAccess {
        private final SectionKey[] keys;

        private SectionArrayList(SectionKey[] keys) {
            this.keys = keys;
        }

        @Override
        public SectionKey get(int index) {
            return keys[index];
        }

        @Override
        public int size() {
            return keys.length;
        }
    }

    /** Immutable two-level COW page table for fixed-cost primitive chunk-column lookup. */
    private static final class ColumnIndex {
        private final ColumnPage[][] directories;
        private final long[] packedColumns;
        private final Set<ChunkKey> chunkColumns;
        private final Map<ChunkKey, Set<SectionKey>> sectionsByChunk;

        private ColumnIndex(
                ColumnPage[][] directories,
                long[] packedColumns
        ) {
            this.directories = directories;
            this.packedColumns = packedColumns;
            this.chunkColumns = new ChunkColumnSet(this);
            this.sectionsByChunk = new ChunkColumnMap(this, chunkColumns);
        }

        private static ColumnIndex base(
                Long2ObjectLinkedOpenHashMap<Set<SectionKey>> columns,
                long[] packedColumns
        ) {
            ColumnPage[][] directories = new ColumnPage[COLUMN_DIRECTORY_SIZE][];
            PageChanges[] byPage =
                    groupColumnsByPage(columns);
            for (int page = 0; page < byPage.length; page++) {
                PageChanges pageChanges = byPage[page];
                if (pageChanges == null) {
                    continue;
                }
                int directoryIndex = page >>> COLUMN_PAGE_BITS;
                if (directories[directoryIndex] == null) {
                    directories[directoryIndex] = new ColumnPage[COLUMN_DIRECTORY_SIZE];
                }
                directories[directoryIndex][page & (COLUMN_DIRECTORY_SIZE - 1)] =
                        ColumnPage.from(pageChanges);
            }
            return new ColumnIndex(directories, packedColumns);
        }

        private static ColumnIndex delta(
                ColumnIndex previous,
                Long2ObjectLinkedOpenHashMap<Set<SectionKey>> changes
        ) {
            int enteredCount = 0;
            int retiredCount = 0;
            for (var entry : changes.long2ObjectEntrySet()) {
                Set<SectionKey> oldColumn = previous.column(entry.getLongKey());
                if (oldColumn == null && entry.getValue() != null) {
                    enteredCount++;
                } else if (oldColumn != null && entry.getValue() == null) {
                    retiredCount++;
                }
            }
            long[] entered = new long[enteredCount];
            int enteredIndex = 0;
            for (var entry : changes.long2ObjectEntrySet()) {
                if (previous.column(entry.getLongKey()) == null && entry.getValue() != null) {
                    entered[enteredIndex++] = entry.getLongKey();
                }
            }
            LongArrays.quickSort(entered, PackedSectionMembership::comparePackedChunks);
            long[] packedColumns = new long[previous.packedColumns.length + enteredCount - retiredCount];
            int previousIndex = 0;
            enteredIndex = 0;
            int outputIndex = 0;
            while (previousIndex < previous.packedColumns.length || enteredIndex < entered.length) {
                while (previousIndex < previous.packedColumns.length
                        && changes.containsKey(previous.packedColumns[previousIndex])
                        && changes.get(previous.packedColumns[previousIndex]) == null) {
                    previousIndex++;
                }
                if (previousIndex >= previous.packedColumns.length
                        && enteredIndex >= entered.length) {
                    break;
                }
                if (previousIndex >= previous.packedColumns.length) {
                    packedColumns[outputIndex++] = entered[enteredIndex++];
                } else if (enteredIndex >= entered.length) {
                    packedColumns[outputIndex++] = previous.packedColumns[previousIndex++];
                } else if (comparePackedChunks(
                        previous.packedColumns[previousIndex], entered[enteredIndex]
                ) < 0) {
                    packedColumns[outputIndex++] = previous.packedColumns[previousIndex++];
                } else {
                    packedColumns[outputIndex++] = entered[enteredIndex++];
                }
            }
            ColumnPage[][] directories = previous.directories.clone();
            boolean[] copiedDirectories = new boolean[COLUMN_DIRECTORY_SIZE];
            PageChanges[] byPage =
                    groupColumnsByPage(changes);
            for (int page = 0; page < byPage.length; page++) {
                PageChanges pageChanges = byPage[page];
                if (pageChanges == null) {
                    continue;
                }
                int directoryIndex = page >>> COLUMN_PAGE_BITS;
                if (!copiedDirectories[directoryIndex]) {
                    ColumnPage[] previousDirectory = directories[directoryIndex];
                    directories[directoryIndex] = previousDirectory == null
                            ? new ColumnPage[COLUMN_DIRECTORY_SIZE]
                            : previousDirectory.clone();
                    copiedDirectories[directoryIndex] = true;
                }
                int localPage = page & (COLUMN_DIRECTORY_SIZE - 1);
                directories[directoryIndex][localPage] = ColumnPage.apply(
                        previous.page(page),
                        pageChanges
                );
            }
            return new ColumnIndex(directories, packedColumns);
        }

        private Set<SectionKey> column(long packedChunk) {
            return page(columnPageIndex(packedChunk)).get(packedChunk);
        }

        private boolean containsColumn(long packedChunk) {
            int low = 0;
            int high = packedColumns.length - 1;
            while (low <= high) {
                int middle = (low + high) >>> 1;
                int comparison = comparePackedChunks(packedColumns[middle], packedChunk);
                if (comparison < 0) {
                    low = middle + 1;
                } else if (comparison > 0) {
                    high = middle - 1;
                } else {
                    return true;
                }
            }
            return false;
        }

        private static ColumnIndex empty() {
            return base(new Long2ObjectLinkedOpenHashMap<>(), new long[0]);
        }

        private ColumnPage page(int pageIndex) {
            ColumnPage[] directory = directories[pageIndex >>> COLUMN_PAGE_BITS];
            if (directory == null) {
                return ColumnPage.EMPTY;
            }
            ColumnPage page = directory[pageIndex & (COLUMN_DIRECTORY_SIZE - 1)];
            return page == null ? ColumnPage.EMPTY : page;
        }

        private static PageChanges[]
                groupColumnsByPage(Long2ObjectLinkedOpenHashMap<Set<SectionKey>> columns) {
            ColumnGroupingScratch scratch = COLUMN_GROUPING_SCRATCH.get().reset();
            for (var entry : columns.long2ObjectEntrySet()) {
                scratch.count(columnPageIndex(entry.getLongKey()));
            }
            scratch.allocateTouchedPages();
            for (var entry : columns.long2ObjectEntrySet()) {
                scratch.grouped[columnPageIndex(entry.getLongKey())]
                        .add(entry.getLongKey(), entry.getValue());
            }
            for (int index = 0; index < scratch.touchedCount; index++) {
                scratch.grouped[scratch.touchedPages[index]].sort();
            }
            return scratch.grouped;
        }
    }

    private static final class ColumnGroupingScratch {
        private final int[] pageCounts = new int[COLUMN_PAGE_COUNT];
        private final int[] touchedPages = new int[COLUMN_PAGE_COUNT];
        private final PageChanges[] grouped = new PageChanges[COLUMN_PAGE_COUNT];
        private int touchedCount;

        private ColumnGroupingScratch reset() {
            for (int index = 0; index < touchedCount; index++) {
                int page = touchedPages[index];
                pageCounts[page] = 0;
                grouped[page] = null;
            }
            touchedCount = 0;
            return this;
        }

        private void count(int page) {
            if (pageCounts[page]++ == 0) {
                touchedPages[touchedCount++] = page;
            }
        }

        private void allocateTouchedPages() {
            for (int index = 0; index < touchedCount; index++) {
                int page = touchedPages[index];
                grouped[page] = new PageChanges(pageCounts[page]);
            }
        }
    }

    /** Dense, short-lived page delta used only while publishing one immutable column index. */
    private static final class PageChanges {
        private final long[] packedColumns;
        private final Object[] sectionColumns;
        private int size;

        private PageChanges(int capacity) {
            this.packedColumns = new long[capacity];
            this.sectionColumns = new Object[capacity];
        }

        private void add(long packedColumn, Set<SectionKey> sections) {
            packedColumns[size] = packedColumn;
            sectionColumns[size] = sections;
            size++;
        }

        private void sort() {
            for (int index = 1; index < size; index++) {
                long key = packedColumns[index];
                Object value = sectionColumns[index];
                int insertion = index;
                while (insertion > 0 && packedColumns[insertion - 1] > key) {
                    packedColumns[insertion] = packedColumns[insertion - 1];
                    sectionColumns[insertion] = sectionColumns[insertion - 1];
                    insertion--;
                }
                packedColumns[insertion] = key;
                sectionColumns[insertion] = value;
            }
        }
    }

    private static int columnPageIndex(long packedChunk) {
        return (int) HashCommon.mix(packedChunk) & COLUMN_PAGE_MASK;
    }

    private static final class ColumnPage {
        private static final ColumnPage EMPTY = new ColumnPage(EMPTY_LONGS, new Object[0]);

        private final long[] packedColumns;
        private final Object[] sectionColumns;

        private ColumnPage(long[] packedColumns, Object[] sectionColumns) {
            this.packedColumns = packedColumns;
            this.sectionColumns = sectionColumns;
        }

        private static ColumnPage from(PageChanges changes) {
            if (changes.size == 0) {
                return null;
            }
            for (int index = 0; index < changes.size; index++) {
                Objects.requireNonNull(changes.sectionColumns[index]);
            }
            return new ColumnPage(changes.packedColumns, changes.sectionColumns);
        }

        private static ColumnPage apply(
                ColumnPage previous,
                PageChanges changes
        ) {
            long[] nextKeys = new long[previous.packedColumns.length + changes.size];
            Object[] nextValues = new Object[nextKeys.length];
            int previousIndex = 0;
            int changeIndex = 0;
            int nextIndex = 0;
            while (previousIndex < previous.packedColumns.length || changeIndex < changes.size) {
                if (changeIndex >= changes.size
                        || previousIndex < previous.packedColumns.length
                        && previous.packedColumns[previousIndex] < changes.packedColumns[changeIndex]) {
                    nextKeys[nextIndex] = previous.packedColumns[previousIndex];
                    nextValues[nextIndex++] = previous.sectionColumns[previousIndex++];
                } else if (previousIndex >= previous.packedColumns.length
                        || changes.packedColumns[changeIndex] < previous.packedColumns[previousIndex]) {
                    Object changedValue = changes.sectionColumns[changeIndex];
                    if (changedValue != null) {
                        nextKeys[nextIndex] = changes.packedColumns[changeIndex];
                        nextValues[nextIndex++] = changedValue;
                    }
                    changeIndex++;
                } else {
                    Object changedValue = changes.sectionColumns[changeIndex++];
                    previousIndex++;
                    if (changedValue != null) {
                        nextKeys[nextIndex] = changes.packedColumns[changeIndex - 1];
                        nextValues[nextIndex++] = changedValue;
                    }
                }
            }
            if (nextIndex == 0) {
                return null;
            }
            return new ColumnPage(
                    nextIndex == nextKeys.length ? nextKeys : Arrays.copyOf(nextKeys, nextIndex),
                    nextIndex == nextValues.length ? nextValues : Arrays.copyOf(nextValues, nextIndex)
            );
        }

        private Set<SectionKey> get(long packedChunk) {
            int index = Arrays.binarySearch(packedColumns, packedChunk);
            if (index < 0) {
                return null;
            }
            @SuppressWarnings("unchecked")
            Set<SectionKey> column = (Set<SectionKey>) sectionColumns[index];
            return column;
        }
    }

    private static final class SectionColumnSet extends AbstractSet<SectionKey> {
        private final SectionKey[] keys;

        private SectionColumnSet(SectionKey[] keys) {
            this.keys = keys;
        }

        @Override
        public Iterator<SectionKey> iterator() {
            return new Iterator<>() {
                private int index;

                @Override
                public boolean hasNext() {
                    return index < keys.length;
                }

                @Override
                public SectionKey next() {
                    if (!hasNext()) {
                        throw new NoSuchElementException();
                    }
                    return keys[index++];
                }
            };
        }

        @Override
        public int size() {
            return keys.length;
        }

        @Override
        public boolean contains(Object candidate) {
            for (SectionKey key : keys) {
                if (key.equals(candidate)) {
                    return true;
                }
            }
            return false;
        }

    }

    private static final class ChunkColumnSet extends AbstractSet<ChunkKey> {
        private final ColumnIndex columns;

        private ChunkColumnSet(ColumnIndex columns) {
            this.columns = columns;
        }

        @Override
        public Iterator<ChunkKey> iterator() {
            return new Iterator<>() {
                private int index;

                @Override
                public boolean hasNext() {
                    return index < columns.packedColumns.length;
                }

                @Override
                public ChunkKey next() {
                    if (!hasNext()) {
                        throw new NoSuchElementException();
                    }
                    return unpackChunk(columns.packedColumns[index++]);
                }
            };
        }

        @Override
        public int size() {
            return columns.packedColumns.length;
        }

        @Override
        public boolean contains(Object candidate) {
            return candidate instanceof ChunkKey key
                    && columns.containsColumn(packChunk(key.x(), key.z()));
        }
    }

    private static final class ChunkColumnMap extends AbstractMap<ChunkKey, Set<SectionKey>> {
        private final ColumnIndex columns;
        private final Set<ChunkKey> chunkColumns;

        private ChunkColumnMap(
                ColumnIndex columns,
                Set<ChunkKey> chunkColumns
        ) {
            this.columns = columns;
            this.chunkColumns = chunkColumns;
        }

        @Override
        public Set<SectionKey> get(Object key) {
            if (!(key instanceof ChunkKey chunkKey)) {
                return null;
            }
            return columns.column(packChunk(chunkKey.x(), chunkKey.z()));
        }

        @Override
        public boolean containsKey(Object key) {
            return key instanceof ChunkKey chunkKey
                    && columns.containsColumn(packChunk(chunkKey.x(), chunkKey.z()));
        }

        @Override
        public int size() {
            return columns.packedColumns.length;
        }

        @Override
        public Set<ChunkKey> keySet() {
            return chunkColumns;
        }

        @Override
        public Set<Entry<ChunkKey, Set<SectionKey>>> entrySet() {
            return new AbstractSet<>() {
                @Override
                public Iterator<Entry<ChunkKey, Set<SectionKey>>> iterator() {
                    Iterator<ChunkKey> keys = chunkColumns.iterator();
                    return new Iterator<>() {
                        @Override
                        public boolean hasNext() {
                            return keys.hasNext();
                        }

                        @Override
                        public Entry<ChunkKey, Set<SectionKey>> next() {
                            ChunkKey key = keys.next();
                            return Map.entry(key, Objects.requireNonNull(ChunkColumnMap.this.get(key)));
                        }
                    };
                }

                @Override
                public int size() {
                    return columns.packedColumns.length;
                }
            };
        }
    }
}
