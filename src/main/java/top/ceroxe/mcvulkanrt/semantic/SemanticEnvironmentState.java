package top.ceroxe.mcvulkanrt.semantic;

import java.util.Objects;

/**
 * Immutable environment facts produced by the source renderer for one world interval.
 *
 * <p>The semantic layer keeps the source fog type as a stable name rather than importing the
 * Minecraft enum.  This preserves the platform-neutral boundary while still making an unknown
 * or newly introduced source type explicit in the frame contract.</p>
 */
public record SemanticEnvironmentState(String fogType, float fogRed, float fogGreen, float fogBlue,
        float fogAlpha, float environmentalStart, float environmentalEnd, float renderDistanceStart,
        float renderDistanceEnd, float skyEnd, float cloudEnd) {
    public SemanticEnvironmentState {
        fogType = Objects.requireNonNull(fogType, "fogType");
        if (fogType.isBlank()) throw new IllegalArgumentException("fogType must not be blank");
        requireFinite(fogRed, "fogRed");
        requireFinite(fogGreen, "fogGreen");
        requireFinite(fogBlue, "fogBlue");
        requireFinite(fogAlpha, "fogAlpha");
        requireFinite(environmentalStart, "environmentalStart");
        requireFinite(environmentalEnd, "environmentalEnd");
        requireFinite(renderDistanceStart, "renderDistanceStart");
        requireFinite(renderDistanceEnd, "renderDistanceEnd");
        requireFinite(skyEnd, "skyEnd");
        requireFinite(cloudEnd, "cloudEnd");
    }

    /** Explicit provisional value used before the source renderer has completed fog setup. */
    public static SemanticEnvironmentState unavailable() {
        return new SemanticEnvironmentState("UNAVAILABLE", 0f, 0f, 0f, 0f,
                0f, 0f, 0f, 0f, 0f, 0f);
    }

    /** Whether the source renderer supplied the complete fog/environment record. */
    public boolean available() {
        return !"UNAVAILABLE".equals(fogType);
    }

    private static void requireFinite(float value, String name) {
        if (!Float.isFinite(value)) throw new IllegalArgumentException(name + " must be finite");
    }
}
