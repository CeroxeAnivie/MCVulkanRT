package top.ceroxe.mcvulkanrt.bridge;

import top.ceroxe.rt.renderer.api.NativeLightingPlan.Signal;

/** Optional planes. Older renderer distributions advertise neither, and keep direct gain only. */
public final class OptionalLightingSignals {
    public static final Signal DIRECTIONAL_SPECULAR = find("DIRECTIONAL_SPECULAR", "mcvulkanrt.disableDirectionalSpecular");
    public static final Signal SUN_SHADOW_PENUMBRA = find("SUN_SHADOW_PENUMBRA", "mcvulkanrt.disableSunPenumbra");

    private OptionalLightingSignals() {}

    private static Signal find(String name, String disableProperty) {
        if (Boolean.getBoolean(disableProperty)) return null;
        for (Signal signal : Signal.values()) {
            if (signal.name().equals(name)) return signal;
        }
        return null;
    }
}
