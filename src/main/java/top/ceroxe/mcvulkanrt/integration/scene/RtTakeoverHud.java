package top.ceroxe.mcvulkanrt.integration.scene;

import net.minecraft.network.chat.Component;

import java.util.Objects;

/** Observation-only publication point with an explicit G8-to-G9 single-writer handoff. */
public final class RtTakeoverHud {
    private static final Component FPS_NOT_AVAILABLE = Component.literal("RT FPS: N/A");
    private static final Component FPS_MEASURING = Component.literal("RT FPS: measuring");
    private static final RtTakeoverHudSnapshot[] SNAPSHOTS = createSnapshots();
    private static volatile RtTakeoverHudSnapshot current =
            SNAPSHOTS[RtSceneTakeoverState.HOST_ONLY.ordinal()];
    private static volatile boolean frameOwnerActive;
    private static volatile boolean presentationOwnerActive;
    private static RtSceneTakeoverState lastPresentationState;
    private static int lastPresentationFps = Integer.MIN_VALUE;

    private RtTakeoverHud() {
    }

    public static RtTakeoverHudSnapshot current() {
        return current;
    }

    public static void publishScene(RtSceneTakeoverState state) {
        if (frameOwnerActive) return;
        publishOwned(state);
    }

    public static void activateFrameOwner() {
        if (frameOwnerActive) {
            throw new IllegalStateException("takeover HUD frame owner was activated twice");
        }
        frameOwnerActive = true;
    }

    public static void publishFrame(RtSceneTakeoverState state) {
        if (!frameOwnerActive || presentationOwnerActive) return;
        publishOwned(state);
    }

    public static void activatePresentationOwner() {
        if (!frameOwnerActive) {
            throw new IllegalStateException("presentation HUD owner requires the G9 frame owner");
        }
        if (presentationOwnerActive) {
            throw new IllegalStateException("takeover HUD presentation owner was activated twice");
        }
        presentationOwnerActive = true;
    }

    public static void publishPresentation(RtSceneTakeoverState state, int framesPerSecond) {
        if (!presentationOwnerActive) return;
        RtSceneTakeoverState checked = Objects.requireNonNull(state, "state");
        if (checked == lastPresentationState && framesPerSecond == lastPresentationFps) return;
        lastPresentationState = checked;
        lastPresentationFps = framesPerSecond;
        Component fps = framesPerSecond < 0
                ? FPS_NOT_AVAILABLE
                : framesPerSecond == 0
                ? FPS_MEASURING
                : Component.literal("RT FPS: " + framesPerSecond);
        current = new RtTakeoverHudSnapshot(
                Component.literal("RT: " + displayName(checked)), fps, color(checked)
        );
    }

    public static void deactivatePresentationOwner() {
        presentationOwnerActive = false;
        lastPresentationState = null;
        lastPresentationFps = Integer.MIN_VALUE;
    }

    public static void deactivateFrameOwner() {
        if (presentationOwnerActive) {
            throw new IllegalStateException("presentation HUD owner must stop before frame owner");
        }
        frameOwnerActive = false;
    }

    private static void publishOwned(RtSceneTakeoverState state) {
        // The active owner publishes on every client tick/frame. Reuse the immutable enum-indexed snapshot so HUD
        // observation remains a single volatile store instead of allocating text and records on
        // an otherwise unchanged hot path.
        RtTakeoverHudSnapshot target = SNAPSHOTS[
                Objects.requireNonNull(state, "state").ordinal()
        ];
        // Most converged ticks retain one state. Avoid a redundant volatile write and its
        // cross-core cache invalidation while preserving immediate publication on transitions.
        if (current != target) current = target;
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
