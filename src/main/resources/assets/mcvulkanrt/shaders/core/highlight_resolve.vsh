#version 330
#moj_import <mcvulkanrt:weather_field.glsl>
uniform sampler2D NativeSampler;
uniform sampler2D DepthSampler;
out vec2 texCoord;
flat out vec2 lensKey;
void main(){
    vec2 uv=vec2((gl_VertexID<<1)&2,gl_VertexID&2);
    gl_Position=vec4(uv*2.-1.,0.,1.);texCoord=uv;
    float visibility=0.;
    if(SunScreen.z>0. && Sun.y>-.04 && all(greaterThan(SunScreen.xy,vec2(.002))) && all(lessThan(SunScreen.xy,vec2(.998)))){
        vec2 px=5./vec2(textureSize(DepthSampler,0));
        for(int i=0;i<4;i++){
            vec2 at=SunScreen.xy+(vec2(i%2,i/2)-.5)*px;
            visibility+=float(textureLod(DepthSampler,at,0.).r<=0.)*(1.-textureLod(NativeSampler,at,0.).a);
        }
    }
    // Gameplay exposure belongs to the observer, not the proportion of sky
    // in the viewport. Only the optional photographic sensor meters the image.
    float gain=Finish.z;
    lensKey=vec2(visibility*.25*Sun.w*smoothstep(-.04,.05,Sun.y),(gain-1.)/3.);
}
