#version 330
in float height;
flat in float emissive;
out vec4 fragColor;
void main(){
    if(emissive>.5)discard;
    fragColor=vec4(height,0.0,0.0,1.0);
}
