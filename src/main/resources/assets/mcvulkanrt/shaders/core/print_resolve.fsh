#version 330
#moj_import <mcvulkanrt:print_response.glsl>
uniform sampler2D InSampler;
uniform sampler2D SceneSampler;
in vec2 texCoord;
out vec4 fragColor;
void main() {
    vec4 scene = texelFetch(SceneSampler, ivec2(gl_FragCoord.xy), 0);
    fragColor = vec4(printResponse(scene.rgb, texture(InSampler, texCoord).rgb), scene.a);
}
