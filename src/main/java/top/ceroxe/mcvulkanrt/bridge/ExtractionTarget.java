package top.ceroxe.mcvulkanrt.bridge;

import java.util.Map;
import java.util.Objects;
import java.util.Set;
import top.ceroxe.mcvulkanrt.renderer.scene.ChunkKey;
import top.ceroxe.mcvulkanrt.renderer.scene.PackedSectionMembership;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;

/**
 * Immutable section extraction ticket shared by visible, preparation and
 * effective bridge ownership lanes.
 *
 * <p>Equal coverage reuses the packed column index and frozen membership.
 * Hook lifecycle code consumes this value but does not own its representation.</p>
 */
final class ExtractionTarget {
    private static final ExtractionTarget EMPTY = new ExtractionTarget(
            PackedSectionMembership.empty(), PackedSectionMembership.empty()
    );

    private final Set<SectionKey> keys;
    private final PackedSectionMembership membership;

    private ExtractionTarget(Set<SectionKey> trustedFrozenKeys, PackedSectionMembership membership) {
        this.keys = trustedFrozenKeys;
        this.membership = membership;
    }

    Set<SectionKey> keys() {
        return keys;
    }

    PackedSectionMembership membership() {
        return membership;
    }

    Map<ChunkKey, Set<SectionKey>> sectionsByChunk() {
        return membership.sectionsByChunk();
    }

    static ExtractionTarget empty() {
        return EMPTY;
    }

    static ExtractionTarget from(Set<SectionKey> keys) {
        return from(keys, EMPTY);
    }

    static ExtractionTarget from(Set<SectionKey> keys, ExtractionTarget reusableColumns) {
        Objects.requireNonNull(keys, "keys");
        Objects.requireNonNull(reusableColumns, "reusableColumns");
        if (keys.isEmpty()) {
            return EMPTY;
        }
        PackedSectionMembership frozen = PackedSectionMembership.copyOf(keys, reusableColumns.membership);
        return reusableColumns.membership.equals(frozen)
                ? reusableColumns.withKeysIdentity(frozen)
                : new ExtractionTarget(frozen, frozen);
    }

    static ExtractionTarget fromMembership(
            PackedSectionMembership membership,
            ExtractionTarget reusableColumns
    ) {
        Objects.requireNonNull(membership, "membership");
        Objects.requireNonNull(reusableColumns, "reusableColumns");
        if (membership.isEmpty()) {
            return EMPTY;
        }
        if (reusableColumns.membership.equals(membership)) {
            return reusableColumns.keys == membership
                    ? reusableColumns
                    : new ExtractionTarget(membership, reusableColumns.membership);
        }
        return new ExtractionTarget(membership, membership);
    }

    static ExtractionTarget fromFrozenKeys(Set<SectionKey> frozenKeys, ExtractionTarget reusableColumns) {
        Objects.requireNonNull(frozenKeys, "frozenKeys");
        Objects.requireNonNull(reusableColumns, "reusableColumns");
        if (frozenKeys.isEmpty()) {
            return EMPTY;
        }
        if (reusableColumns.keys.equals(frozenKeys)) {
            return reusableColumns;
        }
        PackedSectionMembership membership = PackedSectionMembership.copyOf(
                frozenKeys, reusableColumns.membership
        );
        return new ExtractionTarget(frozenKeys, membership);
    }

    ExtractionTarget withKeysIdentity(Set<SectionKey> equalFrozenKeys) {
        Objects.requireNonNull(equalFrozenKeys, "equalFrozenKeys");
        if (keys == equalFrozenKeys) {
            return this;
        }
        if (!keys.equals(equalFrozenKeys)) {
            throw new IllegalArgumentException("extraction target key membership must remain unchanged");
        }
        return new ExtractionTarget(equalFrozenKeys, membership);
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof ExtractionTarget target)) {
            return false;
        }
        return keys.equals(target.keys);
    }

    @Override
    public int hashCode() {
        return keys.hashCode();
    }
}
