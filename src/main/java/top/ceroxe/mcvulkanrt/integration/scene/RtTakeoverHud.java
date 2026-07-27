package top.ceroxe.mcvulkanrt.integration.scene;

import net.minecraft.network.chat.Component;

import java.util.Objects;

/** Observation-only publication point between the G8 owner tick and Minecraft HUD extraction. */
public final class RtTakeoverHud {
    private static final Component FPS_NOT_AVAILABLE = Component.literal("RT FPS: N/A");
    private static final RtTakeoverHudSnapshot[] SNAPSHOTS = createSnapshots();
    private static volatile RtTakeoverHudSnapshot current =
            SNAPSHOTS[RtSceneTakeoverState.HOST_ONLY.ordinal()];

    private RtTakeoverHud() {
    }

    public static RtTakeoverHudSnapshot current() {
        return current;
    }

    public static void publish(RtSceneTakeoverState state) {
        // G8 publishes on every client tick. Reuse the immutable enum-indexed snapshot so HUD
        // observation remains a single volatile store instead of allocating text and records on
        // an otherwise unchanged hot path.
        current = SNAPSHOTS[Objects.requireNonNull(state, "state").ordinal()];
    }

    private static RtTakeoverHudSnapshot[] createSnapshots() {
        RtSceneTakeoverState[] states = RtSceneTakeoverState.values();
        RtTakeoverHudSnapshot[] snapshots = new RtTakeoverHudSnapshot[states.length];
        for (RtSceneTakeoverState state : states) {
            snapshots[state.ordinal()] = new RtTakeoverHudSnapshot(
                    Component.literal("RT: " + displayName(state)),
                    FPS_NOT_AVAILABLE,
                    color(state)
            );
        }
        return snapshots;
    }

    private static String displayName(RtSceneTakeoverState state) {
        return switch (state) {
            case HOST_ONLY -> "HOST ONLY";
            case SCENE_ACCEPTED -> "SCENE ACCEPTED";
            case FRAME_SCHEDULED -> "FRAME SCHEDULED";
            case RT_PRESENTING -> "RT PRESENTING";
            case BLOCKED -> "BLOCKED";
            case FAILED -> "FAILED";
        };
    }

    private static int color(RtSceneTakeoverState state) {
        return switch (state) {
            case HOST_ONLY -> 0xffb8c0cc;
            case SCENE_ACCEPTED -> 0xff62d98b;
            case FRAME_SCHEDULED -> 0xff63b3ed;
            case RT_PRESENTING -> 0xfff7d154;
            case BLOCKED -> 0xffffb454;
            case FAILED -> 0xffff6b6b;
        };
    }
}
