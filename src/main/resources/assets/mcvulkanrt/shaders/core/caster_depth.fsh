#version 450
layout(location=0) in vec2 tile;
layout(location=1) in float opacity;
layout(location=2) flat in float layer;
layout(location=3) in vec3 radial;
layout(location=4) flat in vec4 support;
layout(location=5) in vec3 direction;
layout(location=6) in vec3 vertexTint;
layout(location=7) in vec2 localXZ;
layout(location=0) out vec4 through;
layout(location=7,binding=7) uniform sampler2D classification;
uniform sampler2D Sampler0;
float transmission(float cosine,float index){
    float t=sqrt(1.-(1.-cosine*cosine)/(index*index));
    float a=(cosine-index*t)/(cosine+index*t),b=(t-index*cosine)/(t+index*cosine);
    return 1.-.5*(a*a+b*b);
}
void main(){
    if(support.w>0.?dot(radial,radial)<=support.w*support.w:
            support.x>0.&&all(lessThanEqual(abs(radial),support.xyz+.0001)))discard;
    through=vec4(1.);
    if(layer==0.)return;
    vec4 texel=layer<0.?vec4(1.):textureLod(Sampler0,tile,0.);
    float alpha=texel.a*opacity;
    if(abs(layer)>=3.){
        if(abs(layer)==5.)through.rgb=vec3(1.-alpha);
        else if(alpha<abs(layer)-3.)discard;
        return;
    }
    if(layer==1.){if(alpha<.5)discard;return;}
    // The first pass has already fixed the closest opaque depth. Multiply
    // only the intervening interfaces, independent of translucent draw order.
    int kind=int(round(textureLod(classification,tile,0.).r*255.));
    if(kind==0){through.rgb=vec3(1.-alpha);return;}
    if(kind==4){through.rgb=vec3(0.);return;}
    vec3 normal=normalize(cross(dFdx(radial),dFdy(radial)));
    float t=transmission(min(1.,abs(dot(normal,normalize(direction)))),kind==3?1.31:1.5);
    vec3 linear=mix(texel.rgb/12.92,pow((texel.rgb+.055)/1.055,vec3(2.4)),greaterThan(texel.rgb,vec3(.04045)));
    if(kind==1){
        float plane=abs(normal.x)>.9999?localXZ.x:abs(normal.z)>.9999?localXZ.y:0.;
        bool pane=abs(abs(fract(plane)-.5)-.0625)<.0001;
        through.rgb=t*pow(.07+.86*linear,vec3(pane?1./24.:1./3.));
    }else through.rgb=mix(vec3(1.),t*(kind==2?vec3(.973445):linear)*vertexTint,alpha);
}
