package top.ceroxe.mcvulkanrt.integration.transientstate;

/** Cold Oracle view of one presentation-owned, fully committed debug gizmo command. */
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
