package top.ceroxe.mcvulkanrt.lighting;

/** A finite source-space transition. No image history, stale positions or frame-rate-dependent alpha. */
public record LightTransition(Sample from, Sample to, long started) {
    public static final long DURATION_NS = 100_000_000L;
    public record Sample(float level, float red, float green, float blue) {
        public static Sample of(int level, int rgb) {
            return new Sample(level, ((rgb >>> 16) & 255) / 255f, ((rgb >>> 8) & 255) / 255f, (rgb & 255) / 255f);
        }
    }
    public Sample sample(long now) {
        float t = Math.clamp((now - started) / (float)DURATION_NS, 0f, 1f);
        t = t * t * (3f - 2f * t);
        // Keep the chromaticity of a source being switched off/on. Black is zero energy,
        // not an instruction to turn a fading colored source white.
        Sample a = from.level == 0 ? new Sample(0, to.red, to.green, to.blue) : from;
        Sample b = to.level == 0 ? new Sample(0, from.red, from.green, from.blue) : to;
        return new Sample(mix(a.level, b.level, t), mix(a.red, b.red, t), mix(a.green, b.green, t), mix(a.blue, b.blue, t));
    }
    public boolean finished(long now) { return now - started >= DURATION_NS; }
    private static float mix(float a, float b, float t) { return a + (b - a) * t; }
}
