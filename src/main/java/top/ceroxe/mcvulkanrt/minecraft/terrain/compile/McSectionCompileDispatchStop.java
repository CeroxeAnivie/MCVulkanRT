package top.ceroxe.mcvulkanrt.minecraft.terrain.compile;

/** Why one bounded owner-thread dispatch pass stopped. */
public enum McSectionCompileDispatchStop {
    BACKLOG_DRAINED,
    BUDGET_EXHAUSTED,
    EXECUTOR_SATURATED,
    EXECUTOR_SHUTDOWN
}
