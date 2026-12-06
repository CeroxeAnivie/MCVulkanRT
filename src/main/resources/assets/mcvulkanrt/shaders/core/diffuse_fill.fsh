#version 330
#moj_import <mcvulkanrt:weather_field.glsl>
uniform sampler2D NativeSampler;
uniform sampler2D DepthSampler;
uniform sampler2D HistorySampler;
layout(std140) uniform BounceFrame {
    vec4 EyeInField;
    ivec4 SectionRing;
};
in vec2 texCoord;
out vec4 fragColor;

const vec2 directions[8] = vec2[8](vec2(1,0),vec2(.707,.707),vec2(0,1),vec2(-.707,.707),
        vec2(-1,0),vec2(-.707,-.707),vec2(0,-1),vec2(.707,-.707));
const vec3 luminance = vec3(.2126,.7152,.0722);

vec4 voxel(ivec3 cell) {
    if(any(lessThan(cell,ivec3(0))) || any(greaterThanEqual(cell,ivec3(48))))return vec4(0,0,1./255.,0);
    ivec3 section=(cell/16+SectionRing.xyz)%3;
    int slot=section.x+3*section.z+9*section.y;
    if((SectionRing.w & (1<<slot))==0)return vec4(0,0,1./255.,0);
    ivec3 b=cell%16;
    return texelFetch(HistorySampler,ivec2(slot%9*16+b.x,slot/9*256+b.y*16+b.z),0);
}

vec3 bouncedLight(vec3 start,vec3 dir,vec4 entrance) {
    ivec3 cell=ivec3(floor(start));
    vec3 stepDir=sign(dir), stride=1./max(abs(dir),vec3(.00001));
    vec3 crossing=mix(fract(start),1.-fract(start),greaterThanEqual(dir,vec3(0)))*stride;
    vec4 sampleCell=entrance;
    for(int i=0;i<9;i++){
        // Step through the first voxel boundary, including all tied axes at a corner.
        float t=min(crossing.x,min(crossing.y,crossing.z));
        if(t>5.5)break;
        vec3 axes=vec3(lessThanEqual(crossing,vec3(t)));
        cell+=ivec3(axes*stepDir);crossing+=axes*stride;
        int light=int(sampleCell.a*255.+.5);
        sampleCell=voxel(cell);
        if(any(greaterThan(sampleCell.rgb,vec3(0)))){
            if(all(equal(sampleCell.rgb,vec3(0,0,1./255.))))return vec3(0);
            vec3 surface=sampleCell.rgb*sampleCell.rgb;
            vec3 face=-axes*stepDir;
            float day=smoothstep(-.04,.18,Sun.y)*Sun.w;
            float sky=float(light>>4)/15.,lamp=float(light&15)/15.;
            float incident=sky*sky*day*(.22+.78*max(0.,dot(face,Sun.xyz))) + lamp*lamp;
            return surface*(incident+sampleCell.a*17.)/(1.+.12*t*t);
        }
    }
    return vec3(0);
}

vec3 surfaceSlope(vec2 pixel, vec2 offset, vec3 p) {
    vec2 a = clamp(pixel - offset, vec2(0), vec2(1));
    vec2 b = clamp(pixel + offset, vec2(0), vec2(1));
    float za = texture(DepthSampler,a).r, zb = texture(DepthSampler,b).r;
    if(za <= 0. && zb <= 0.) return vec3(0.);
    vec3 left = za > 0. ? p - worldRelative(a,za) : vec3(10000.);
    vec3 right = zb > 0. ? worldRelative(b,zb) - p : vec3(10000.);
    return dot(left,left) < dot(right,right) ? left : right;
}

void main() {
    fragColor = vec4(0.);
    float z = texture(DepthSampler,texCoord).r;
    if(z <= 0.) return;
    vec3 p = worldRelative(texCoord,z);
    float dist = length(p);
    fragColor.a = diffuseGuide(dist);
    if(dist >= 48.) return;
    vec2 stepUv = 1. / vec2(textureSize(DepthSampler,0));
    vec3 dx = surfaceSlope(texCoord,vec2(stepUv.x,0),p), dy = surfaceSlope(texCoord,vec2(0,stepUv.y),p);
    vec3 normal = cross(dx,dy);
    float area = length(normal);
    if(area < 1.e-9 || max(dot(dx,dx),dot(dy,dy)) > max(.04,dist*dist*.001)) return;
    normal *= (dot(normal,p) < 0. ? 1. : -1.)/area;

    // Nearby terrain uses world-fixed sample directions; looking away from a wall doesn't turn off its light.
    vec3 start=p+EyeInField.xyz+normal*.035;
    float useWorld=1.-smoothstep(10.,16.,dist);
    vec3 bounce=vec3(0);
    if(useWorld>0.){
        vec4 entrance=voxel(ivec3(floor(start)));
        if(any(greaterThan(entrance.rgb,vec3(0))))useWorld=0.;
        else {
            vec3 t=normalize(cross(abs(normal.y)<.85 ? vec3(0,1,0):vec3(0,0,1),normal));
            vec3 b=cross(normal,t);
            // Symmetric quadrature on the receiver hemisphere. No per-frame noise or temporal history.
            bounce=bouncedLight(start,.52*normal+.854*t,entrance)+bouncedLight(start,.52*normal-.854*t,entrance)
                  +bouncedLight(start,.52*normal+.854*b,entrance)+bouncedLight(start,.52*normal-.854*b,entrance);
        }
    }
    vec3 indirect = vec3(0.);
    vec2 radius = clamp(.95/max(dist,2.),.019,.12) * vec2(stepUv.x/stepUv.y,1.);
    if(useWorld<1.)for(int i=0;i<8;i++) {
        vec2 q = texCoord + directions[i]*radius*(i%2==0 ? .66 : 1.);
        if(any(lessThan(q,vec2(0))) || any(greaterThan(q,vec2(1)))) continue;
        float depth = texture(DepthSampler,q).r;
        if(depth <= 0.) continue;
        vec3 travel = worldRelative(q,depth) - p;
        float d2 = dot(travel,travel);
        if(d2 < .012 || d2 > 16.) continue;
        float facing = max(0.,dot(normal,travel)*inversesqrt(d2)-.08);
        vec3 source = texture(NativeSampler,q).rgb;
        indirect += source*source * facing/(1.+.55*d2);
    }
    vec3 receiver = texture(NativeSampler,texCoord).rgb;
    vec3 tint = clamp(receiver/(dot(receiver,luminance)+.15),.32,1.2);
    fragColor.rgb = mix(indirect*.14,bounce*.095,useWorld)*tint*(1.-smoothstep(18.,48.,dist));
}
