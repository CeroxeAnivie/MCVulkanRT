package top.ceroxe.mcvulkanrt.renderer.oracle.bridge;

import java.util.Objects;

/** Pins bridge evidence to the exact unobfuscated 26.2 RT test-game baseline. */
public final class RendererBridgeBaseline {
    public static final String TARGET_JAR_SHA256 =
            "40896EE9F1E2BEC3C934DAAC7E93D41E9E3D9C2F8AE0CA366D52FFBFD1AFA290";

    private RendererBridgeBaseline() {
    }

    public static void requireTarget(RendererBridgeTimeline timeline) {
        Objects.requireNonNull(timeline, "timeline");
        if (!TARGET_JAR_SHA256.equals(timeline.baselineSha256())) {
            throw new IllegalArgumentException(
                    "renderer bridge timeline belongs to a different Minecraft baseline: "
                            + timeline.baselineSha256());
        }
    }
}
