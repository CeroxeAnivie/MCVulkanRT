package top.ceroxe.mcvulkanrt.semantic;

/** Immutable decoded children of one multi-draw transaction. */
public record SemanticMultiDrawPayload(long[] firstIndexOffsets, int[] counts, int[] vertexOffsets) {
    public SemanticMultiDrawPayload {
        if (firstIndexOffsets == null || counts == null || vertexOffsets == null
                || counts.length != vertexOffsets.length
                || firstIndexOffsets.length != 0 && firstIndexOffsets.length != counts.length) {
            throw new IllegalArgumentException("multi-draw arrays have inconsistent lengths");
        }
        firstIndexOffsets = firstIndexOffsets.clone();
        counts = counts.clone();
        vertexOffsets = vertexOffsets.clone();
    }

    public long stableHash() {
        long value = counts.length;
        for (int i = 0; i < counts.length; i++) {
            value = mix(value ^ counts[i]);
            value = mix(value ^ vertexOffsets[i]);
            if (firstIndexOffsets.length != 0) value = mix(value ^ firstIndexOffsets[i]);
        }
        return value;
    }

    private static long mix(long value) {
        value ^= value >>> 30;
        value *= 0xBF58476D1CE4E5B9L;
        value ^= value >>> 27;
        return value ^ value >>> 31;
    }
}
