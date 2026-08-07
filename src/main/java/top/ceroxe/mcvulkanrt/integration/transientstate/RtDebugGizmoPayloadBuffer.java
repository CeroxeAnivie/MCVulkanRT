package top.ceroxe.mcvulkanrt.integration.transientstate;

/**
 * Transactional, bounded gizmo command/vertex/text storage.
 *
 * <p>Backing arrays are allocated only when a debug gizmo is actually submitted. They are then
 * retained and cursor-reused, so normal gameplay pays no resident-buffer cost and debug-heavy
 * steady frames allocate nothing. Text codepoints are presentation Oracle evidence, not frozen
 * font-atlas glyph quads and not RT scene geometry.</p>
 */
final class RtDebugGizmoPayloadBuffer {
    private static final int MAX_COMMANDS = RtTransientKind.DEBUG_GIZMO.maximumPerFrame();
    private static final int MAX_VERTICES = 1 << 16;
    private static final int MAX_GLYPHS = 1 << 16;
    private static final RtDebugGizmoPrimitiveKind[] KINDS = RtDebugGizmoPrimitiveKind.values();

    private byte[] kinds;
    private byte[] flags;
    private int[] colors;
    private float[] scalars;
    private double[] leftAdjustments;
    private int[] firstVertices;
    private int[] vertexCounts;
    private int[] firstGlyphs;
    private int[] glyphCounts;
    private double[] vertices;
    private int[] codepoints;
    private int commandCount;
    private int vertexCount;
    private int glyphCount;
    private boolean commandOpen;
    private int expectedVertices;
    private int expectedGlyphs;
    private int openVertexStart;
    private int openGlyphStart;

    void clear() {
        commandOpen = false;
        commandCount = 0;
        vertexCount = 0;
        glyphCount = 0;
    }

    boolean begin(
            RtDebugGizmoPrimitiveKind kind,
            boolean opaque,
            boolean onTop,
            int color,
            float scalar,
            boolean leftAdjustmentPresent,
            double leftAdjustment,
            int verticesRequired,
            int glyphsRequired
    ) {
        if (commandOpen) throw new IllegalStateException("debug gizmo command reentered");
        if (kind == null || !Float.isFinite(scalar) || scalar <= 0.0f
                || !Double.isFinite(leftAdjustment)) {
            throw new IllegalArgumentException("debug gizmo appearance is invalid");
        }
        kind.validate(verticesRequired, glyphsRequired);
        if (commandCount == MAX_COMMANDS
                || verticesRequired > MAX_VERTICES - vertexCount
                || glyphsRequired > MAX_GLYPHS - glyphCount) return false;
        ensureStorage();
        int command = commandCount;
        kinds[command] = (byte) kind.ordinal();
        flags[command] = (byte) ((opaque ? 1 : 0) | (onTop ? 2 : 0)
                | (leftAdjustmentPresent ? 4 : 0));
        colors[command] = color;
        scalars[command] = scalar;
        leftAdjustments[command] = leftAdjustment;
        firstVertices[command] = vertexCount;
        vertexCounts[command] = verticesRequired;
        firstGlyphs[command] = glyphCount;
        glyphCounts[command] = glyphsRequired;
        expectedVertices = verticesRequired;
        expectedGlyphs = glyphsRequired;
        openVertexStart = vertexCount;
        openGlyphStart = glyphCount;
        commandOpen = true;
        return true;
    }

    boolean addVertex(double x, double y, double z) {
        if (!commandOpen) throw new IllegalStateException("debug gizmo command is not open");
        if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)) {
            throw new IllegalArgumentException("debug gizmo vertex must be finite");
        }
        if (vertexCount - openVertexStart == expectedVertices) return false;
        int offset = vertexCount * 3;
        vertices[offset] = x;
        vertices[offset + 1] = y;
        vertices[offset + 2] = z;
        vertexCount++;
        return true;
    }

    boolean addCodepoint(int codepoint) {
        if (!commandOpen) throw new IllegalStateException("debug gizmo command is not open");
        if (!Character.isValidCodePoint(codepoint)) {
            throw new IllegalArgumentException("debug gizmo codepoint is invalid");
        }
        if (glyphCount - openGlyphStart == expectedGlyphs) return false;
        codepoints[glyphCount++] = codepoint;
        return true;
    }

    boolean end(boolean commit) {
        if (!commandOpen) return false;
        boolean complete = vertexCount - openVertexStart == expectedVertices
                && glyphCount - openGlyphStart == expectedGlyphs;
        commandOpen = false;
        if (!commit || !complete) {
            vertexCount = openVertexStart;
            glyphCount = openGlyphStart;
            return false;
        }
        commandCount++;
        return true;
    }

    boolean commandOpen() { return commandOpen; }
    int size() { return commandCount; }

    long payloadBytes() {
        return commandCount * (2L * Byte.BYTES + 5L * Integer.BYTES
                + Float.BYTES + Double.BYTES)
                + vertexCount * 3L * Double.BYTES
                + glyphCount * (long) Integer.BYTES;
    }

    RtDebugGizmoSnapshot snapshot(int index) {
        if (index < 0 || index >= commandCount) throw new IndexOutOfBoundsException(index);
        int vertexLength = vertexCounts[index] * 3;
        double[] vertexCopy = new double[vertexLength];
        System.arraycopy(vertices, firstVertices[index] * 3, vertexCopy, 0, vertexLength);
        int[] glyphCopy = new int[glyphCounts[index]];
        System.arraycopy(codepoints, firstGlyphs[index], glyphCopy, 0, glyphCopy.length);
        return new RtDebugGizmoSnapshot(
                KINDS[kinds[index]],
                (flags[index] & 1) != 0,
                (flags[index] & 2) != 0,
                colors[index], scalars[index], (flags[index] & 4) != 0,
                leftAdjustments[index], vertexCopy, glyphCopy
        );
    }

    private void ensureStorage() {
        if (kinds != null) return;
        kinds = new byte[MAX_COMMANDS];
        flags = new byte[MAX_COMMANDS];
        colors = new int[MAX_COMMANDS];
        scalars = new float[MAX_COMMANDS];
        leftAdjustments = new double[MAX_COMMANDS];
        firstVertices = new int[MAX_COMMANDS];
        vertexCounts = new int[MAX_COMMANDS];
        firstGlyphs = new int[MAX_COMMANDS];
        glyphCounts = new int[MAX_COMMANDS];
        vertices = new double[MAX_VERTICES * 3];
        codepoints = new int[MAX_GLYPHS];
    }
}
