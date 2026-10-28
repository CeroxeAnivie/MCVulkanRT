// Private to the four matching application stages. The public scene buffers remain unchanged.
struct TerrainPayload {
    uint instance;
    uint primitive;
    vec2 attributes;
    float distance;
    uint kind; // 0: receiver; 1: diffuse; 2: shadow; 3: labelled interface; 4: optical receiver.
    vec3 transmission;
};
