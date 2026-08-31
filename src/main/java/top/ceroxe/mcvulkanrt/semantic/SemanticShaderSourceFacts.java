package top.ceroxe.mcvulkanrt.semantic;

/**
 * Immutable source-level shader facts captured at the compilation boundary.
 * The source is retained as a bounded, platform-neutral witness; no shader
 * intent or Minecraft material category is inferred from it.
 */
public record SemanticShaderSourceFacts(String shaderId, String stage, String defines,
        String entryPoint, String source) {
    /** Prevent an accidental unbounded source cache from becoming a frame payload. */
    public static final int MAX_SOURCE_CHARS = 4 * 1024 * 1024;

    public boolean complete() {
        return shaderId != null && !shaderId.isBlank()
                && stage != null && !stage.isBlank()
                && defines != null
                && entryPoint != null && !entryPoint.isBlank()
                && source != null && !source.isBlank()
                && source.length() <= MAX_SOURCE_CHARS;
    }

    public long stableHash() {
        long value = shaderId == null ? 0L : shaderId.hashCode();
        value = mix(value, stage == null ? 0L : stage.hashCode());
        value = mix(value, defines == null ? 0L : defines.hashCode());
        value = mix(value, entryPoint == null ? 0L : entryPoint.hashCode());
        value = mix(value, source == null ? 0L : source.hashCode());
        return value == 0L ? 1L : value;
    }

    private static long mix(long value, long component) {
        return (value ^ component) * 0x100000001b3L;
    }
}
