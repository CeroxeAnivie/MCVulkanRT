package top.ceroxe.mcvulkanrt.minecraft.world;

import java.util.Map;
import java.util.Objects;

/** One bounded owner-thread drain result, including typed rejection and overflow evidence. */
public record McCompletionDrainReport(
        int drainedCompletions,
        Map<McCompileAcceptance, Integer> outcomeCounts,
        McMailboxOverflow overflow,
        int queuedCompletions,
        int admittedCompletions
) {
    public McCompletionDrainReport {
        if (drainedCompletions < 0 || queuedCompletions < 0 || admittedCompletions < 0) {
            throw new IllegalArgumentException("completion counts must not be negative");
        }
        outcomeCounts = Map.copyOf(Objects.requireNonNull(outcomeCounts, "outcomeCounts"));
        int counted = 0;
        for (Map.Entry<McCompileAcceptance, Integer> entry : outcomeCounts.entrySet()) {
            Objects.requireNonNull(entry.getKey(), "completion outcome");
            int count = Objects.requireNonNull(entry.getValue(), "completion outcome count");
            if (count <= 0) {
                throw new IllegalArgumentException("completion outcome count must be positive");
            }
            counted = Math.addExact(counted, count);
        }
        if (counted != drainedCompletions) {
            throw new IllegalArgumentException("outcome counts do not match drained completions");
        }
    }

    public int acceptedCompletions() {
        return outcomeCounts.getOrDefault(McCompileAcceptance.ACCEPTED, 0);
    }

    public boolean resyncRequired() {
        return overflow != null;
    }
}
