package top.ceroxe.mcvulkanrt.integration.asset;

import java.util.Objects;

/** One detached baked quad. Array storage is private and only scalar reads cross the boundary. */
public final class RtResolvedQuad {
    private final float[] positions;
    private final float[] textureCoordinates;
    private final long materialId;
    private final int tintIndex;
    private final int faceDirection;
    private final boolean shade;
    private final int lightEmission;
    private final boolean animated;

    RtResolvedQuad(
            float[] positions,
            float[] textureCoordinates,
            long materialId,
            int tintIndex,
            int faceDirection,
            boolean shade,
            int lightEmission,
            boolean animated
    ) {
        this.positions = requireFinite(positions, 12, "positions");
        this.textureCoordinates = requireFinite(textureCoordinates, 8, "textureCoordinates");
        if (materialId < 0L) throw new IllegalArgumentException("materialId must be non-negative");
        if (tintIndex < -1) throw new IllegalArgumentException("tintIndex must be -1 or non-negative");
        if (faceDirection < 0 || faceDirection >= 6) {
            throw new IllegalArgumentException("faceDirection must identify one vanilla direction");
        }
        if (lightEmission < 0 || lightEmission > 15) {
            throw new IllegalArgumentException("lightEmission must be within [0, 15]");
        }
        this.materialId = materialId;
        this.tintIndex = tintIndex;
        this.faceDirection = faceDirection;
        this.shade = shade;
        this.lightEmission = lightEmission;
        this.animated = animated;
    }

    public float position(int vertex, int component) {
        requireVertexComponent(vertex, component, 3);
        return positions[vertex * 3 + component];
    }

    public float textureCoordinate(int vertex, int component) {
        requireVertexComponent(vertex, component, 2);
        return textureCoordinates[vertex * 2 + component];
    }

    public long materialId() {
        return materialId;
    }

    public int tintIndex() {
        return tintIndex;
    }

    public int faceDirection() {
        return faceDirection;
    }

    public boolean shade() {
        return shade;
    }

    public int lightEmission() {
        return lightEmission;
    }

    public boolean animated() {
        return animated;
    }

    private static float[] requireFinite(float[] values, int length, String name) {
        float[] copy = Objects.requireNonNull(values, name).clone();
        if (copy.length != length) throw new IllegalArgumentException(name + " has the wrong shape");
        for (float value : copy) {
            if (!Float.isFinite(value)) throw new IllegalArgumentException(name + " must be finite");
        }
        return copy;
    }

    private static void requireVertexComponent(int vertex, int component, int components) {
        if (vertex < 0 || vertex >= 4 || component < 0 || component >= components) {
            throw new IndexOutOfBoundsException("quad vertex/component is outside its shape");
        }
    }
}
