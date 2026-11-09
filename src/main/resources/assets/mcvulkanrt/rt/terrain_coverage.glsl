#define TERRAIN_COVERAGE_FILTER 1

// Receiver differentials travel with the light ray, rather than with a new camera ray.
vec3 terrainNeighborHit(vec3 origin, vec3 direction, vec3 offset, float lightDistance,
        vec3 planePoint, vec3 normal) {
    vec3 neighborDirection = lightDistance > 0.0
            ? normalize(direction * lightDistance - offset) : direction;
    float denominator = dot(neighborDirection, normal);
    if (abs(denominator) < 1.0e-7) return planePoint + offset * 1.0e5;
    return origin + offset + neighborDirection * (dot(planePoint-origin-offset, normal) / denominator);
}

// Explicit linear sampling of coverage only. Primary alpha stays NEAREST at mip zero.
vec4 terrainCoverageLevel(uint textureSlot, vec2 uv, uint level) {
    uint base = textureSlot * GPU_SCENE_TEXTURE_RECORD_WORDS;
    ivec2 size = ivec2(max(1u, gsTextures.words[base + GPU_SCENE_TEXTURE_WIDTH_WORD] >> level),
                      max(1u, gsTextures.words[base + GPU_SCENE_TEXTURE_HEIGHT_WORD] >> level));
    vec2 p = uv * vec2(size) - vec2(0.5), f = fract(p);
    ivec2 b = ivec2(floor(p));
    // The public helper walks every preceding mip on EACH texel fetch.
    // This project-owned linear opacity layout needs that offset only once.
    uint first=gsWordIndex(gsU64(gsTextures.words[base+GPU_SCENE_TEXTURE_PIXEL_OFFSET_WORD],
            gsTextures.words[base+GPU_SCENE_TEXTURE_PIXEL_OFFSET_WORD+1u])+gsTextureLevelOffset(base,level));
    uint modeU=gsTextures.words[base+GPU_SCENE_TEXTURE_ADDRESS_U_WORD];
    uint modeV=gsTextures.words[base+GPU_SCENE_TEXTURE_ADDRESS_V_WORD];
    int x0=gsAddressIndex(b.x,size.x,modeU),x1=gsAddressIndex(b.x+1,size.x,modeU);
    int y0=gsAddressIndex(b.y,size.y,modeV),y1=gsAddressIndex(b.y+1,size.y,modeV);
    vec4 a=gsUnpackRgba8(gsTexturePixels.words[first+uint(y0*size.x+x0)]);
    vec4 c=gsUnpackRgba8(gsTexturePixels.words[first+uint(y0*size.x+x1)]);
    vec4 d=gsUnpackRgba8(gsTexturePixels.words[first+uint(y1*size.x+x0)]);
    vec4 e=gsUnpackRgba8(gsTexturePixels.words[first+uint(y1*size.x+x1)]);
    return mix(mix(a,c,f.x),mix(d,e,f.x),f.y);
}

// Accept a paired triangle only after proving a continuous parallelogram.
// Arbitrary triangles, different materials, UV seams and vertex-alpha edges
// retain the real-ray fallback. The primitive order is only a lookup hint.
bool terrainQuadInterior(uint mesh,uint primitive,uvec3 indices,vec3 b,vec3 dx,vec3 dy,
        float materialAlpha,float cutoff) {
    uint partner=primitive^1u;
    if(partner>=gsMeshes.words[mesh+GPU_SCENE_MESH_TRIANGLE_COUNT_WORD]
            || gsTriangleMaterialSlot(mesh,partner)!=gsTriangleMaterialSlot(mesh,primitive)) return false;
    uvec3 q=gsTriangleIndices(mesh,partner);
    int opposite=-1;uint other=0u;int unique=0;
    for(int i=0;i<3;i++) {
        if(all(notEqual(uvec3(indices[i]),q))) {if(opposite>=0)return false;opposite=i;}
        if(all(notEqual(uvec3(q[i]),indices))) {other=q[i];unique++;}
    }
    if(opposite<0 || unique!=1) return false;
    int s0=(opposite+1)%3,s1=(opposite+2)%3;
    vec3 p0=gsPosition(mesh,indices[s0]),p1=gsPosition(mesh,indices[s1]);
    vec3 po=gsPosition(mesh,indices[opposite]),pn=gsPosition(mesh,other);
    float scale=max(length(p0-po),length(p1-po));
    if(scale<1e-6 || length(pn+po-p0-p1)>1e-5*scale) return false;
    if(length(gsTexcoord(mesh,other)+gsTexcoord(mesh,indices[opposite])
            -gsTexcoord(mesh,indices[s0])-gsTexcoord(mesh,indices[s1]))>1e-5) return false;
    if(gsOptionalOffsetPresent(mesh,GPU_SCENE_MESH_COLOR_OFFSET_WORD)
            && gsVertexColor(mesh,other).a*materialAlpha<cutoff) return false;
    for(int corner=0;corner<4;corner++) {
        vec3 v=b+dx*(corner<2?-.5:.5)+dy*((corner&1)==0?-.5:.5);
        if(all(greaterThanEqual(v,vec3(1e-5))))continue;
        vec3 adjacent=v;adjacent[opposite]=-v[opposite];
        adjacent[s0]+=v[opposite];adjacent[s1]+=v[opposite];
        if(any(lessThan(adjacent,vec3(1e-5))))return false;
    }
    return true;
}
vec4 terrainCoverage(uint textureSlot, vec2 uv, float lod) {
    uint base = textureSlot * GPU_SCENE_TEXTURE_RECORD_WORDS;
    float last = float(gsTextures.words[base + GPU_SCENE_TEXTURE_MIP_LEVEL_COUNT_WORD]-1u);
    lod = clamp(lod, 0.0, last);
    uint low = uint(floor(lod));
    vec4 a = terrainCoverageLevel(textureSlot,uv,low);
    if (lod-float(low) < 0.001 || float(low) == last) return a;
    return mix(a,terrainCoverageLevel(textureSlot,uv,low+1u),fract(lod));
}
