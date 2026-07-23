package top.ceroxe.mcvulkanrt.bridge;

import net.minecraft.client.model.Model;
import net.minecraft.client.model.geom.ModelPart;
import top.ceroxe.mcvulkanrt.bridge.material.VanillaMaterialPass;
import top.ceroxe.mcvulkanrt.renderer.rt.material.RtBlendMode;

import java.util.BitSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/** Maintains bounded owner-scoped model and feature identities across vanilla frames. */
final class VanillaOwnerSubmissionSlots {
    private static final int MAX_MODEL_SLOTS_PER_OWNER = 256;
    private static final int MAX_FEATURE_SLOTS_PER_OWNER = 4_096;

    private final int maxOwnerTables;
    private final LinkedHashMap<OwnerKey, ModelSlotTable> modelOwnerTables;
    private final LinkedHashMap<OwnerKey, FeatureSlotTable> featureOwnerTables;

    VanillaOwnerSubmissionSlots(int maxOwnerTables) {
        if (maxOwnerTables <= 0) {
            throw new IllegalArgumentException("maxOwnerTables must be positive");
        }
        this.maxOwnerTables = maxOwnerTables;
        this.modelOwnerTables = new LinkedHashMap<>(256, 0.75F, true);
        this.featureOwnerTables = new LinkedHashMap<>(256, 0.75F, true);
    }

    int claim(
            VanillaCaptureSession.Owner owner,
            int submitOrder,
            Model<?> model,
            VanillaMaterialPass material,
            int occurrence,
            long frameEpoch
    ) {
        Objects.requireNonNull(owner, "owner");
        Objects.requireNonNull(model, "model");
        Objects.requireNonNull(material, "material");
        if (occurrence < 0) {
            throw new IllegalArgumentException("model pass occurrence must not be negative");
        }
        if (frameEpoch < 0L) {
            throw new IllegalArgumentException("frameEpoch must not be negative");
        }
        OwnerKey ownerKey = new OwnerKey(owner.kind(), owner.stableId());
        ModelSlotTable slots = modelOwnerTables.computeIfAbsent(ownerKey, ignored -> new ModelSlotTable());
        int ordinal = slots.claim(new PassKey(submitOrder, model, material, occurrence), frameEpoch);
        trimOwnerTables(modelOwnerTables);
        return ordinal;
    }

    int claimFeature(
            VanillaCaptureSession.Owner owner,
            int featureKind,
            int submitOrder,
            Object classifier,
            int occurrence,
            int partOrdinal,
            long frameEpoch
    ) {
        Objects.requireNonNull(owner, "owner");
        Objects.requireNonNull(classifier, "classifier");
        if (featureKind < 0 || featureKind > 255) {
            throw new IllegalArgumentException("featureKind must fit the encoded 8-bit namespace");
        }
        if (occurrence < 0) {
            throw new IllegalArgumentException("feature occurrence must not be negative");
        }
        if (partOrdinal < 0) {
            throw new IllegalArgumentException("feature part ordinal must not be negative");
        }
        if (frameEpoch < 0L) {
            throw new IllegalArgumentException("frameEpoch must not be negative");
        }
        OwnerKey ownerKey = new OwnerKey(owner.kind(), owner.stableId());
        FeatureSlotTable slots = featureOwnerTables.computeIfAbsent(ownerKey, ignored -> new FeatureSlotTable());
        int ordinal = slots.claim(
                new FeatureKey(featureKind, submitOrder, classifier, occurrence, partOrdinal),
                frameEpoch
        );
        trimOwnerTables(featureOwnerTables);
        return ordinal;
    }

    /** Releases client model/classifier identities on a world boundary. */
    void reset() {
        modelOwnerTables.clear();
        featureOwnerTables.clear();
    }

    private <T> void trimOwnerTables(LinkedHashMap<OwnerKey, T> ownerTables) {
        while (ownerTables.size() > maxOwnerTables) {
            ownerTables.remove(ownerTables.keySet().iterator().next());
        }
    }

    private record OwnerKey(VanillaCaptureSession.OwnerKind ownerKind, long ownerStableId) {
        private OwnerKey {
            ownerKind = Objects.requireNonNull(ownerKind, "ownerKind");
            if (ownerStableId < 0L) {
                throw new IllegalArgumentException("model-slot owner id must not be negative");
            }
        }
    }

    private static final class PassKey {
        private final ModelPart modelRoot;
        private final int submitOrder;
        private final int textureId;
        private final boolean alphaCutout;
        private final RtBlendMode blendMode;
        private final boolean outlineOnly;
        private final boolean alwaysOnTop;
        private final int occurrence;
        private final int hashCode;

        private PassKey(int submitOrder, Model<?> model, VanillaMaterialPass material, int occurrence) {
            /*
             * Identity contains only the persistent vanilla pass shape. Tint,
             * light, foil, overlay and UV animation remain mutable material
             * payload, so they dirty one slot rather than replacing its TLAS
             * custom-index namespace. Texture changes reuse a compatible slot
             * after the previous pass disappears from the current frame.
             */
            this.modelRoot = Objects.requireNonNull(model, "model").root();
            this.submitOrder = submitOrder;
            this.textureId = material.textureId();
            this.alphaCutout = material.alphaCutout();
            this.blendMode = material.blendMode();
            this.outlineOnly = material.outlineOnly();
            this.alwaysOnTop = material.alwaysOnTop();
            this.occurrence = occurrence;
            int hash = 31 * System.identityHashCode(modelRoot) + submitOrder;
            hash = 31 * hash + textureId;
            hash = 31 * hash + Boolean.hashCode(alphaCutout);
            hash = 31 * hash + blendMode.hashCode();
            hash = 31 * hash + Boolean.hashCode(outlineOnly);
            hash = 31 * hash + Boolean.hashCode(alwaysOnTop);
            this.hashCode = 31 * hash + occurrence;
        }

        private boolean sameSlotClass(PassKey other) {
            return modelRoot == other.modelRoot
                    && submitOrder == other.submitOrder
                    && alphaCutout == other.alphaCutout
                    && blendMode == other.blendMode
                    && outlineOnly == other.outlineOnly
                    && alwaysOnTop == other.alwaysOnTop
                    && occurrence == other.occurrence;
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof PassKey that
                    && modelRoot == that.modelRoot
                    && submitOrder == that.submitOrder
                    && textureId == that.textureId
                    && alphaCutout == that.alphaCutout
                    && blendMode == that.blendMode
                    && outlineOnly == that.outlineOnly
                    && alwaysOnTop == that.alwaysOnTop
                    && occurrence == that.occurrence;
        }

        @Override
        public int hashCode() {
            return hashCode;
        }
    }

    /** Persistent identity excludes every payload field that may animate independently. */
    private record FeatureKey(
            int featureKind,
            int submitOrder,
            Object classifier,
            int occurrence,
            int partOrdinal
    ) {
        private FeatureKey {
            classifier = Objects.requireNonNull(classifier, "classifier");
        }
    }

    private static final class ModelSlotTable {
        private final LinkedHashMap<PassKey, SlotEntry> entries = new LinkedHashMap<>();
        private final BitSet occupied = new BitSet(MAX_MODEL_SLOTS_PER_OWNER);

        private int claim(PassKey key, long frameEpoch) {
            SlotEntry current = entries.get(key);
            if (current != null) {
                if (current.lastSeenEpoch == frameEpoch) {
                    throw new IllegalStateException("vanilla model pass claimed one stable slot twice in one frame");
                }
                current.lastSeenEpoch = frameEpoch;
                return current.ordinal;
            }

            Map.Entry<PassKey, SlotEntry> compatible = compatiblePreviousPass(key, frameEpoch);
            if (compatible != null) {
                PassKey previousKey = compatible.getKey();
                SlotEntry previous = compatible.getValue();
                entries.remove(previousKey);
                previous.lastSeenEpoch = frameEpoch;
                entries.put(key, previous);
                return previous.ordinal;
            }

            int ordinal = occupied.nextClearBit(0);
            if (ordinal >= MAX_MODEL_SLOTS_PER_OWNER) {
                Map.Entry<PassKey, SlotEntry> eviction = oldestAbsentPass(frameEpoch);
                if (eviction == null) {
                    throw new IllegalStateException("vanilla model passes exceeded per-owner stable slot capacity");
                }
                entries.remove(eviction.getKey());
                ordinal = eviction.getValue().ordinal;
            } else {
                occupied.set(ordinal);
            }
            entries.put(key, new SlotEntry(ordinal, frameEpoch));
            return ordinal;
        }

        private Map.Entry<PassKey, SlotEntry> compatiblePreviousPass(PassKey key, long frameEpoch) {
            Map.Entry<PassKey, SlotEntry> replacement = null;
            for (Map.Entry<PassKey, SlotEntry> candidate : entries.entrySet()) {
                SlotEntry value = candidate.getValue();
                if (value.lastSeenEpoch >= frameEpoch || !candidate.getKey().sameSlotClass(key)) {
                    continue;
                }
                if (replacement == null
                        || value.lastSeenEpoch > replacement.getValue().lastSeenEpoch
                        || (value.lastSeenEpoch == replacement.getValue().lastSeenEpoch
                        && value.ordinal < replacement.getValue().ordinal)) {
                    replacement = candidate;
                }
            }
            return replacement;
        }

        private Map.Entry<PassKey, SlotEntry> oldestAbsentPass(long frameEpoch) {
            Map.Entry<PassKey, SlotEntry> eviction = null;
            for (Map.Entry<PassKey, SlotEntry> candidate : entries.entrySet()) {
                SlotEntry value = candidate.getValue();
                if (value.lastSeenEpoch >= frameEpoch) {
                    continue;
                }
                if (eviction == null
                        || value.lastSeenEpoch < eviction.getValue().lastSeenEpoch
                        || (value.lastSeenEpoch == eviction.getValue().lastSeenEpoch
                        && value.ordinal < eviction.getValue().ordinal)) {
                    eviction = candidate;
                }
            }
            return eviction;
        }
    }

    private static final class FeatureSlotTable {
        private final LinkedHashMap<FeatureKey, SlotEntry> entries = new LinkedHashMap<>();
        private final BitSet occupied = new BitSet(MAX_FEATURE_SLOTS_PER_OWNER);

        private int claim(FeatureKey key, long frameEpoch) {
            SlotEntry current = entries.get(key);
            if (current != null) {
                if (current.lastSeenEpoch == frameEpoch) {
                    throw new IllegalStateException("vanilla feature claimed one stable slot twice in one frame");
                }
                current.lastSeenEpoch = frameEpoch;
                return current.ordinal;
            }
            int ordinal = occupied.nextClearBit(0);
            if (ordinal >= MAX_FEATURE_SLOTS_PER_OWNER) {
                Map.Entry<FeatureKey, SlotEntry> eviction = oldestAbsentFeature(frameEpoch);
                if (eviction == null) {
                    throw new IllegalStateException("vanilla features exceeded per-owner stable slot capacity");
                }
                entries.remove(eviction.getKey());
                ordinal = eviction.getValue().ordinal;
            } else {
                occupied.set(ordinal);
            }
            entries.put(key, new SlotEntry(ordinal, frameEpoch));
            return ordinal;
        }

        private Map.Entry<FeatureKey, SlotEntry> oldestAbsentFeature(long frameEpoch) {
            Map.Entry<FeatureKey, SlotEntry> eviction = null;
            for (Map.Entry<FeatureKey, SlotEntry> candidate : entries.entrySet()) {
                SlotEntry value = candidate.getValue();
                if (value.lastSeenEpoch >= frameEpoch) {
                    continue;
                }
                if (eviction == null
                        || value.lastSeenEpoch < eviction.getValue().lastSeenEpoch
                        || (value.lastSeenEpoch == eviction.getValue().lastSeenEpoch
                        && value.ordinal < eviction.getValue().ordinal)) {
                    eviction = candidate;
                }
            }
            return eviction;
        }
    }

    private static final class SlotEntry {
        private final int ordinal;
        private long lastSeenEpoch;

        private SlotEntry(int ordinal, long lastSeenEpoch) {
            this.ordinal = ordinal;
            this.lastSeenEpoch = lastSeenEpoch;
        }
    }
}
