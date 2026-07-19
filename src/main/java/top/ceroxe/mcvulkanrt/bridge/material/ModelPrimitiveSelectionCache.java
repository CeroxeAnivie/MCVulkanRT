package top.ceroxe.mcvulkanrt.bridge.material;

import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Canonicalizes an ordered baked-part selection into a renderer-owned primitive key. */
final class ModelPrimitiveSelectionCache<P> {
    private static final int[] EMPTY_TOKENS = new int[0];
    private static final int LARGE_CACHE_STRIPES = 16;
    private static final int STRIPING_THRESHOLD = 1024;
    private final Segment<P>[] segments;

    @SuppressWarnings("unchecked")
    ModelPrimitiveSelectionCache(int capacity) {
        if (capacity <= 0) {
            throw new IllegalArgumentException("capacity must be positive");
        }
        int segmentCount = capacity >= STRIPING_THRESHOLD ? LARGE_CACHE_STRIPES : 1;
        this.segments = new Segment[segmentCount];
        int baseCapacity = capacity / segmentCount;
        int remainder = capacity % segmentCount;
        for (int index = 0; index < segmentCount; index++) {
            segments[index] = new Segment<>(baseCapacity + (index < remainder ? 1 : 0));
        }
    }

    SelectionKey resolve(int blockStateId, Object model, List<? extends P> selectedParts) {
        return segmentFor(blockStateId).resolve(blockStateId, model, selectedParts);
    }

    int modelToken(int blockStateId, Object model) {
        return segmentFor(blockStateId).modelToken(model);
    }

    void clear() {
        for (Segment<P> segment : segments) {
            segment.clear();
        }
    }

    int size() {
        int size = 0;
        for (Segment<P> segment : segments) {
            size += segment.size();
        }
        return size;
    }

    long evictionCount() {
        long evictions = 0L;
        for (Segment<P> segment : segments) {
            evictions += segment.evictionCount();
        }
        return evictions;
    }

    private Segment<P> segmentFor(int blockStateId) {
        return segments[Math.floorMod(blockStateId, segments.length)];
    }

    private static final class Segment<P> {
        private final int capacity;
        private final IdentityHashMap<Object, Integer> modelTokens = new IdentityHashMap<>();
        private final IdentityHashMap<P, Integer> partTokens = new IdentityHashMap<>();
        private final Map<SelectionKey, SelectionKey> selections;
        private final SelectionProbe probe = new SelectionProbe();
        private int[] tokenScratch = new int[4];
        private int nextToken = 1;
        private long evictionCount;

        private Segment(int capacity) {
            this.capacity = capacity;
            this.selections = new LinkedHashMap<>(Math.min(capacity, 256), 0.75F, true);
        }

        private synchronized SelectionKey resolve(int blockStateId, Object model, List<? extends P> selectedParts) {
            Objects.requireNonNull(model, "model");
            Objects.requireNonNull(selectedParts, "selectedParts");
            int modelToken = identityToken(modelTokens, model);
            ensureTokenCapacity(selectedParts.size());
            for (int index = 0; index < selectedParts.size(); index++) {
                P part = Objects.requireNonNull(selectedParts.get(index), "selected model part");
                tokenScratch[index] = identityToken(partTokens, part);
            }

            probe.bind(blockStateId, modelToken, tokenScratch, selectedParts.size());
            try {
                SelectionKey existing = selections.get(probe);
                if (existing != null) {
                    return existing;
                }

                SelectionKey resolved = new SelectionKey(blockStateId, modelToken, tokenScratch, selectedParts.size());
                if (selections.size() >= capacity) {
                    Iterator<SelectionKey> iterator = selections.keySet().iterator();
                    if (!iterator.hasNext()) {
                        throw new IllegalStateException("full model selection cache has no eldest entry");
                    }
                    iterator.next();
                    iterator.remove();
                    evictionCount++;
                }
                selections.put(resolved, resolved);
                return resolved;
            } finally {
                probe.clear();
            }
        }

        private synchronized int modelToken(Object model) {
            return identityToken(modelTokens, Objects.requireNonNull(model, "model"));
        }

        private synchronized void clear() {
            selections.clear();
            modelTokens.clear();
            partTokens.clear();
            probe.clear();
            evictionCount = 0L;
        }

        private synchronized int size() {
            return selections.size();
        }

        private synchronized long evictionCount() {
            return evictionCount;
        }

        private <T> int identityToken(IdentityHashMap<T, Integer> tokens, T identity) {
            Integer token = tokens.get(identity);
            if (token != null) {
                return token;
            }
            int assigned = nextToken;
            nextToken = Math.incrementExact(nextToken);
            tokens.put(identity, assigned);
            return assigned;
        }

        private void ensureTokenCapacity(int required) {
            if (tokenScratch.length >= required) {
                return;
            }
            int capacity = tokenScratch.length;
            while (capacity < required) {
                capacity = Math.multiplyExact(capacity, 2);
            }
            tokenScratch = Arrays.copyOf(tokenScratch, capacity);
        }
    }

    static final class SelectionKey implements SelectionIdentity {
        private final int blockStateId;
        private final int modelToken;
        private final int[] partTokens;
        private final int hashCode;

        private SelectionKey(int blockStateId, int modelToken, int[] partTokens, int partCount) {
            this.blockStateId = blockStateId;
            this.modelToken = modelToken;
            this.partTokens = Arrays.copyOf(partTokens, partCount);
            this.hashCode = selectionHash(blockStateId, modelToken, this.partTokens, partCount);
        }

        @Override
        public int blockStateId() {
            return blockStateId;
        }

        @Override
        public int modelToken() {
            return modelToken;
        }

        @Override
        public int partCount() {
            return partTokens.length;
        }

        @Override
        public int partToken(int index) {
            return partTokens[index];
        }

        @Override
        public boolean equals(Object candidate) {
            return this == candidate
                    || candidate instanceof SelectionIdentity other && sameSelection(this, other);
        }

        @Override
        public int hashCode() {
            return hashCode;
        }
    }

    private static final class SelectionProbe implements SelectionIdentity {
        private int blockStateId;
        private int modelToken;
        private int[] partTokens = EMPTY_TOKENS;
        private int partCount;
        private int hashCode;

        private void bind(int blockStateId, int modelToken, int[] partTokens, int partCount) {
            this.blockStateId = blockStateId;
            this.modelToken = modelToken;
            this.partTokens = partTokens;
            this.partCount = partCount;
            this.hashCode = selectionHash(blockStateId, modelToken, partTokens, partCount);
        }

        private void clear() {
            blockStateId = 0;
            modelToken = 0;
            partTokens = EMPTY_TOKENS;
            partCount = 0;
            hashCode = 0;
        }

        @Override
        public int blockStateId() {
            return blockStateId;
        }

        @Override
        public int modelToken() {
            return modelToken;
        }

        @Override
        public int partCount() {
            return partCount;
        }

        @Override
        public int partToken(int index) {
            return partTokens[index];
        }

        @Override
        public boolean equals(Object candidate) {
            return candidate instanceof SelectionIdentity other && sameSelection(this, other);
        }

        @Override
        public int hashCode() {
            return hashCode;
        }
    }

    private interface SelectionIdentity {
        int blockStateId();

        int modelToken();

        int partCount();

        int partToken(int index);
    }

    private static boolean sameSelection(SelectionIdentity left, SelectionIdentity right) {
        if (left.blockStateId() != right.blockStateId()
                || left.modelToken() != right.modelToken()
                || left.partCount() != right.partCount()) {
            return false;
        }
        for (int index = 0; index < left.partCount(); index++) {
            if (left.partToken(index) != right.partToken(index)) {
                return false;
            }
        }
        return true;
    }

    private static int selectionHash(int blockStateId, int modelToken, int[] partTokens, int partCount) {
        int hash = 31 * Integer.hashCode(blockStateId) + Integer.hashCode(modelToken);
        for (int index = 0; index < partCount; index++) {
            hash = 31 * hash + Integer.hashCode(partTokens[index]);
        }
        return hash;
    }
}
