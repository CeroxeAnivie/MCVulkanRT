#version 330
in vec3 Position;
in vec4 Optics;
layout(std140) uniform LiquidFrame {
    mat4 WorldFromClip; mat4 ClipFromWorld; vec4 EyeOffset; vec4 Interior; vec4 SourceColor;
    vec4 Control; vec4 SkyColor; vec4 SunDirection; vec4 SunColor; vec4 WorldOrigin; vec4 BedOrigin;
};
layout(std140) uniform LiquidSection {mat4 ClipFromSection; vec4 SectionOrigin;};
out float height;
flat out float emissive;
void main(){
    vec3 p=Position+SectionOrigin.xyz-BedOrigin.xyz;
    height=p.y+32.0;
    emissive=Optics.y;
    gl_Position=vec4(p.xz/24.0,height/48.0,1.0);
}
