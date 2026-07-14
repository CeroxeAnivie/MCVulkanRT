package top.ceroxe.mcvulkanrt.renderer;

import java.util.List;
import java.util.Objects;

/** Frame-local transform and complete face-material state for shared RT geometry. */
public final class DynamicMeshInstance {
    private final DynamicMeshAsset asset;
    private final AffineTransform transform;
    private final List<FaceMaterial> faceMaterials;
    private final int hashCode;

    public DynamicMeshInstance(
            DynamicMeshAsset asset,
            AffineTransform transform,
            List<FaceMaterial> faceMaterials
    ) {
        this.asset = Objects.requireNonNull(asset, "asset");
        this.transform = Objects.requireNonNull(transform, "transform");
        this.faceMaterials = List.copyOf(Objects.requireNonNull(faceMaterials, "faceMaterials"));
        if (this.faceMaterials.size() != asset.faceCount()) {
            throw new IllegalArgumentException("dynamic mesh material count must match asset face count");
        }
        this.hashCode = computeHashCode();
    }

    public DynamicMeshAsset asset() {
        return asset;
    }

    public AffineTransform transform() {
        return transform;
    }

    public List<FaceMaterial> faceMaterials() {
        return faceMaterials;
    }

    public FaceMaterial faceMaterial(int faceIndex) {
        return faceMaterials.get(faceIndex);
    }

    private int computeHashCode() {
        int result = asset.hashCode();
        result = 31 * result + transform.hashCode();
        return 31 * result + faceMaterials.hashCode();
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof DynamicMeshInstance that
                && asset.equals(that.asset)
                && transform.equals(that.transform)
                && faceMaterials.equals(that.faceMaterials);
    }

    @Override
    public int hashCode() {
        return hashCode;
    }

    public record FaceMaterial(
            int textureId,
            int uv0,
            int uv1,
            int uv2,
            int uv3,
            int tintRgba8,
            boolean tinted,
            boolean alphaCutout,
            boolean translucent,
            int lightEmission,
            int foilMode
    ) {
        public FaceMaterial {
            if (textureId < 0) {
                throw new IllegalArgumentException("dynamic mesh texture id must not be negative");
            }
            if (lightEmission < 0 || lightEmission > 15) {
                throw new IllegalArgumentException("dynamic mesh light emission must be in [0, 15]");
            }
            if (foilMode < 0 || foilMode > 2) {
                throw new IllegalArgumentException("dynamic mesh foil mode must be in [0, 2]");
            }
        }
    }

    /** Vulkan-compatible row-major 3x4 object-to-world transform. */
    public record AffineTransform(
            float m00, float m01, float m02, float m03,
            float m10, float m11, float m12, float m13,
            float m20, float m21, float m22, float m23
    ) {
        public AffineTransform {
            if (!Float.isFinite(m00) || !Float.isFinite(m01) || !Float.isFinite(m02) || !Float.isFinite(m03)
                    || !Float.isFinite(m10) || !Float.isFinite(m11) || !Float.isFinite(m12) || !Float.isFinite(m13)
                    || !Float.isFinite(m20) || !Float.isFinite(m21) || !Float.isFinite(m22) || !Float.isFinite(m23)) {
                throw new IllegalArgumentException("dynamic mesh instance transform must be finite");
            }
            float determinant = m00 * (m11 * m22 - m12 * m21)
                    - m01 * (m10 * m22 - m12 * m20)
                    + m02 * (m10 * m21 - m11 * m20);
            if (!Float.isFinite(determinant) || Math.abs(determinant) < 1.0E-8F) {
                throw new IllegalArgumentException("dynamic mesh instance transform must be invertible");
            }
        }

        public static AffineTransform identity() {
            return new AffineTransform(
                    1.0F, 0.0F, 0.0F, 0.0F,
                    0.0F, 1.0F, 0.0F, 0.0F,
                    0.0F, 0.0F, 1.0F, 0.0F
            );
        }

        public float translateX() {
            return m03;
        }

        public float translateY() {
            return m13;
        }

        public float translateZ() {
            return m23;
        }

        public float value(int index) {
            return switch (index) {
                case 0 -> m00;
                case 1 -> m01;
                case 2 -> m02;
                case 3 -> m03;
                case 4 -> m10;
                case 5 -> m11;
                case 6 -> m12;
                case 7 -> m13;
                case 8 -> m20;
                case 9 -> m21;
                case 10 -> m22;
                case 11 -> m23;
                default -> throw new IndexOutOfBoundsException(index);
            };
        }
    }
}
