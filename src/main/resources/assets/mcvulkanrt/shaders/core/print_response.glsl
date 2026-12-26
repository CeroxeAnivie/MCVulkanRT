// The world target already contains display-encoded RGB. Shape the luminance, then
// scale the chroma as a unit so saturated lamps do not change hue at the gamut edge.
vec3 printResponse(vec3 scene, vec3 bloom, float gain, float daylight) {
    vec3 c = scene + bloom * (1.0 - min(scene, vec3(1.0)));
    // A common exposure and shoulder for all three channels holds the hue of
    // stained glass. The world buffer is display encoded, not scene-linear HDR.
    float peak=max(c.r,max(c.g,c.b));
    float density=smoothstep(.008,.145,peak);
    float exposure=mix(.79,gain,density);
    c *= exposure / (1. + (exposure-1.)*peak);
    const vec3 weights = vec3(.2126, .7152, .0722);
    float y = dot(c, weights);
    float curve = y + y * (1.0 - y) * (y - .38) * 1.14;
    // Keep a little headroom in cloud highlights without turning lamps or snow grey.
    curve -= .024 * smoothstep(.75, 1.0, y);
    vec3 chroma = (c - y) * mix(1.06, .98, smoothstep(.55, .95, y));
    float tint = y * (1.0 - y) * (1.0 - smoothstep(.12, .50, max(c.r,max(c.g,c.b))-min(c.r,min(c.g,c.b))));
    vec3 balance = mix(vec3(-.049,.019,.045), vec3(.070,.012,-.078), smoothstep(.19,.69,y));
    // Cool open daylight shadows, not illuminated stone, saturated plants or nocturnal black.
    balance+=daylight*(1.-smoothstep(.25,.62,y))*vec3(-.30,-.045,.39);
    chroma += tint * (balance - dot(balance,weights));
    float high = max(chroma.r,max(chroma.g,chroma.b));
    float low = min(chroma.r,min(chroma.g,chroma.b));
    // A hard gamut boundary pins the brightest channel to 1 across a whole
    // lamp footprint. Roll off chroma over the last half of the available
    // headroom instead. The slope is continuous at the knee and the peak
    // approaches 1 without flattening. Keep luminance and hue unchanged.
    float tail = max(0., 1. - .5 * (1. - curve) / max(high, .0001));
    float scale = min(1. - tail * tail, curve / max(-low, .0001));
    return vec3(curve) + scale * chroma;
}
