vec3 srgb_to_linear(vec3 c) {
    return mix(c / 12.92, pow(max((c + .055) / 1.055, vec3(0)), vec3(2.4)), greaterThan(c, vec3(.04045)));
}

vec3 linear_to_srgb(vec3 c) {
    return mix(12.92 * c, 1.055 * pow(max(c, vec3(0)), vec3(1.0 / 2.4)) - .055, greaterThan(c, vec3(.0031308)));
}
