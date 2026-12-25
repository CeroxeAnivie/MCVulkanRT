// Current-frame secondary fill has a bottom-up raster lattice. Its producer
// snapped the sampling ray to a full-resolution pixel, not the cell centre.
#define RASTER_FILL
#moj_import <mcvulkanrt:surface_correspondence.glsl>
#undef RASTER_FILL
vec3 receiverFill(ivec2 pixel,vec4 packet,mat4 worldFromClip){
    ivec2 screen=textureSize(DepthSampler,0),grid=textureSize(InSampler,0);
    if(!inside(pixel,screen)||any(greaterThan(grid,screen))||any(lessThanEqual(grid,ivec2(0)))
            ||any(notEqual(textureSize(ReceiverMotionSampler,0),screen)))return vec3(0.);
    vec2 origin=vec2(pixel)+.5;
    vec3 visible=vec3(origin*2./vec2(screen)-1.,texelFetch(DepthSampler,pixel,0).r);
    if(!validPoint(visible))return vec3(0.);
    vec2 at=origin*vec2(grid)/vec2(screen)-.5;
    ivec2 base=ivec2(floor(at));vec2 fraction=fract(at);
    // A fully dark footprint cannot add energy. When only some taps are
    // dark they still have to participate in the support denominator.
    vec4 taps[4];bool lit=false;
    for(int i=0;i<4;i++){
        ivec2 cell=base+ivec2(i&1,i>>1);
        vec4 tap=inside(cell,grid)?texelFetch(InSampler,cell,0):vec4(0.);
        if(!(tap.a>0.)||!finite4(tap)||any(lessThan(tap.rgb,vec3(0.))))tap=vec4(0.);
        taps[i]=tap;lit=lit||any(greaterThan(tap.rgb,vec3(0.)));
    }
    if(!lit)return vec3(0.);
    SurfaceDescriptor surface=SurfaceDescriptor(visible,visible,packet,vec4(0.),1.);
    vec3 normal=receiverSheet(packet.rg);
    vec4 h=worldFromClip*vec4(visible,1.);
    vec4 equation=vec4(normal*h.w,-dot(normal,h.xyz))*worldFromClip;
    bool guided=finite4(packet)&&finite4(equation)&&h.w>0.&&abs(equation.z)>1.e-9;
    vec3 slope=guided?-equation.xyw/equation.z:vec3(0.);
    vec3 sum=vec3(0.);float mass=0.;
    for(int i=0;i<4;i++){
        ivec2 offset=ivec2(i&1,i>>1),cell=base+offset;
        vec4 tap=taps[i];if(tap.a==0.)continue;
        ivec2 source=((2*cell+1)*screen)/(2*grid);
        vec3 light=tap.rgb/max(1.-tap.rgb,vec3(1./255.));
        vec2 axis=mix(1.-fraction,fraction,vec2(offset));
        float w=axis.x*axis.y;
        if(any(notEqual(source,pixel))){
            if(!guided||w<=0.)continue;
            vec2 ndc=(vec2(source)+.5)*2./vec2(screen)-1.;
            vec4 plane=vec4(slope,dot(slope,vec3(ndc,1.)));
            w*=continuousSupport(surface,plane,ndc,screen,origin,1.);
        }
        sum+=light*w;mass+=w;
    }
    return sum*(smoothstep(0.,.4,mass)/max(mass,1.e-6));
}
