#version 330
#moj_import <mcvulkanrt:weather_field.glsl>
uniform sampler2D InSampler;
uniform sampler2D NativeSampler;
uniform sampler2D DepthSampler;
in vec2 texCoord;
out vec4 fragColor;

float sunThrough(vec3 p) {
    float travel=(thickness*.45-Eye.z-p.y)/max(Sun.y,.08);
    if (travel <= 0.) return 1.;
    vec2 footprint=(Eye.xy+p.xz+Sun.xz*travel)/tile;
    return 1.-Eye.w*baseDensity(texture(NativeSampler,footprint).rgb);
}
void main() {
    float depth=texture(DepthSampler,texCoord).r;
    vec4 h=WorldFromClip*vec4(texCoord*2.-1.,depth>0.?depth:.05,1.);
    // Difference of two homogeneous positions along the clip-depth axis, without a second unprojection.
    vec3 ray=normalize(h.xyz*WorldFromClip[2].w-WorldFromClip[2].xyz*h.w);
    vec3 point=depth>0.?h.xyz/h.w:ray*4096.;
    float dist=length(point);
    vec4 cloud=texture(InSampler,texCoord);
    if(depth>0.) {
        // Test the full-resolution receiver, not its downsampled neighbour: no cloud fringe on silhouettes.
        float lo=min(Eye.z,Eye.z+point.y), hi=max(Eye.z,Eye.z+point.y);
        float span=max(.02,min(hi,thickness)-max(lo,0.));
        float portion=clamp(span/max(.02,abs(ray.y)*min(dist,thickness/max(abs(ray.y),.001))),0.,1.);
        cloud *= hi>0. && lo<thickness ? portion : 0.;
    }
    float align=max(dot(ray,Sun.xyz),0.);
    float dayPhase=smoothstep(-.045,.16,Sun.y);
    float daylight=dayPhase*Sun.w;
    float shadow=depth>0. && daylight*Eye.w>0.? .16*(1.-sunThrough(point))*daylight*SunScreen.w : 0.;
    float lengthAir=min(dist,700.);
    float beam=daylight*Eye.w>0.?(.55*sunThrough(ray*(lengthAir*.28))+.45*sunThrough(ray*(lengthAir*.74))):1.;
    float air=(1.-exp2(-lengthAir*.0025)) * (.018+.13*align*align+.11*CloudTint.w*align) * daylight * beam;
    if(depth>0.) air *= SunScreen.w;
    float moisture=(1.-Sun.w)*.65+smoothstep(.45,1.,CloudTint.w)*.16;
    float groundHaze=0.;
    if(moisture>.005 && SunScreen.w>.05) {
        float height=HandColor.w+ray.y*min(lengthAir*.5,120.);
        groundHaze=.095*moisture*SunScreen.w*(1.-exp2(-lengthAir*.012))*exp2(-max(height-4.,0.)*.064);
    }
    // Clear air still reduces distant terrain contrast. Use the receiver depth,
    // not a blur radius: a mast against the horizon keeps its own silhouette.
    float aerial=depth>0.?daylight*SunScreen.w*.29*smoothstep(30.,166.,dist)*(1.-.65*smoothstep(.12,.70,abs(ray.y))):0.;
    vec3 lamp=vec3(0.);
    if(HandLight.w>0.) {
        // Integral of 1/(r²+core²) along the visible camera ray, stopped by opaque scene depth.
        float along=dot(ray,HandLight.xyz);
        float invWidth=inversesqrt(max(.065,dot(HandLight.xyz,HandLight.xyz)-along*along+.065));
        float integral=invWidth*(atan((min(dist,7.)-along)*invWidth)+atan(along*invWidth));
        lamp=HandColor.rgb*(HandLight.w*integral*(.0025+.008*moisture));
    }
    float skyWeight=0.; vec3 sky=vec3(0);
    if(depth<=0.) {
        // Blend the host's stars/moon back in at night. Replace the *whole* daylight sky, not
        // just the old square disk: a cropped patch around the disk would leave a visible seam.
        skyWeight=max(smoothstep(-.09,.08,Sun.y),smoothstep(-.18,-.08,Sun.y)*smoothstep(.89,.96,align));
        float horizon=exp2(-5.*max(ray.y,0.));
        vec3 zenith=mix(SkyTint.rgb,vec3(.17,.33,.56),.64*Sun.w);
        // Low sun warms the forward horizon, not the entire sky or foliage behind the camera.
        float twilight=CloudTint.w*Sun.w;
        zenith=mix(zenith,vec3(.24,.32,.52),twilight*.68);
        vec3 dusk=mix(vec3(.63,.63,.72),vec3(.99,.59,.34),align*align);
        vec3 rim=mix(mix(vec3(.57,.63,.68),vec3(.76,.83,.87),Sun.w),dusk,twilight);
        sky=mix(zenith,rim,horizon)*daylightSkyResponse(ray);
        float radial=length(ray-Sun.xyz);
        // Apparent radius and atmospheric glow are separate: haze must not enlarge the solid disk.
        float disk=(1.-smoothstep(.0039,.0057,radial))*smoothstep(-.035,.025,Sun.y)*Sun.w;
        sky=mix(sky,vec3(1.,.98,.89),disk)+sunlight()*(.14*exp2(-radial*8.)+.13*exp2(-radial*42.))*Sun.w;
    }
    vec3 haze=mix(vec3(.13,.16,.20),mix(vec3(.59,.64,.67),sunlight(),.20*align),smoothstep(-.08,.22,Sun.y));
    haze=mix(haze,vec3(.42,.50,.65),aerial/max(.0001,groundHaze+aerial));
    groundHaze=1.-(1.-groundHaze)*(1.-aerial);
    // Scale the combined veil once. Weather still controls density, not the day/night transition.
    groundHaze*=mix(1.,.8,dayPhase);
    vec3 color=lamp+cloud.rgb+(1.-cloud.a)*(groundHaze*haze+(1.-groundHaze)*(air*sunlight()+(1.-air)*skyWeight*sky));
    fragColor=vec4(color,1.-(1.-cloud.a)*(1.-groundHaze)*(1.-air)*(1.-shadow)*(1.-skyWeight));
}
