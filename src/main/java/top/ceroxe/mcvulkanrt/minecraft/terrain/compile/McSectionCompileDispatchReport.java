package top.ceroxe.mcvulkanrt.minecraft.terrain.compile;

import java.util.Objects;

/** Observable result of one bounded transfer from owner backlog to worker ownership. */
public record McSectionCompileDispatchReport(
        int submitted,
        int remainingBacklog,
        McSectionCompileDispatchStop stop
) {
    public McSectionCompileDispatchReport {
        if (submitted < 0 || remainingBacklog < 0) {
            throw new IllegalArgumentException("dispatch counts must not be negative");
        }
        stop = Objects.requireNonNull(stop, "stop");
        if (stop == McSectionCompileDispatchStop.BACKLOG_DRAINED && remainingBacklog != 0) {
            throw new IllegalArgumentException("drained dispatch cannot retain backlog work");
        }
    }
}
