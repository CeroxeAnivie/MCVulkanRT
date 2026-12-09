uniform sampler2D SceneSampler;
// Two bilinear taps reconstruct eight probes; the centres cannot cross an atlas slice.
vec4 incidentField(vec3 start,vec3 normal){
    if(ToIrradiance.w==0.)return vec4(0);
    vec3 grid=(start+ToIrradiance.xyz+normal*.8)*.25;
    ivec2 atlas=textureSize(SceneSampler,0);
    vec3 size=vec3(atlas.x,atlas.y/atlas.x,atlas.x);
    vec3 edge=min(grid,size-grid);float fade=smoothstep(0.,1.5,min(edge.x,min(edge.y,edge.z)));
    if(fade==0.)return vec4(0);
    grid=clamp(grid,vec3(.5),size-.5);float layer=floor(grid.z-.5);
    vec2 uv=vec2(grid.x,grid.y+size.y*layer)/vec2(size.x,size.y*size.z);
    vec2 up=vec2(0.,min(1.,size.z-1.-layer)/size.z);
    return fade*mix(texture(SceneSampler,uv),texture(SceneSampler,uv+up),fract(grid.z-.5));
}
