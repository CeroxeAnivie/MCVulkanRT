#version 330
#moj_import <mcvulkanrt:weather_field.glsl>
uniform sampler2D DepthSampler;
#moj_import <mcvulkanrt:bounce_field.glsl>
in vec2 texCoord;
out vec4 fragColor;


vec3 bouncedLight(vec3 start,vec3 dir,vec4 entrance) {
    ivec3 cell=ivec3(floor(start));
    vec3 stepDir=sign(dir), stride=1./max(abs(dir),vec3(.00001));
    vec3 crossing=mix(fract(start),1.-fract(start),greaterThanEqual(dir,vec3(0)))*stride;
    vec4 sampleCell=entrance;
    vec3 transmission=vec3(1.);
    vec3 filteredLamp=vec3(0.);
    for(int i=0;i<9;i++){
        // Step through the first voxel boundary, including all tied axes at a corner.
        float t=min(crossing.x,min(crossing.y,crossing.z));
        if(t>5.5)break;
        vec3 axes=vec3(lessThanEqual(crossing,vec3(t)));
        cell+=ivec3(axes*stepDir);crossing+=axes*stride;
        int light=int(sampleCell.a*255.+.5);
        sampleCell=voxel(cell);
        if(any(greaterThan(sampleCell.rgb,vec3(0)))){
            if(all(equal(sampleCell.rgb,vec3(0,0,1./255.))))break;
            vec3 surface=sampleCell.rgb*sampleCell.rgb;
            int source=int(round(sampleCell.a*255.));
            if(source==64)break; // packed partial occluder, not a diffuse colour
            float falloff=1./(1.+.12*t*t);
            if(source>=32 && source<64){
                transmission*=sampleCell.rgb;
                // Block light is incident, not emission. A stack of lit panes is one field,
                // not a stack of lamps. Never create light in an unlit enclosure.
                float lamp=float(source&15)/15.;
                filteredLamp=max(filteredLamp,transmission*(lamp*lamp*falloff));
                sampleCell.a=lamp*(15./255.);
                continue;
            }
            if(source>=128)return max(filteredLamp,transmission*surface*(float(source-128)*(.60/15.)*falloff));
            vec3 face=-axes*stepDir;
            float day=smoothstep(-.04,.18,Sun.y)*Sun.w;
            float sky=float(light>>4)/15.,lamp=float(light&15)/15.;
            float incident=sky*sky*day*(.22+.78*max(0.,dot(face,Sun.xyz))) + lamp*lamp;
            return max(filteredLamp,transmission*surface*((incident+float(source)/15.)*falloff));
        }
    }
    return filteredLamp;
}

vec3 surfaceSlope(ivec2 pixel,ivec2 offset,ivec2 size,vec3 p) {
    ivec2 a=clamp(pixel-offset,ivec2(0),size-1),b=clamp(pixel+offset,ivec2(0),size-1);
    float za=texelFetch(DepthSampler,a,0).r,zb=texelFetch(DepthSampler,b,0).r;
    if(za <= 0. && zb <= 0.) return vec3(0.);
    vec3 left = za > 0. && a!=pixel ? p-worldRelative((vec2(a)+.5)/vec2(size),za) : vec3(10000.);
    vec3 right = zb > 0. && b!=pixel ? worldRelative((vec2(b)+.5)/vec2(size),zb)-p : vec3(10000.);
    return dot(left,left) < dot(right,right) ? left : right;
}

void main() {
    fragColor = vec4(0.);
    // At 1/8 resolution a fragment centre lands on a full-resolution texel *boundary*.
    // Use one integer address for both the sampled depth and its unprojection.
    ivec2 size=textureSize(DepthSampler,0);
    int stride=max(1,ReadySections.w);
    ivec2 grid=(size+stride-1)/stride;
    ivec2 pixel=((2*ivec2(gl_FragCoord.xy)+1)*size)/(2*grid);
    vec2 receiverUv=(vec2(pixel)+.5)/vec2(size);
    float z=texelFetch(DepthSampler,pixel,0).r;
    if(z <= 0.) return;
    vec3 p = worldRelative(receiverUv,z);
    float dist = length(p);
    // Alpha only denotes a valid sample; continuity comes from the actual
    // depth and geometry attachments, never a quantized distance proxy.
    fragColor.a = 1.;
    if(dist >= 16.) return;
    vec3 dx=surfaceSlope(pixel,ivec2(1,0),size,p),dy=surfaceSlope(pixel,ivec2(0,1),size,p);
    vec3 normal = cross(dx,dy);
    float area = length(normal);
    if(area < 1.e-9 || max(dot(dx,dx),dot(dy,dy)) > max(.04,dist*dist*.001)) {
        fragColor.a = 0.;
        return;
    }
    normal *= (dot(normal,p) < 0. ? 1. : -1.)/area;

    // Nearby terrain uses world-fixed sample directions; looking away from a wall doesn't turn off its light.
    vec3 start=p+EyeInField.xyz+normal*.035;
    vec4 entrance=voxel(ivec3(floor(start)));
    float useWorld=1.-smoothstep(10.,16.,dist);
    vec3 bounce=vec3(0);
    if(useWorld>0.){
        if(any(greaterThan(entrance.rgb,vec3(0))))useWorld=0.;
        else {
            vec3 t=normalize(cross(abs(normal.y)<.85 ? vec3(0,1,0):vec3(0,0,1),normal));
            vec3 b=cross(normal,t);
            // Symmetric quadrature on the receiver hemisphere. No per-frame noise or temporal history.
            bounce=bouncedLight(start,.52*normal+.854*t,entrance)+bouncedLight(start,.52*normal-.854*t,entrance)
                  +bouncedLight(start,.52*normal+.854*b,entrance)+bouncedLight(start,.52*normal-.854*b,entrance);
        }
    }
    // Local indirect only. DIRECT_GAIN already contains the visibility and
    // colour of block, area and dynamic sources at the real receiver.
    vec3 fill=bounce*(.22*useWorld);
    // Light only: an atlas texel sampled here would modulate an entire 8x8 footprint.
    fragColor.rgb=fill/(1.+fill);
}
