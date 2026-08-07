package top.ceroxe.mcvulkanrt.integration.transientstate;

/** Cold Oracle copy of one presentation-owned name tag and its logical glyph run. */
public record RtNameTagSnapshot(
        float[] transform,
        double attachmentX,
        double attachmentY,
        double attachmentZ,
        float cameraRotationX,
        float cameraRotationY,
        float cameraRotationZ,
        float cameraRotationW,
        int entityId,
        int offset,
        boolean seeThrough,
        int packedLight,
        int backgroundColor,
        int[] codepoints,
        int[] textColors,
        int[] shadowColors,
        int[] fontHashes,
        byte[] styleFlags
) {
    public RtNameTagSnapshot {
        transform = transform.clone();
        codepoints = codepoints.clone();
        textColors = textColors.clone();
        shadowColors = shadowColors.clone();
        fontHashes = fontHashes.clone();
        styleFlags = styleFlags.clone();
    }

    @Override public float[] transform() { return transform.clone(); }
    @Override public int[] codepoints() { return codepoints.clone(); }
    @Override public int[] textColors() { return textColors.clone(); }
    @Override public int[] shadowColors() { return shadowColors.clone(); }
    @Override public int[] fontHashes() { return fontHashes.clone(); }
    @Override public byte[] styleFlags() { return styleFlags.clone(); }
}
