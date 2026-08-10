package top.ceroxe.mcvulkanrt.integration.scene;

import top.ceroxe.mcvulkanrt.integration.capture.RtMaterialBinding;

/**
 * Neutral material enrichment owned by the capture-first dynamic lane.
 *
 * <p>The binding deliberately remains raster-semantic. Resource-pack PBR interpretation belongs
 * to a later resolver and cannot change this identity/revision contract.</p>
 */
public record RtDynamicMaterial(
        long materialId,
        long revision,
        long textureId,
        int blendMode,
        float alphaCutoff,
        int tintRgba8
) {
    public RtDynamicMaterial {
        if (materialId == 0L) throw new IllegalArgumentException("material identity must be non-zero");
        if (revision < 0L) throw new IllegalArgumentException("material revision must be non-negative");
        if (textureId == 0L) throw new IllegalArgumentException("material texture identity must be non-zero");
        if (blendMode < 0 || blendMode > 3) throw new IllegalArgumentException("blendMode outside neutral range");
        if (!Float.isFinite(alphaCutoff) || alphaCutoff < 0.0F || alphaCutoff > 1.0F) {
            throw new IllegalArgumentException("alphaCutoff outside [0,1]");
        }
    }

    public RtMaterialBinding binding() {
        return new RtMaterialBinding(materialId, textureId, blendMode, alphaCutoff);
    }
}
