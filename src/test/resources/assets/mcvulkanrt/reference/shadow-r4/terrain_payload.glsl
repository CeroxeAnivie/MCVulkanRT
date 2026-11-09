// Private to the four matching application stages. The public scene buffers remain unchanged.
struct TerrainPayload {
    uint instance;
    uint primitive;
    vec2 attributes;
    float distance;
    vec3 footprintX;
    vec3 footprintY;
    float lightDistance;
    float coverage;
    uint partialHits;
    uint filtering;
    uint complexMask;
};
