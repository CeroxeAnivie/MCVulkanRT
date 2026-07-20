package top.ceroxe.mcvulkanrt.renderer.oracle.bridge;

import java.util.Objects;

/** Narrow producer port; renderer subsystems never need to know recorder or replay implementations. */
@FunctionalInterface
public interface RendererBridgeSink {
    boolean publish(RendererBridgeObservation observation);

    static RendererBridgeSink disabled() {
        return DisabledHolder.INSTANCE;
    }

    static RendererBridgeSink require(RendererBridgeSink sink) {
        return Objects.requireNonNull(sink, "sink");
    }

    final class DisabledHolder {
        private static final RendererBridgeSink INSTANCE = observation -> {
            Objects.requireNonNull(observation, "observation");
            return false;
        };

        private DisabledHolder() {
        }
    }
}
