package top.ceroxe.mcvulkanrt.integration.scene;

import net.minecraft.network.chat.Component;

import java.util.Objects;

/** Preformatted immutable HUD state so the render path performs no telemetry aggregation. */
public record RtTakeoverHudSnapshot(
        Component stateLine,
        Component fpsLine,
        int stateColor
) {
    public RtTakeoverHudSnapshot {
        Objects.requireNonNull(stateLine, "stateLine");
        Objects.requireNonNull(fpsLine, "fpsLine");
    }
}
