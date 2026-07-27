package top.ceroxe.mcvulkanrt.integration.asset;

import net.minecraft.core.Direction;

import java.util.Objects;

/** Immutable seven-bucket quad set: six culled directions plus the unculled bucket. */
public final class RtResolvedPart {
    static final int UNCULLED_BUCKET = Direction.values().length;
    private final RtResolvedQuad[][] quads;
    private final boolean ambientOcclusion;
    private final int requirementMask;

    RtResolvedPart(RtResolvedQuad[][] quads, boolean ambientOcclusion) {
        Objects.requireNonNull(quads, "quads");
        if (quads.length != UNCULLED_BUCKET + 1) {
            throw new IllegalArgumentException("part must contain six directional buckets and one unculled bucket");
        }
        this.quads = new RtResolvedQuad[quads.length][];
        for (int bucket = 0; bucket < quads.length; bucket++) {
            this.quads[bucket] = Objects.requireNonNull(quads[bucket], "quad bucket").clone();
            for (RtResolvedQuad quad : this.quads[bucket]) Objects.requireNonNull(quad, "quad");
        }
        this.ambientOcclusion = ambientOcclusion;
        int requirements = ambientOcclusion ? RtSectionAssetRequirements.AMBIENT_OCCLUSION : 0;
        for (RtResolvedQuad[] bucket : this.quads) {
            for (RtResolvedQuad quad : bucket) {
                if (quad.animated()) requirements |= RtSectionAssetRequirements.ANIMATION_CLOCK;
            }
        }
        requirementMask = requirements;
    }

    RtResolvedQuad[] rawQuads(int bucket) {
        return quads[bucket];
    }

    public int quadCount(int bucket) {
        if (bucket < 0 || bucket >= quads.length) throw new IndexOutOfBoundsException(bucket);
        return quads[bucket].length;
    }

    public RtResolvedQuad quad(int bucket, int index) {
        if (bucket < 0 || bucket >= quads.length) throw new IndexOutOfBoundsException(bucket);
        return quads[bucket][index];
    }

    public boolean ambientOcclusion() {
        return ambientOcclusion;
    }

    int requirementMask() {
        return requirementMask;
    }
}
