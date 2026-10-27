// Private to the four matching application stages. The public scene buffers remain unchanged.
struct TerrainPayload {
    uint instance;
    uint primitive;
    vec2 attributes;
    float distance;
    uint kind; // 0: visible receiver; 1: diffuse bounce; 2: direct-light visibility query.
    vec3 transmission;
    uint backFace;
};
