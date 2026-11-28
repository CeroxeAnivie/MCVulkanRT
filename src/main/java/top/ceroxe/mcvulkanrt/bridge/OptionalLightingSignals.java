package top.ceroxe.mcvulkanrt.bridge;

import top.ceroxe.rt.renderer.api.NativeLightingPlan.Signal;

/** Optional planes resolved against the renderer distribution on the runtime classpath. */
public final class OptionalLightingSignals {
    public static final Signal DIRECTIONAL_SPECULAR = find("DIRECTIONAL_SPECULAR", "mcvulkanrt.disableDirectionalSpecular");
    public static final Signal SUN_SHADOW_PENUMBRA = find("SUN_SHADOW_PENUMBRA", "mcvulkanrt.disableSunPenumbra");
    public static final Signal DIELECTRIC_RADIANCE = find("DIELECTRIC_RADIANCE", "mcvulkanrt.disableDielectricRadiance");

    private OptionalLightingSignals() {}

    private static Signal find(String name, String disableProperty) {
        if (Boolean.getBoolean(disableProperty)) return null;
        for (Signal signal : Signal.values()) {
            if (signal.name().equals(name)) return signal;
        }
        return null;
    }
}
