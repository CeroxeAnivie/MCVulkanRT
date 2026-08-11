package top.ceroxe.mcvulkanrt.integration.capture;

import java.util.Objects;

/**
 * A bounded, three-layer candidate assembled before vanilla commits a compiled section.
 *
 * <p>The object owns only immutable Render IR sections. It deliberately has no reference to a
 * Minecraft mesh or task; the mixin keeps that boundary object at the edge and drops this candidate
 * when vanilla cancels or releases the candidate. Runtime publication is atomic at section scope.
 */
public final class RtTerrainCaptureTransaction {
    private final long sectionNode;
    private RtRenderIrSection solid;
    private RtRenderIrSection cutout;
    private RtRenderIrSection translucent;
    private long solidFingerprint;
    private long cutoutFingerprint;
    private long translucentFingerprint;
    private int observedLayers;
    private long pendingBytes;
    private boolean failed;
    private boolean closed;

    RtTerrainCaptureTransaction(long sectionNode) {
        if (sectionNode == 0L) {
            throw new IllegalArgumentException("sectionNode must be non-zero");
        }
        this.sectionNode = sectionNode;
    }

    public long sectionNode() {
        return sectionNode;
    }

    public int observedLayers() {
        return observedLayers;
    }

    public long pendingBytes() {
        return pendingBytes;
    }

    public boolean failed() {
        return failed;
    }

    boolean hasLayer(int layerId) {
        return (observedLayers & bit(layerId)) != 0;
    }

    RtRenderIrSection section(int layerId) {
        return switch (layerId) {
            case RtTerrainCaptureRuntime.SOLID_LAYER -> solid;
            case RtTerrainCaptureRuntime.CUTOUT_LAYER -> cutout;
            case RtTerrainCaptureRuntime.TRANSLUCENT_LAYER -> translucent;
            default -> throw new IllegalArgumentException("layerId is outside the transaction range");
        };
    }

    long fingerprint(int layerId) {
        return switch (layerId) {
            case RtTerrainCaptureRuntime.SOLID_LAYER -> solidFingerprint;
            case RtTerrainCaptureRuntime.CUTOUT_LAYER -> cutoutFingerprint;
            case RtTerrainCaptureRuntime.TRANSLUCENT_LAYER -> translucentFingerprint;
            default -> throw new IllegalArgumentException("layerId is outside the transaction range");
        };
    }

    void observe(int layerId, RtRenderIrSection candidate, long fingerprint) {
        Objects.requireNonNull(candidate, "candidate");
        int layerBit = bit(layerId);
        if ((observedLayers & layerBit) != 0) {
            throw new IllegalStateException("transaction layer was staged twice");
        }
        if (candidate.layerId() != layerId || candidate.sectionKey()
                != RtTerrainCaptureRuntime.geometryIdentity(sectionNode, layerId)) {
            throw new IllegalArgumentException("candidate identity does not belong to transaction");
        }
        observedLayers |= layerBit;
        if (layerId == RtTerrainCaptureRuntime.SOLID_LAYER) {
            solid = candidate;
            solidFingerprint = fingerprint;
        } else if (layerId == RtTerrainCaptureRuntime.CUTOUT_LAYER) {
            cutout = candidate;
            cutoutFingerprint = fingerprint;
        } else {
            translucent = candidate;
            translucentFingerprint = fingerprint;
        }
        pendingBytes += candidate.totalBytes();
    }

    void observeReuse(int layerId, long fingerprint) {
        int layerBit = bit(layerId);
        if ((observedLayers & layerBit) != 0) {
            throw new IllegalStateException("transaction layer was observed twice");
        }
        observedLayers |= layerBit;
        if (layerId == RtTerrainCaptureRuntime.SOLID_LAYER) solidFingerprint = fingerprint;
        else if (layerId == RtTerrainCaptureRuntime.CUTOUT_LAYER) cutoutFingerprint = fingerprint;
        else translucentFingerprint = fingerprint;
    }

    void fail() {
        failed = true;
    }

    void close() {
        closed = true;
        solid = null;
        cutout = null;
        translucent = null;
        pendingBytes = 0L;
    }

    boolean closed() {
        return closed;
    }

    private static int bit(int layerId) {
        if (layerId == RtTerrainCaptureRuntime.SOLID_LAYER) return 1;
        if (layerId == RtTerrainCaptureRuntime.CUTOUT_LAYER) return 2;
        if (layerId == RtTerrainCaptureRuntime.TRANSLUCENT_LAYER) return 4;
        throw new IllegalArgumentException("layerId is outside the transaction range");
    }
}
