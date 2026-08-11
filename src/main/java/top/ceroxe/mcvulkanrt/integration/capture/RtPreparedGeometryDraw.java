package top.ceroxe.mcvulkanrt.integration.capture;

import java.util.Objects;

/** One detached triangle draw copied before StagedVertexBuffer releases its CPU slices. */
public final class RtPreparedGeometryDraw {
    private final RtVertexLayout layout;
    private final byte[] vertexBytes;
    private final int[] triangleIndices;
    private final RtPreparedMaterialDefinition material;
    private final float[] textureTransform;

    /** Public callers retain their arrays; the immutable draw therefore copies defensively. */
    public RtPreparedGeometryDraw(
            RtVertexLayout layout,
            byte[] vertexBytes,
            int[] triangleIndices,
            RtPreparedMaterialDefinition material,
            float[] textureTransform
    ) {
        this(layout, vertexBytes, triangleIndices, material, textureTransform, false);
    }

    /** Capture-private ownership transfer for arrays allocated solely for this draw. */
    static RtPreparedGeometryDraw takeOwnership(
            RtVertexLayout layout,
            byte[] vertexBytes,
            int[] triangleIndices,
            RtPreparedMaterialDefinition material,
            float[] textureTransform
    ) {
        return new RtPreparedGeometryDraw(
                layout, vertexBytes, triangleIndices, material, textureTransform, true
        );
    }

    private RtPreparedGeometryDraw(
            RtVertexLayout layout,
            byte[] vertexBytes,
            int[] triangleIndices,
            RtPreparedMaterialDefinition material,
            float[] textureTransform,
            boolean takeOwnership
    ) {
        this.layout = Objects.requireNonNull(layout, "layout");
        byte[] vertices = Objects.requireNonNull(vertexBytes, "vertexBytes");
        int[] indices = Objects.requireNonNull(triangleIndices, "triangleIndices");
        this.vertexBytes = takeOwnership ? vertices : vertices.clone();
        this.triangleIndices = takeOwnership ? indices : indices.clone();
        this.material = Objects.requireNonNull(material, "material");
        this.textureTransform = textureTransform == null ? null
                : takeOwnership ? textureTransform : textureTransform.clone();
        validate();
    }

    private void validate() {
        if (vertexBytes.length == 0 || vertexBytes.length % layout.stride() != 0
                || triangleIndices.length == 0 || triangleIndices.length % 3 != 0) {
            throw new IllegalArgumentException("prepared geometry buffers are not complete triangles");
        }
        int vertexCount = vertexBytes.length / layout.stride();
        for (int index : triangleIndices) {
            if (index < 0 || index >= vertexCount) {
                throw new IllegalArgumentException("prepared geometry index is outside the vertex buffer");
            }
        }
        if (textureTransform != null && textureTransform.length != 16) {
            throw new IllegalArgumentException("texture transform must contain 16 values");
        }
    }

    public RtVertexLayout layout() { return layout; }
    public byte[] vertexBytes() { return vertexBytes.clone(); }
    public int[] triangleIndices() { return triangleIndices.clone(); }
    public RtPreparedMaterialDefinition material() { return material; }
    public float[] textureTransform() {
        return textureTransform == null ? null : textureTransform.clone();
    }

    byte[] ownedVertexBytes() { return vertexBytes; }
    int[] ownedTriangleIndices() { return triangleIndices; }
    float[] ownedTextureTransform() { return textureTransform; }
    int vertexCount() { return vertexBytes.length / layout.stride(); }
    long retainedBytes() {
        return (long) vertexBytes.length + (long) triangleIndices.length * Integer.BYTES
                + (textureTransform == null ? 0L : 16L * Float.BYTES);
    }
}
