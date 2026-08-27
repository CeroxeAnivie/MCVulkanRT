package top.ceroxe.mcvulkanrt.semantic;

import java.util.Arrays;

/** Structured pass/attachment facts; no load/clear state is hidden in strings. */
public record SemanticRenderPassFacts(int x, int y, int width, int height, long[] colorAttachmentIds,
        long depthAttachmentId, long[] colorClearDigests, long depthClearDigest,
        boolean storeKnown, boolean resolveKnown, boolean resolveUsed,
        SemanticLoadOp[] colorLoadOps, SemanticStoreOp[] colorStoreOps,
        SemanticLoadOp depthLoadOp, SemanticStoreOp depthStoreOp) {
    /** Compatibility constructor for older host fixtures. */
    public SemanticRenderPassFacts(int x, int y, int width, int height, long[] colorAttachmentIds,
            long depthAttachmentId, long[] colorClearDigests, long depthClearDigest,
            boolean storeKnown, boolean resolveKnown, boolean resolveUsed) {
        this(x, y, width, height, colorAttachmentIds, depthAttachmentId, colorClearDigests, depthClearDigest,
                storeKnown, resolveKnown, resolveUsed,
                defaultColorLoadOps(colorAttachmentIds, colorClearDigests),
                defaultColorStoreOps(colorAttachmentIds),
                depthAttachmentId > 0L
                        ? (depthClearDigest == 0L ? SemanticLoadOp.LOAD : SemanticLoadOp.CLEAR)
                        : SemanticLoadOp.NONE,
                depthAttachmentId > 0L ? SemanticStoreOp.STORE : SemanticStoreOp.NONE);
    }

    public SemanticRenderPassFacts {
        colorAttachmentIds = colorAttachmentIds == null ? new long[0] : colorAttachmentIds.clone();
        colorClearDigests = colorClearDigests == null ? new long[0] : colorClearDigests.clone();
        colorLoadOps = colorLoadOps == null ? new SemanticLoadOp[0] : colorLoadOps.clone();
        colorStoreOps = colorStoreOps == null ? new SemanticStoreOp[0] : colorStoreOps.clone();
    }

    public boolean complete() {
        if (width <= 0 || height <= 0 || colorAttachmentIds.length != colorClearDigests.length
                || colorAttachmentIds.length != colorLoadOps.length
                || colorAttachmentIds.length != colorStoreOps.length
                || !storeKnown || !resolveKnown || depthAttachmentId < 0L) return false;
        for (int index = 0; index < colorAttachmentIds.length; index++) {
            long id = colorAttachmentIds[index];
            SemanticLoadOp load = colorLoadOps[index];
            SemanticStoreOp store = colorStoreOps[index];
            if (id < 0L || load == null || store == null) return false;
            if (id == 0L) {
                if (load != SemanticLoadOp.NONE || store != SemanticStoreOp.NONE) return false;
            } else if (load == SemanticLoadOp.NONE || store == SemanticStoreOp.NONE) return false;
        }
        return (depthAttachmentId == 0L
                && depthLoadOp == SemanticLoadOp.NONE && depthStoreOp == SemanticStoreOp.NONE)
                || (depthAttachmentId > 0L && depthLoadOp != null && depthLoadOp != SemanticLoadOp.NONE
                && depthStoreOp != null && depthStoreOp != SemanticStoreOp.NONE);
    }

    public long stableHash() {
        long value = x ^ y ^ width ^ height ^ depthAttachmentId ^ depthClearDigest
                ^ (storeKnown ? 1L : 0L) ^ (resolveKnown ? 2L : 0L) ^ (resolveUsed ? 4L : 0L);
        value ^= Arrays.hashCode(colorAttachmentIds);
        value ^= Arrays.hashCode(colorClearDigests);
        value ^= Arrays.hashCode(colorLoadOps);
        value ^= Arrays.hashCode(colorStoreOps);
        value ^= (depthLoadOp == null ? 0L : depthLoadOp.ordinal() * 17L);
        value ^= (depthStoreOp == null ? 0L : depthStoreOp.ordinal() * 31L);
        return value ^ (value >>> 29);
    }

    @Override public long[] colorAttachmentIds() { return colorAttachmentIds.clone(); }
    @Override public long[] colorClearDigests() { return colorClearDigests.clone(); }
    @Override public SemanticLoadOp[] colorLoadOps() { return colorLoadOps.clone(); }
    @Override public SemanticStoreOp[] colorStoreOps() { return colorStoreOps.clone(); }

    private static SemanticLoadOp[] defaultColorLoadOps(long[] ids, long[] clears) {
        int length = ids == null ? 0 : ids.length;
        SemanticLoadOp[] result = new SemanticLoadOp[length];
        for (int index = 0; index < length; index++) {
            result[index] = ids[index] == 0L ? SemanticLoadOp.NONE
                    : (clears != null && index < clears.length && clears[index] != 0L
                    ? SemanticLoadOp.CLEAR : SemanticLoadOp.LOAD);
        }
        return result;
    }

    private static SemanticStoreOp[] defaultColorStoreOps(long[] ids) {
        int length = ids == null ? 0 : ids.length;
        SemanticStoreOp[] result = new SemanticStoreOp[length];
        for (int index = 0; index < length; index++) {
            result[index] = ids[index] == 0L ? SemanticStoreOp.NONE : SemanticStoreOp.STORE;
        }
        return result;
    }
}
