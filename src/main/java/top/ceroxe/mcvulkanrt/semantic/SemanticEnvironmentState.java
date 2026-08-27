package top.ceroxe.mcvulkanrt.semantic;

/** Immutable environment/fog facts captured from the active Minecraft frame. */
public record SemanticEnvironmentState(
        String fogType,
        float red,
        float green,
        float blue,
        float alpha,
        float environmentalStart,
        float environmentalEnd,
        float renderDistanceStart,
        float renderDistanceEnd,
        float skyEnd,
        float cloudEnd) {
    public SemanticEnvironmentState {
        if (fogType == null || fogType.isBlank()) throw new IllegalArgumentException("fogType is required");
    }

    public boolean complete() {
        return finite(red) && finite(green) && finite(blue) && finite(alpha)
                && finite(environmentalStart) && finite(environmentalEnd)
                && finite(renderDistanceStart) && finite(renderDistanceEnd)
                && finite(skyEnd) && finite(cloudEnd);
    }

    private static boolean finite(float value) {
        return Float.isFinite(value);
    }

    public long stableHash() {
        long value = fogType.hashCode();
        value = mix(value ^ Float.floatToRawIntBits(red));
        value = mix(value ^ Float.floatToRawIntBits(green));
        value = mix(value ^ Float.floatToRawIntBits(blue));
        value = mix(value ^ Float.floatToRawIntBits(alpha));
        value = mix(value ^ Float.floatToRawIntBits(environmentalStart));
        value = mix(value ^ Float.floatToRawIntBits(environmentalEnd));
        value = mix(value ^ Float.floatToRawIntBits(renderDistanceStart));
        value = mix(value ^ Float.floatToRawIntBits(renderDistanceEnd));
        value = mix(value ^ Float.floatToRawIntBits(skyEnd));
        return mix(value ^ Float.floatToRawIntBits(cloudEnd));
    }

    private static long mix(long value) {
        value ^= value >>> 30;
        value *= 0xBF58476D1CE4E5B9L;
        value ^= value >>> 27;
        return value ^ value >>> 31;
    }
}
