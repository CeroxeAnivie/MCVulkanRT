package top.ceroxe.mcvulkanrt.integration.transientstate;

/** Cold-test/consumer view of one fully committed debug gizmo command. */
public record RtDebugGizmoSnapshot(
        RtDebugGizmoPrimitiveKind kind,
        boolean opaque,
        boolean onTop,
        int color,
        float scalar,
        boolean leftAdjustmentPresent,
        double leftAdjustment,
        double[] vertices,
        int[] codepoints
) {
}
