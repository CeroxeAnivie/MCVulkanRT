package top.ceroxe.mcvulkanrt.minecraft.terrain.compile;

/** Fixed-memory and per-cycle work budgets for one Minecraft world generation. */
public record McTerrainPipelineLimits(
        int compileParallelism,
        int sourceBacklogCapacity,
        int maxInteractiveBurst,
        int completionMailboxCapacity,
        int admittedCompletionCapacity,
        int failureMailboxCapacity,
        int exactResyncCapacity,
        int completionDrainBudget,
        int failureDrainBudget,
        int dispatchBudget
) {
    public McTerrainPipelineLimits {
        if (compileParallelism <= 0
                || sourceBacklogCapacity <= 0
                || maxInteractiveBurst <= 0
                || completionMailboxCapacity <= 0
                || admittedCompletionCapacity <= 0
                || failureMailboxCapacity <= 0
                || exactResyncCapacity <= 0
                || completionDrainBudget <= 0
                || failureDrainBudget <= 0
                || dispatchBudget <= 0) {
            throw new IllegalArgumentException("terrain pipeline limits must be positive");
        }
        if (dispatchBudget < compileParallelism) {
            throw new IllegalArgumentException(
                    "dispatch budget must cover one full compile worker generation"
            );
        }
    }

    /** Conservative defaults bound retained CFR regions while keeping all workers fed. */
    public static McTerrainPipelineLimits productionDefaults() {
        int processors = Runtime.getRuntime().availableProcessors();
        int parallelism = Math.max(1, Math.min(4, processors - 1));
        return new McTerrainPipelineLimits(
                parallelism,
                128,
                8,
                64,
                64,
                64,
                512,
                64,
                64,
                parallelism
        );
    }
}
