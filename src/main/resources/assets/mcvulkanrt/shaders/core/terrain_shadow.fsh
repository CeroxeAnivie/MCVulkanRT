#version 330
uniform sampler2D InSampler;
uniform sampler2D DepthSampler;
in vec2 texCoord;
out vec4 fragColor;
void main() {
    // Minecraft uses reverse depth: untouched sky has zero depth.
    if (texture(DepthSampler, texCoord).r <= 0.0) discard;
    // API readback starts at the top left; flip only the mask, keeping native depth coordinates.
    fragColor = texture(InSampler, vec2(texCoord.x, 1.0 - texCoord.y));
}
