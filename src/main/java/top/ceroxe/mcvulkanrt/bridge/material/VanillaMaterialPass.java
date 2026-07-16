package top.ceroxe.mcvulkanrt.bridge.material;

import top.ceroxe.mcvulkanrt.renderer.DynamicMeshInstance;
import top.ceroxe.mcvulkanrt.renderer.rt.material.RtBlendMode;

import java.util.Objects;

/** Immutable bridge contract between a vanilla render pass and RT face material state. */
public record VanillaMaterialPass(
        int textureId,
        int tintRgba8,
        boolean tinted,
        boolean alphaCutout,
        RtBlendMode blendMode,
        int lightEmission,
        int foilMode,
        int outlineRgba8,
        boolean outlineOnly,
        boolean alwaysOnTop,
        boolean overlayEnabled,
        int overlayCoords,
        UvTransform uvTransform
) {
    public VanillaMaterialPass {
        if (textureId < 0) {
            throw new IllegalArgumentException("model texture id must not be negative");
        }
        if (lightEmission < 0 || lightEmission > 15) {
            throw new IllegalArgumentException("model light emission must be in [0, 15]");
        }
        if (foilMode < 0 || foilMode > 2) {
            throw new IllegalArgumentException("model foil mode must be in [0, 2]");
        }
        blendMode = Objects.requireNonNull(blendMode, "blendMode");
        if (outlineOnly && ((outlineRgba8 >>> 24) & 0xFF) == 0) {
            throw new IllegalArgumentException("outline-only model pass requires a visible outline color");
        }
        DynamicMeshInstance.FaceMaterial.requireValidOverlayCoords(overlayCoords);
        uvTransform = Objects.requireNonNull(uvTransform, "uvTransform");
    }

    public VanillaMaterialPass withOverlayCoords(int nextOverlayCoords) {
        DynamicMeshInstance.FaceMaterial.requireValidOverlayCoords(nextOverlayCoords);
        int effectiveOverlayCoords = overlayEnabled
                ? nextOverlayCoords
                : DynamicMeshInstance.FaceMaterial.NO_OVERLAY_COORDS;
        return overlayCoords == effectiveOverlayCoords
                ? this
                : copy(outlineRgba8, outlineOnly, alwaysOnTop, effectiveOverlayCoords);
    }

    public boolean translucent() {
        return blendMode.translucent();
    }

    public VanillaMaterialPass withOutlineColor(int argb, boolean nextOutlineOnly) {
        int nextOutlineRgba8 = argb == 0 ? 0 : argbToRgba8(argb);
        return outlineRgba8 == nextOutlineRgba8 && outlineOnly == nextOutlineOnly
                ? this
                : copy(nextOutlineRgba8, nextOutlineOnly, alwaysOnTop, overlayCoords);
    }

    public VanillaMaterialPass withAlwaysOnTop(boolean nextAlwaysOnTop) {
        return alwaysOnTop == nextAlwaysOnTop
                ? this
                : copy(outlineRgba8, outlineOnly, nextAlwaysOnTop, overlayCoords);
    }

    private VanillaMaterialPass copy(
            int nextOutlineRgba8,
            boolean nextOutlineOnly,
            boolean nextAlwaysOnTop,
            int nextOverlayCoords
    ) {
        return new VanillaMaterialPass(
                textureId,
                tintRgba8,
                tinted,
                alphaCutout,
                blendMode,
                lightEmission,
                foilMode,
                nextOutlineRgba8,
                nextOutlineOnly,
                nextAlwaysOnTop,
                overlayEnabled,
                nextOverlayCoords,
                uvTransform
        );
    }

    private static int argbToRgba8(int argb) {
        return ((argb >>> 16) & 0xFF)
                | (((argb >>> 8) & 0xFF) << 8)
                | ((argb & 0xFF) << 16)
                | (argb & 0xFF00_0000);
    }

    public record UvTransform(
            float uFromU,
            float uFromV,
            float uOffset,
            float vFromU,
            float vFromV,
            float vOffset,
            boolean wrap
    ) {
        public UvTransform {
            float[] values = {uFromU, uFromV, uOffset, vFromU, vFromV, vOffset};
            for (float value : values) {
                if (!Float.isFinite(value)) {
                    throw new IllegalArgumentException("model UV transform must be finite");
                }
            }
        }

        public static UvTransform identity() {
            return new UvTransform(1.0F, 0.0F, 0.0F, 0.0F, 1.0F, 0.0F, false);
        }

        public int pack(float u, float v) {
            float transformedU = uFromU * u + uFromV * v + uOffset;
            float transformedV = vFromU * u + vFromV * v + vOffset;
            if (wrap) {
                transformedU -= (float) Math.floor(transformedU);
                transformedV -= (float) Math.floor(transformedV);
            }
            return VanillaMaterialExtractor.packUv16(transformedU, transformedV);
        }
    }
}
