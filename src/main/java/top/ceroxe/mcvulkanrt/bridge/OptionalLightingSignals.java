package top.ceroxe.mcvulkanrt.bridge;

import top.ceroxe.rt.renderer.api.NativeLightingPlan.Signal;

/** API 8 signal toggles; each signal is part of the compile-time contract. */
public final class OptionalLightingSignals {
    public static final Signal DIRECTIONAL_SPECULAR = enabled(Signal.DIRECTIONAL_SPECULAR, "mcvulkanrt.disableDirectionalSpecular");
    public static final Signal SUN_SHADOW_PENUMBRA = enabled(Signal.SUN_SHADOW_PENUMBRA, "mcvulkanrt.disableSunPenumbra");
    public static final Signal DIELECTRIC_RADIANCE = enabled(Signal.DIELECTRIC_RADIANCE, "mcvulkanrt.disableDielectricRadiance");
    public static final Signal DIELECTRIC_REFINEMENT = enabled(Signal.DIELECTRIC_REFINEMENT, "mcvulkanrt.disableDielectricRefinement");

    private OptionalLightingSignals() {}

    private static Signal enabled(Signal signal, String disableProperty) {
        return Boolean.getBoolean(disableProperty) ? null : signal;
    }
}
