package top.ceroxe.mcvulkanrt.integration.scene;

/** Truthful takeover stages; G8 can reach only HOST_ONLY, SCENE_ACCEPTED, BLOCKED or FAILED. */
public enum RtSceneTakeoverState {
    HOST_ONLY,
    SCENE_ACCEPTED,
    FRAME_SCHEDULED,
    RT_PRESENTING,
    BLOCKED,
    FAILED
}
