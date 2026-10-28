package top.ceroxe.mcvulkanrt.renderer;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.UnaryOperator;
import top.ceroxe.rt.renderer.api.MediumTransportOptions;

/** Validated runtime controls. UI threads publish immutable values; a render frame takes one snapshot. */
public final class LightingQuality {
    public static final int MIN_SHADOW_SCALE = 1;
    public static final int MAX_SHADOW_SCALE = 4;
    public static final int MIN_INDIRECT_SAMPLES = 0;
    public static final int MAX_INDIRECT_SAMPLES = 8;

    public enum Preset { BALANCED, HIGH_DETAIL }

    public record Settings(int shadowScale, int indirectSamples, float indirectDistance, float indirectStrength,
            float shadowEntityDistance,MediumTransportOptions mediumTransport) {
        public Settings(int shadowScale,int indirectSamples,float indirectDistance,float indirectStrength) {
            this(shadowScale,indirectSamples,indirectDistance,indirectStrength,32,MediumTransportOptions.balanced());
        }
        public Settings(int shadowScale,int indirectSamples,float indirectDistance,float indirectStrength,float shadowEntityDistance) {
            this(shadowScale,indirectSamples,indirectDistance,indirectStrength,shadowEntityDistance,MediumTransportOptions.balanced());
        }
        public Settings {
            Objects.requireNonNull(mediumTransport);
            if (shadowScale < MIN_SHADOW_SCALE || shadowScale > MAX_SHADOW_SCALE
                    || indirectSamples < MIN_INDIRECT_SAMPLES || indirectSamples > MAX_INDIRECT_SAMPLES
                    || !Float.isFinite(indirectDistance) || indirectDistance <= 0 || indirectDistance > 32
                    || !Float.isFinite(indirectStrength) || indirectStrength < 0 || indirectStrength > 4
                    || !Float.isFinite(shadowEntityDistance) || shadowEntityDistance<1 || shadowEntityDistance>256)
                throw new IllegalArgumentException("Invalid lighting quality");
        }
        public Settings withShadowScale(int value) { return new Settings(value, indirectSamples, indirectDistance, indirectStrength,shadowEntityDistance,mediumTransport); }
        public Settings withIndirectSamples(int value) { return new Settings(shadowScale, value, indirectDistance, indirectStrength,shadowEntityDistance,mediumTransport); }
        public Settings withIndirectDistance(float value) { return new Settings(shadowScale, indirectSamples, value, indirectStrength,shadowEntityDistance,mediumTransport); }
        public Settings withIndirectStrength(float value) { return new Settings(shadowScale, indirectSamples, indirectDistance, value,shadowEntityDistance,mediumTransport); }
        public Settings withShadowEntityDistance(float value) { return new Settings(shadowScale,indirectSamples,indirectDistance,indirectStrength,value,mediumTransport); }
        public Settings withMediumTransport(MediumTransportOptions value) { return new Settings(shadowScale,indirectSamples,indirectDistance,indirectStrength,shadowEntityDistance,value); }
    }
    public static final Settings BALANCED = new Settings(2, 2, 6, .35f);
    public static final Settings HIGH_DETAIL = new Settings(1, 4, 8, .35f);
    private static final AtomicReference<Settings> CURRENT = new AtomicReference<>(initial());
    private LightingQuality() {}
    public static Settings current() { return CURRENT.get(); }
    public static void set(Settings settings) { CURRENT.set(Objects.requireNonNull(settings)); }
    public static Settings forPreset(Preset preset) {
        return switch (Objects.requireNonNull(preset)) {
            case BALANCED -> BALANCED;
            case HIGH_DETAIL -> HIGH_DETAIL;
        };
    }
    public static void setPreset(Preset preset) { set(forPreset(preset)); }
    /** The updater may be retried concurrently and must have no side effects. */
    public static Settings update(UnaryOperator<Settings> change) {
        Objects.requireNonNull(change);
        return CURRENT.updateAndGet(previous -> Objects.requireNonNull(change.apply(previous), "change result"));
    }
    public static void reset() { set(BALANCED); }
    private static Settings initial() {
        return new Settings(Math.clamp(Integer.getInteger("mcvulkanrt.shadowScale", BALANCED.shadowScale()), MIN_SHADOW_SCALE, MAX_SHADOW_SCALE),
                Math.clamp(Integer.getInteger("mcvulkanrt.indirectSamples", BALANCED.indirectSamples()), MIN_INDIRECT_SAMPLES, MAX_INDIRECT_SAMPLES),
                number("mcvulkanrt.indirectDistance", 6), number("mcvulkanrt.indirectStrength", .35f));
    }
    private static float number(String name, float fallback) {
        try { return Float.parseFloat(System.getProperty(name, Float.toString(fallback))); }
        catch (NumberFormatException invalid) { throw new IllegalArgumentException("Invalid " + name, invalid); }
    }
}
