package top.ceroxe.mcvulkanrt.integration.transientstate;

import org.joml.Matrix4fc;
import org.joml.Quaternionfc;

/**
 * Bounded glyph-run payload for entity name tags.
 *
 * <p>No Component, Style, Font, or other Minecraft object survives the call. Each tag points at a
 * contiguous glyph range, allowing G12 to build the presentation pass without reparsing chat
 * components or silently delegating text back to vanilla.</p>
 */
final class RtNameTagPayloadBuffer {
    static final int GLYPH_CAPACITY = 1 << 17;
    private static final int TAG_CAPACITY = RtTransientKind.ENTITY_NAME_TAG.maximumPerFrame();

    private final RtMatrix4fStore transforms = new RtMatrix4fStore(TAG_CAPACITY);
    private final double[] attachment = new double[TAG_CAPACITY * 3];
    private final float[] cameraRotation = new float[TAG_CAPACITY * 4];
    private final int[] entityIds = new int[TAG_CAPACITY];
    private final int[] offsets = new int[TAG_CAPACITY];
    private final int[] packedLights = new int[TAG_CAPACITY];
    private final int[] backgroundColors = new int[TAG_CAPACITY];
    private final int[] firstGlyphs = new int[TAG_CAPACITY];
    private final int[] glyphCounts = new int[TAG_CAPACITY];
    private final byte[] seeThrough = new byte[TAG_CAPACITY];

    private final int[] codepoints = new int[GLYPH_CAPACITY];
    private final int[] textColors = new int[GLYPH_CAPACITY];
    private final int[] shadowColors = new int[GLYPH_CAPACITY];
    private final int[] fontHashes = new int[GLYPH_CAPACITY];
    private final byte[] styleFlags = new byte[GLYPH_CAPACITY];

    private int tagSize;
    private int glyphSize;
    private boolean tagOpen;

    void clear() {
        tagSize = 0;
        glyphSize = 0;
        tagOpen = false;
    }

    boolean beginTag(
            Matrix4fc transform, Quaternionfc cameraOrientation,
            int entityId, double attachmentX, double attachmentY, double attachmentZ,
            int offset, boolean seeThrough, int packedLight, int backgroundColor
    ) {
        if (tagOpen) throw new IllegalStateException("name-tag payload capture is reentrant");
        if (tagSize == TAG_CAPACITY) return false;
        if (cameraOrientation == null || !cameraOrientation.isFinite() || entityId < 0
                || !Double.isFinite(attachmentX) || !Double.isFinite(attachmentY)
                || !Double.isFinite(attachmentZ) || !validPackedLight(packedLight)) {
            throw new IllegalArgumentException("invalid name-tag payload");
        }
        int index = tagSize;
        transforms.write(index, transform);
        int vector = index * 3;
        attachment[vector] = attachmentX;
        attachment[vector + 1] = attachmentY;
        attachment[vector + 2] = attachmentZ;
        int rotation = index * 4;
        cameraRotation[rotation] = cameraOrientation.x();
        cameraRotation[rotation + 1] = cameraOrientation.y();
        cameraRotation[rotation + 2] = cameraOrientation.z();
        cameraRotation[rotation + 3] = cameraOrientation.w();
        entityIds[index] = entityId;
        offsets[index] = offset;
        packedLights[index] = packedLight;
        backgroundColors[index] = backgroundColor;
        this.seeThrough[index] = (byte) (seeThrough ? 1 : 0);
        firstGlyphs[index] = glyphSize;
        glyphCounts[index] = 0;
        tagOpen = true;
        return true;
    }

    boolean addGlyph(int codepoint, int textColor, int shadowColor, int fontHash, int flags) {
        if (!tagOpen) throw new IllegalStateException("name-tag glyph has no tag owner");
        if (!Character.isValidCodePoint(codepoint) || (flags & ~0x1f) != 0) {
            throw new IllegalArgumentException("invalid name-tag glyph payload");
        }
        if (glyphSize == GLYPH_CAPACITY) return false;
        this.codepoints[glyphSize] = codepoint;
        textColors[glyphSize] = textColor;
        shadowColors[glyphSize] = shadowColor;
        fontHashes[glyphSize] = fontHash;
        styleFlags[glyphSize] = (byte) flags;
        glyphSize++;
        glyphCounts[tagSize]++;
        return true;
    }

    void endTag() {
        if (!tagOpen) throw new IllegalStateException("name-tag payload is not open");
        tagOpen = false;
        tagSize++;
    }

    void abortTag() {
        if (!tagOpen) return;
        glyphSize = firstGlyphs[tagSize];
        glyphCounts[tagSize] = 0;
        tagOpen = false;
    }

    int size() { return tagSize; }
    int glyphSize() { return glyphSize; }
    boolean tagOpen() { return tagOpen; }

    long payloadBytes() {
        return tagSize * (RtMatrix4fStore.bytesPerEntry() + 3L * Double.BYTES
                + 4L * Float.BYTES + 7L * Integer.BYTES + Byte.BYTES)
                + glyphSize * (4L * Integer.BYTES + Byte.BYTES);
    }

    private static boolean validPackedLight(int value) {
        int block = value >>> 4 & 0x0f;
        int sky = value >>> 20 & 0x0f;
        return value == (block << 4 | sky << 20);
    }
}
