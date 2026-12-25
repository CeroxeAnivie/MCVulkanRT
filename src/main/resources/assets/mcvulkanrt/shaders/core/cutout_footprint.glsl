#if defined(ALPHA_CUTOUT) && !defined(LAB_TRANSLUCENT)
// Integrate the authored binary mask, not the mip chain compensated for an
// alpha test. Only occupied texels contribute pigment, even at a silhouette.
vec4 coveredTexel(sampler2D atlas,ivec2 p){
    vec4 t=texelFetch(atlas,clamp(p,ivec2(0),textureSize(atlas,0)-1),0);
    return t.a>=ALPHA_CUTOUT?vec4(t.rgb,1.):vec4(0.);
}
vec4 cutoutFootprint(sampler2D atlas,vec2 uv,vec2 dx,vec2 dy){
    vec2 size=vec2(textureSize(atlas,0));
    // The atlas gutter is at least 2^(levels-1) on either side. Keep
    // grazing footprints inside that gutter, including when mips are off.
    vec2 span=clamp(sqrt(dx*dx+dy*dy)*size,vec2(.0001),vec2(1<<textureQueryLevels(atlas)));
    vec2 p=uv*size,lo=p-.5*span,hi=p+.5*span;
    ivec2 a=ivec2(floor(lo)),b=ivec2(floor(hi));
    if(all(equal(a,b)))return coveredTexel(atlas,a);
    span=max(hi-lo,vec2(1.e-8));
    vec4 sum=vec4(0.);
    if(all(lessThanEqual(b-a,ivec2(1)))){
        vec2 t=clamp((hi-vec2(b))/span,0.,1.);
        if(a.x==b.x)sum=mix(coveredTexel(atlas,a),coveredTexel(atlas,b),t.y);
        else if(a.y==b.y)sum=mix(coveredTexel(atlas,a),coveredTexel(atlas,b),t.x);
        else sum=mix(mix(coveredTexel(atlas,a),coveredTexel(atlas,ivec2(b.x,a.y)),t.x),
                     mix(coveredTexel(atlas,ivec2(a.x,b.y)),coveredTexel(atlas,b),t.x),t.y);
    }else{
        // Integrate exact intersections on each resolved axis. For a very
        // oblique primitive bound the quadrature rather than its coverage.
        ivec2 n=min(b-a+1,ivec2(6));
        for(int y=0;y<n.y;y++){
            int iy=a.y+y;
            float wy=n.y==1?1.:max(0.,min(hi.y,float(iy+1))-max(lo.y,float(iy)))/span.y;
            if(b.y-a.y>=6){iy=int(floor(lo.y+(float(y)+.5)*span.y/6.));wy=1./6.;}
            for(int x=0;x<n.x;x++){
                int ix=a.x+x;
                float wx=n.x==1?1.:max(0.,min(hi.x,float(ix+1))-max(lo.x,float(ix)))/span.x;
                if(b.x-a.x>=6){ix=int(floor(lo.x+(float(x)+.5)*span.x/6.));wx=1./6.;}
                sum+=coveredTexel(atlas,ivec2(ix,iy))*(wx*wy);
            }
        }
    }
    return vec4(sum.rgb/max(sum.a,1.e-8),clamp(sum.a,0.,1.));
}
#endif
