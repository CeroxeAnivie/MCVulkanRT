package top.ceroxe.mcvulkanrt.medium;

/** Retained V8 shader settings, never submitted to RTXPT 7.0. */
public record LegacyOpticalBudget(int maxInterfaceEvents, int scatteringSteps, float maximumDistance, int opticalSamples) {
    public LegacyOpticalBudget {
        if (maxInterfaceEvents < 1 || maxInterfaceEvents > 64 || scatteringSteps < 1 || scatteringSteps > 64
                || !Float.isFinite(maximumDistance) || maximumDistance <= 0 || opticalSamples < 1 || opticalSamples > 8)
            throw new IllegalArgumentException("Invalid legacy optical budget");
    }
    public static LegacyOpticalBudget balanced() { return new LegacyOpticalBudget(16, 8, 128, 1); }
    public LegacyOpticalBudget withMaxInterfaceEvents(int v) { return new LegacyOpticalBudget(v, scatteringSteps, maximumDistance, opticalSamples); }
    public LegacyOpticalBudget withScatteringSteps(int v) { return new LegacyOpticalBudget(maxInterfaceEvents, v, maximumDistance, opticalSamples); }
    public LegacyOpticalBudget withMaximumDistance(float v) { return new LegacyOpticalBudget(maxInterfaceEvents, scatteringSteps, v, opticalSamples); }
    public LegacyOpticalBudget withOpticalSamples(int v) { return new LegacyOpticalBudget(maxInterfaceEvents, scatteringSteps, maximumDistance, v); }
}
