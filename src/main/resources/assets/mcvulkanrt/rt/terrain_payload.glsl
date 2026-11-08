// Private to the four matching application stages. The public scene buffers remain unchanged.
struct TerrainPayload {
    uint instance;
    uint primitive;
    vec2 attributes;
    float distance;
};
