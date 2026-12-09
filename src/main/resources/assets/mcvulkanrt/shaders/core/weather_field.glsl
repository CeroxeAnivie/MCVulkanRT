// Camera-relative world space. Eye.xy includes wind and is reduced to a full atlas period on the CPU.
layout(std140) uniform AtmosphereFrame {
    mat4 WorldFromClip;
    vec4 Eye;       // horizontal origin, camera height relative to cloud base, cloud opacity
    vec4 Sun;       // unit direction toward sun, clear-weather fraction
    vec4 SunScreen; // sun uv, in front, sky light at eye
    vec4 CloudTint; // host cloud color and twilight weight
    vec4 SkyTint;   // zenith color, retaining biome and weather palette
    vec4 HandLight; // camera-relative position, power
    vec4 HandColor; // light color, eye height above mean terrain water level
    vec4 Finish;    // detail mode, daylight, gameplay print gain
};
const float tile = 2048.0;
const float thickness = 44.0;
vec3 worldRelative(vec2 uv, float depth) {
    vec4 h = WorldFromClip * vec4(uv * 2.0 - 1.0, depth, 1.0);
    return h.xyz / h.w;
}
vec3 viewDir(vec2 uv) { return normalize(worldRelative(uv, .05) - worldRelative(uv, 1.0)); }
float diffuseGuide(float distanceToEye) { return 1. - log2(1. + min(distanceToEye, 95.)) / 8.; }
float baseDensity(vec3 bands) {
    return smoothstep(.41 - .14 * (1.0 - Sun.w), .65, dot(bands, vec3(.69,.24,.07)));
}
// Keep the midday source close to neutral; only low sun gains an amber tint.
vec3 sunlight() { return mix(vec3(1.,.982,.948), vec3(1.,.72,.48), CloudTint.w); }
// Clear daylight has a deeper antisolar side. Share the angular response between the
// sky and its cloud layer, so a pale cloud cannot flatten the entire background again.
vec3 daylightSkyResponse(vec3 ray){
    float back=1.-smoothstep(-.10,.78,dot(ray,Sun.xyz));
    float clear=Sun.w*smoothstep(.09,.38,Sun.y);
    float elevation=smoothstep(.025,.42,ray.y);
    return mix(vec3(1.),mix(vec3(.76,.81,.86),vec3(.46,.60,.76),elevation),clear*back);
}
