package top.ceroxe.mcvulkanrt.integration.transientstate;

/** Cold copy of one vanilla flame submission. */
public record RtFirePayloadSnapshot(
        float[] transform,
        float[] normalTransform,
        float rotationX,
        float rotationY,
        float rotationZ,
        float rotationW,
        float width,
        float height,
        int packedLight
) {
    public RtFirePayloadSnapshot {
        transform = transform.clone();
        normalTransform = normalTransform.clone();
    }

    @Override public float[] transform() { return transform.clone(); }
    @Override public float[] normalTransform() { return normalTransform.clone(); }
}
