#version 330
#moj_import <mcvulkanrt:weather_field.glsl>
uniform sampler2D InSampler;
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
    // Meter a broad field, not the colour under the crosshair. Midtones are already
    // box-filtered and clipped in the preceding pass, so a small torch cannot set exposure.
    float gain=Finish.z;
    float night=SunScreen.w*(1.-smoothstep(-.15,.08,Sun.y));
    if(gain>1.1 || night>.001){
        float sum=0.;
        // Stagger adjacent rows to avoid locking the exposure grid to long straight
        // block edges. The pattern is fixed across frames, with no temporal jitter.
        const ivec2 grid=ivec2(16,12);
        for(int y=0;y<grid.y;y++)for(int x=0;x<grid.x;x++){
            vec2 center=vec2(x,y)+vec2((y&1)==0?.25:.75,.5);
            sum+=textureLod(InSampler,center/vec2(grid),0.).a;
        }
        float mean=sum/(4.*float(grid.x*grid.y));
        gain=mix(gain,3.4,night*(1.-smoothstep(.065,.148,mean)));
        // The eye can be under a roof while looking straight at a well-lit room.
        // Limit the shelter compensation by the metered scene, not the eye voxel alone.
        gain=mix(gain,min(gain,1.16),smoothstep(.055,.18,mean));
    }
    lensKey=vec2(visibility*.25*Sun.w*smoothstep(-.04,.05,Sun.y),(gain-1.)/3.);
}
