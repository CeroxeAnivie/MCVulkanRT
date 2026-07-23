package top.ceroxe.mcvulkanrt.minecraft.terrain.compile;

/** Owner-side attempt to transfer one backlog request into fixed worker ownership. */
public enum McSectionCompileSubmission {
    ACCEPTED,
    SATURATED,
    SHUTDOWN
}
