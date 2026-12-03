// Appended to Minecraft's fog include at build time. Sky passes supply FogSkyEnd for both edge limits.
#define FogAirExtinction FogAirMedium.w
bool air_world_fog(float edgeStart, float edgeEnd) {
    return FogAirExtinction > 0.0 && edgeStart < edgeEnd;
}

float air_transmission(float distance) {
    return exp(-FogAirExtinction * max(0.0, distance));
}

float total_fog_value(float sphere, float cylinder, float start, float end, float edgeStart, float edgeEnd) {
    if (!air_world_fog(edgeStart, edgeEnd)) return vanilla_total_fog_value(sphere, cylinder, start, end, edgeStart, edgeEnd);
    // Glint and lightning only need visibility, including the separate render-distance fade.
    return 1.0 - air_transmission(sphere) * (1.0 - linear_fog_value(cylinder, edgeStart, edgeEnd));
}

vec4 apply_fog(vec4 color, float sphere, float cylinder, float start, float end, float edgeStart, float edgeEnd, vec4 fogColor) {
    if (!air_world_fog(edgeStart, edgeEnd)) return vanilla_apply_fog(color, sphere, cylinder, start, end, edgeStart, edgeEnd, fogColor);
    vec3 air = mix(FogAirMedium.rgb, srgb_to_linear(color.rgb), air_transmission(sphere));
    float edge = linear_fog_value(cylinder, edgeStart, edgeEnd) * fogColor.a;
    return vec4(mix(linear_to_srgb(air), fogColor.rgb, edge), color.a);
}
