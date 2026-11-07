package top.ceroxe.mcvulkanrt.bridge;

import net.minecraft.client.renderer.state.LightmapRenderState;
import top.ceroxe.rt.renderer.api.EnvironmentState;
import top.ceroxe.rt.renderer.api.NativeLightingHostResponse;
import top.ceroxe.mcvulkanrt.lighting.NativeLightmapResponse;

/** Copy MC's resolved lighting facts, independently of its visible sky color. */
public final class MinecraftLighting {
    private static float skyR = 1, skyG = 1, skyB = 1, factor = 1, ambientR, ambientG, ambientB;
    private static NativeLightmapResponse.Parameters responseParameters;
    private static float[] responseValues;
    private static volatile NativeLightingHostResponse hostResponse;
    private MinecraftLighting() {}
    public static void capture(LightmapRenderState state) {
        if (!state.needsUpdate) return;
        skyR = linear(state.skyLightColor.x()); skyG = linear(state.skyLightColor.y()); skyB = linear(state.skyLightColor.z());
        factor = Math.max(0, state.skyFactor);
        ambientR = linear(state.ambientColor.x()); ambientG = linear(state.ambientColor.y()); ambientB = linear(state.ambientColor.z());
        var parameters=new NativeLightmapResponse.Parameters(state.blockFactor,
                state.blockLightTint.x(),state.blockLightTint.y(),state.blockLightTint.z(),
                state.skyFactor,state.skyLightColor.x(),state.skyLightColor.y(),state.skyLightColor.z(),
                state.ambientColor.x(),state.ambientColor.y(),state.ambientColor.z(),
                state.brightness,state.darknessEffectScale,state.nightVisionEffectIntensity,
                state.nightVisionColor.x(),state.nightVisionColor.y(),state.nightVisionColor.z(),
                state.bossOverlayWorldDarkening);
        if(!parameters.equals(responseParameters)) {
            float[] values=NativeLightmapResponse.table(parameters);
            // A sub-byte change in flicker/gamma must not upload an identical native response.
            if(!java.util.Arrays.equals(values,responseValues)) {
                responseValues=values;hostResponse=new NativeLightingHostResponse(values);
            }
            responseParameters=parameters;
        }
    }
    /** Immutable response captured before level rendering, not a GPU readback. */
    public static NativeLightingHostResponse hostResponse() {return hostResponse;}
    public static EnvironmentState environment(float angle, float daylight) {
        return environment(skyR, skyG, skyB, factor, ambientR, ambientG, ambientB, angle, daylight);
    }
    static EnvironmentState environment(float r, float g, float b, float skyFactor,
            float ar, float ag, float ab, float angle, float daylight) {
        // Diffuse sky is a separate contribution; display gamma and the blue sky disc are not illumination.
        return EnvironmentState.builder().skyRadiance(r * skyFactor * .25f + ar,
                        g * skyFactor * .25f + ag, b * skyFactor * .25f + ab).ambientIntensity(1)
                .sunDirection(daylight > 0 ? TerrainBridge.sunDirectionX(angle) : 0,
                        daylight > 0 ? TerrainBridge.sunDirectionY(angle) : -1, 0)
                .sunRadiance(r, g, b).sunIntensity(daylight).build();
    }
    private static float linear(float s) {
        s = Math.max(0, s);
        return s <= .04045f ? s / 12.92f : (float)Math.pow((s + .055f) / 1.055f, 2.4);
    }
}
