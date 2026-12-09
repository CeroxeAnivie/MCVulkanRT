#version 330
#moj_import <mcvulkanrt:weather_field.glsl>
uniform sampler2D NativeSampler;
in vec2 texCoord;
out vec4 fragColor;

float density(vec3 p) {
    float h = (p.y + Eye.z) / thickness;
    vec3 band = texture(NativeSampler, (Eye.xy + p.xz + h * vec2(9.0,-5.0)) / tile).rgb;
    float cover = baseDensity(band);
    return cover * smoothstep(0.0,.17,h) * (1.0 - smoothstep(.24 + .39*cover,.57 + .43*cover,h));
}
void main() {
    vec3 ray = viewDir(texCoord);
    float dy = abs(ray.y) < .0001 ? (ray.y < 0.0 ? -.0001 : .0001) : ray.y;
    vec2 t = vec2(-Eye.z, thickness - Eye.z) / dy;
    float entry = max(min(t.x,t.y),0.0), exit = min(max(t.x,t.y),3800.0);
    float day = smoothstep(-.10,.23,Sun.y);
    vec3 skyFill = mix(vec3(.035,.048,.075),mix(vec3(.40,.51,.65),vec3(.44,.46,.54),CloudTint.w),day);
    // A cloud above the observer can keep direct light while the ground enters dusk.
    float sunOnCloud = smoothstep(-.08,.095,Sun.y);
    vec3 bright = mix(vec3(.17,.20,.27),sunlight(),sunOnCloud);
    float facing = clamp(dot(ray,Sun.xyz),0.0,1.0);
    vec3 sum = vec3(0); float transmission = 1.0;
    if (exit > entry && Eye.w > 0.0) {
        // Deterministic slab quadrature; no per-frame noise or history, even while crossing the base.
        float stepLen = (exit-entry)/7.0;
        for (int i=0;i<7;i++) {
            vec3 p = ray*(entry+(float(i)+.5)*stepLen);
            float d = density(p);
            float a = (1.0-exp2(-d*stepLen*.075)) * Eye.w * (1.0-smoothstep(2150.,3800.,length(p)));
            if (a <= .001) continue;
            float shade = density(p+Sun.xyz*22.0);
            float light = (.25+.75*exp2(-4.0*shade)) * (.7+.3*facing*facing) * Sun.w;
            vec3 color = mix(skyFill,bright,clamp(light,0.,1.)) * mix(vec3(1),CloudTint.rgb,.27);
            sum += transmission*a*color; transmission *= 1.0-a;
        }
    }
    // High wisps behind the body, with a distinct scale and direction. Both sides remain visible from flight.
    float high = (thickness+96.0-Eye.z)/dy;
    if(high>0.0 && high<3800.0 && Eye.w>0.0) {
        vec2 q = (ray.xz*high + Eye.xy)/tile;
        vec3 b = texture(NativeSampler, vec2(q.x+q.y, 3.0*q.y)).rgb;
        float a = smoothstep(.49,.74,.65*b.r+.35*b.g)*.26*Eye.w*(1.-smoothstep(1800.,3800.,high));
        vec3 cirrus = mix(skyFill,bright,.68);
        if (Eye.z>thickness+96.) { sum = mix(sum,cirrus,a); } else { sum += transmission*a*cirrus; }
        transmission *= 1.-a;
    }
    fragColor=vec4(sum*daylightSkyResponse(ray),1.0-transmission);
}
