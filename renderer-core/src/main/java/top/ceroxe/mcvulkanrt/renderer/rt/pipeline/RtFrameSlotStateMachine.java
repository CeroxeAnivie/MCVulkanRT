package top.ceroxe.mcvulkanrt.renderer.rt.pipeline;

import java.util.Objects;

/** Pure frame-slot lifecycle policy with no Vulkan resource ownership. */
final class RtFrameSlotStateMachine {
    private RtFrameSlotStateMachine() {
    }

    static RtRayTracingPipeline.FrameSlotState transition(
            RtRayTracingPipeline.FrameSlotState state,
            RtRayTracingPipeline.FrameSlotEvent event
    ) {
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(event, "event");
        return switch (event) {
            case BEGIN_WRITE -> require(state, RtRayTracingPipeline.FrameSlotState.WRITABLE,
                    RtRayTracingPipeline.FrameSlotState.WRITING, event);
            case ABORT_WRITE -> require(state, RtRayTracingPipeline.FrameSlotState.WRITING,
                    RtRayTracingPipeline.FrameSlotState.WRITABLE, event);
            case COMPLETE_WRITE -> require(state, RtRayTracingPipeline.FrameSlotState.WRITING,
                    RtRayTracingPipeline.FrameSlotState.COMPLETED, event);
            case PRESENT -> {
                if (state != RtRayTracingPipeline.FrameSlotState.COMPLETED
                        && state != RtRayTracingPipeline.FrameSlotState.PRESENTED) {
                    throw new IllegalStateException("cannot apply " + event + " to frame slot in " + state);
                }
                yield RtRayTracingPipeline.FrameSlotState.PRESENTED;
            }
            case SUPERSEDE_COMPLETED -> require(state, RtRayTracingPipeline.FrameSlotState.COMPLETED,
                    RtRayTracingPipeline.FrameSlotState.WRITABLE, event);
            case RELEASE_PRESENTED_TO_COMPLETED -> require(state, RtRayTracingPipeline.FrameSlotState.PRESENTED,
                    RtRayTracingPipeline.FrameSlotState.COMPLETED, event);
            case RELEASE_PRESENTED_TO_WRITABLE -> require(state, RtRayTracingPipeline.FrameSlotState.PRESENTED,
                    RtRayTracingPipeline.FrameSlotState.WRITABLE, event);
        };
    }

    private static RtRayTracingPipeline.FrameSlotState require(
            RtRayTracingPipeline.FrameSlotState actual,
            RtRayTracingPipeline.FrameSlotState required,
            RtRayTracingPipeline.FrameSlotState next,
            RtRayTracingPipeline.FrameSlotEvent event
    ) {
        if (actual != required) {
            throw new IllegalStateException("cannot apply " + event + " to frame slot in " + actual);
        }
        return next;
    }
}
