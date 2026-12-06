vec3 sampleColorLut(sampler2D strip, vec3 srgb) {
    vec2 size = vec2(textureSize(strip, 0));
    float edge = size.y;
    vec3 p = clamp(srgb, 0.0, 1.0) * (edge - 1.0);
    float blue = floor(p.b);
    // Each coordinate is inset by half a texel so bilinear filtering stays inside one slice.
    vec2 first = (p.rg + vec2(blue * edge + 0.5, 0.5)) / size;
    vec2 next = first + vec2(blue < edge - 1.0 ? edge / size.x : 0.0, 0.0);
    return mix(textureLod(strip, first, 0.0).rgb, textureLod(strip, next, 0.0).rgb, fract(p.b));
}
