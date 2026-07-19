package top.ceroxe.mcvulkanrt.renderer.rt.acceleration;

/** Public budget policy adapter independent from section BLAS ownership. */
public class RtAdaptiveBuildBudget {
    private final RtBlasBuildBudgetController controller;

    public RtAdaptiveBuildBudget(
            int maxBuilds,
            long maxTriangles,
            int minBuilds,
            long minTriangles,
            long targetNanos,
            long highNanos
    ) {
        controller = new RtBlasBuildBudgetController(
                maxBuilds, maxTriangles, minBuilds, minTriangles, targetNanos, highNanos
        );
    }

    public Limits currentLimits() {
        RtBlasBuildBudgetController.Limits limits = controller.currentLimits();
        return new Limits(limits.maxBuilds(), limits.maxTriangles());
    }

    public void recordBuild(long elapsedNanos, boolean hasBacklog) {
        controller.recordBuild(elapsedNanos, hasBacklog);
    }

    public void recordIdle(boolean hasBacklog) {
        controller.recordIdle(hasBacklog);
    }

    public record Limits(int maxBuilds, long maxTriangles) {
        public Limits {
            if (maxBuilds <= 0) {
                throw new IllegalArgumentException("maxBuilds must be positive");
            }
            if (maxTriangles <= 0L) {
                throw new IllegalArgumentException("maxTriangles must be positive");
            }
        }
    }
}
