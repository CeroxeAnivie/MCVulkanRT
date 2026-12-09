#version 330
#moj_import <mcvulkanrt:weather_field.glsl>
#moj_import <mcvulkanrt:print_response.glsl>
uniform sampler2D InSampler;
uniform sampler2D SceneSampler;
in vec2 texCoord;
out vec4 fragColor;
void main() {
    vec4 scene = texelFetch(SceneSampler, ivec2(gl_FragCoord.xy), 0);
    vec4 lens=texture(InSampler,texCoord);
    fragColor = vec4(printResponse(scene.rgb,lens.rgb,1.+3.*lens.a,Finish.y), scene.a);
}
