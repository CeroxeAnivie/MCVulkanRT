// The world target already contains display-encoded RGB. Shape the luminance, then
// scale the chroma as a unit so saturated lamps do not change hue at the gamut edge.
vec3 printResponse(vec3 scene, vec3 bloom) {
    vec3 c = scene + bloom * (1.0 - min(scene, vec3(1.0)));
    const vec3 weights = vec3(.2126, .7152, .0722);
    float y = dot(c, weights);
    float curve = y + y * (1.0 - y) * (y - .44) * 1.38;
    // Keep a little headroom in cloud highlights without turning lamps or snow grey.
    curve -= .024 * smoothstep(.75, 1.0, y);
    vec3 chroma = (c - y) * mix(1.06, .98, smoothstep(.55, .95, y));
    float tint = y * (1.0 - y) * (1.0 - smoothstep(.12, .50, max(c.r,max(c.g,c.b))-min(c.r,min(c.g,c.b))));
    vec3 balance = mix(vec3(-.073,.010,.088), vec3(.090,.008,-.094), smoothstep(.18,.67,y));
    chroma += tint * (balance - dot(balance,weights));
    float high = max(chroma.r,max(chroma.g,chroma.b));
    float low = min(chroma.r,min(chroma.g,chroma.b));
    float scale = min(1.0,min((1.0-curve)/max(high,.0001),curve/max(-low,.0001)));
    return vec3(curve) + scale * chroma;
}
