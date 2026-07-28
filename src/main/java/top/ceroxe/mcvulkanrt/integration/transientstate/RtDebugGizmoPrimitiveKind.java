package top.ceroxe.mcvulkanrt.integration.transientstate;

/** Closed primitive inventory consumed by Minecraft's target-26.2 GizmoFeatureRenderer. */
public enum RtDebugGizmoPrimitiveKind {
    POINT(1, false),
    LINE(2, false),
    QUAD(4, false),
    TRIANGLE_FAN(-1, false),
    TEXT(1, true);

    private final int fixedVertexCount;
    private final boolean text;

    RtDebugGizmoPrimitiveKind(int fixedVertexCount, boolean text) {
        this.fixedVertexCount = fixedVertexCount;
        this.text = text;
    }

    void validate(int vertices, int glyphs) {
        boolean validVertices = fixedVertexCount < 0 ? vertices >= 3 : vertices == fixedVertexCount;
        if (!validVertices || text != (glyphs > 0) || (!text && glyphs != 0)) {
            throw new IllegalArgumentException("debug gizmo primitive shape is invalid");
        }
    }
}
