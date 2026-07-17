package top.ceroxe.mcvulkanrt.renderer.scene;

import java.util.List;
import java.util.Objects;

/** Immutable, bounded runtime evidence that can be validated without Minecraft or a GPU. */
public record SectionOracleReplayBundle(
        int formatVersion,
        long sessionId,
        long droppedTracePairs,
        long droppedEvents,
        List<SectionOracleReplay.Event> events
) {
    public static final int FORMAT_VERSION = 1;

    public SectionOracleReplayBundle {
        if (formatVersion != FORMAT_VERSION) {
            throw new IllegalArgumentException("unsupported oracle replay bundle format: " + formatVersion);
        }
        if (sessionId < 0L || droppedTracePairs < 0L || droppedEvents < 0L) {
            throw new IllegalArgumentException("bundle counters must be non-negative");
        }
        events = List.copyOf(Objects.requireNonNull(events, "events"));
    }

    public SectionOracleReplay.Result replay() {
        if (droppedTracePairs != 0L || droppedEvents != 0L) {
            return SectionOracleReplay.Result.rejected(
                    SectionOracleReplay.EventKind.WAIT_STABLE,
                    null,
                    "captureIncomplete",
                    -1L
            );
        }
        SectionOracleReplay replay = new SectionOracleReplay();
        SectionOracleReplay.Result result = SectionOracleReplay.Result.accepted(
                SectionOracleReplay.EventKind.WAIT_STABLE
        );
        for (SectionOracleReplay.Event event : events) {
            result = replay.apply(event);
            if (!result.accepted()) {
                return result;
            }
        }
        return result;
    }
}
