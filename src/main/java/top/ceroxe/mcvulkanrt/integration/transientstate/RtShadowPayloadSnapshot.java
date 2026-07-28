package top.ceroxe.mcvulkanrt.integration.transientstate;

/** Cold copy of the exact bounds consumed by vanilla's entity-shadow renderer. */
public record RtShadowPayloadSnapshot(
        float[] transform,
        float radius,
        float relativeX,
        float relativeY,
        float relativeZ,
        float minX,
        float minY,
        float minZ,
        float maxX,
        float maxZ,
        float alpha
) {
    public RtShadowPayloadSnapshot { transform = transform.clone(); }
    @Override public float[] transform() { return transform.clone(); }
}
